package com.prototypekeystroke

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

data class KeystrokeMetrics(
    val key: String,
    val dwellTime: Float,    // Время удержания (мс)
    val flightTime: Float,   // Время от предыдущей клавиши (мс)
    val pressure: Float,     // Сила нажатия
    val size: Float,         // Площадь касания
    val accelMag: Float,     // Магнитуда ускорения (вибрация удара)
    val gyroMag: Float       // Магнитуда гироскопа (микроскручивание)
) {
    fun toArray() = floatArrayOf(dwellTime, flightTime, pressure, size, accelMag, gyroMag)
}

data class BiometricProfile(
    val targetPin: String,
    val keyStats: Map<Int, Array<Pair<Float, Float>>>
)

class StatisticalAnalyzer {
    fun trainModel(pinCode: String, attempts: List<List<KeystrokeMetrics>>): BiometricProfile {
        val pinLength = pinCode.length
        val statsMap = mutableMapOf<Int, Array<Pair<Float, Float>>>()

        for (charIndex in 0 until pinLength) {
            val metricsCount = 6
            val charStats = Array(metricsCount) { Pair(0f, 0f) }

            // Для каждой из 6 метрик считаем Матожидание и Отклонение
            for (metricIndex in 0 until metricsCount) {
                val values = attempts.map { attempt -> attempt[charIndex].toArray()[metricIndex] }

                val mean = values.average().toFloat()
                val variance = values.map { (it - mean).pow(2) }.average().toFloat()
                var stdDev = sqrt(variance)
                if (stdDev < 0.001f) stdDev = 0.001f

                charStats[metricIndex] = Pair(mean, stdDev)
            }
            statsMap[charIndex] = charStats
        }
        return BiometricProfile(pinCode, statsMap)
    }

    // Вычисляем Z-Score
    fun verify(profile: BiometricProfile, attempt: List<KeystrokeMetrics>): VerificationResult {
        var totalZScore = 0f
        var metricCount = 0

        for (charIndex in attempt.indices) {
            val eventMetrics = attempt[charIndex].toArray()
            val baselineStats = profile.keyStats[charIndex] ?: continue

            for (metricIndex in eventMetrics.indices) {
                val value = eventMetrics[metricIndex]
                val mean = baselineStats[metricIndex].first
                val stdDev = baselineStats[metricIndex].second

                val zScore = abs(value - mean) / stdDev
                totalZScore += zScore
                metricCount++
            }
        }

        val averageZScore = totalZScore / metricCount

        // Порог отсечения: Если в среднем отклонение меньше 2.5 сигм - это хозяин.
        val isOwner = averageZScore < 2.5f
        return VerificationResult(isOwner, averageZScore)
    }
}

data class VerificationResult(val isOwner: Boolean, val anomalyScore: Float)


class MainActivity : ComponentActivity(), SensorEventListener {

    private lateinit var sensorManager: SensorManager
    private var accel = floatArrayOf(0f, 0f, 0f)
    private var gyro = floatArrayOf(0f, 0f, 0f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        sensorManager.registerListener(
            this,
            sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION),
            SensorManager.SENSOR_DELAY_FASTEST
        )
        sensorManager.registerListener(
            this,
            sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE),
            SensorManager.SENSOR_DELAY_FASTEST
        )

        val analyzer = StatisticalAnalyzer()

        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    BiometricAuthScreen(analyzer)
                }
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        when (event?.sensor?.type) {
            Sensor.TYPE_LINEAR_ACCELERATION -> accel = event.values.clone()
            Sensor.TYPE_GYROSCOPE -> gyro = event.values.clone()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    @Composable
    fun BiometricAuthScreen(analyzer: StatisticalAnalyzer) {
        val context = LocalContext.current

        var isTrainingMode by remember { mutableStateOf(true) }
        var currentPin by remember { mutableStateOf("") }
        var currentMetricsList by remember { mutableStateOf(mutableListOf<KeystrokeMetrics>()) }

        var trainingAttempts by remember { mutableStateOf(mutableListOf<List<KeystrokeMetrics>>()) }
        var savedProfile by remember { mutableStateOf<BiometricProfile?>(null) }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Режим: ", fontSize = 20.sp)
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        isTrainingMode = !isTrainingMode; currentPin =
                        ""; currentMetricsList.clear()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = if (isTrainingMode) Color.Blue else Color.Red)
                ) {
                    Text(if (isTrainingMode) "ОБУЧЕНИЕ (Осталось ${10 - trainingAttempts.size})" else "РАСПОЗНАВАНИЕ")
                }
            }

            Spacer(modifier = Modifier.height(32.dp))

            Text(
                "ПИН-код: $currentPin",
                fontSize = 32.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 8.sp
            )

            Spacer(modifier = Modifier.height(32.dp))

            val keys = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9"),
                listOf("C", "0", "OK")
            )

            keys.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    row.forEach { key ->
                        if (key == "C") {
                            Button(
                                onClick = { currentPin = ""; currentMetricsList.clear() },
                                modifier = Modifier.size(80.dp),
                                shape = CircleShape
                            ) { Text("C", fontSize = 24.sp) }
                        } else if (key == "OK") {
                            Button(
                                onClick = {
                                    if (currentPin.length < 4) {
                                        Toast.makeText(
                                            context,
                                            "Введите 4 цифры",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        return@Button
                                    }

                                    if (isTrainingMode) {
                                        trainingAttempts.add(currentMetricsList.toList())
                                        currentPin = ""; currentMetricsList.clear()

                                        if (trainingAttempts.size == 10) {
                                            savedProfile =
                                                analyzer.trainModel("1234", trainingAttempts)
                                            Toast.makeText(
                                                context,
                                                "ОБУЧЕНИЕ ЗАВЕРШЕНО",
                                                Toast.LENGTH_LONG
                                            ).show()
                                            isTrainingMode = false // переходим в тест
                                        } else {
                                            Toast.makeText(
                                                context,
                                                "Записано. Еще ${10 - trainingAttempts.size} раз",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    } else {
                                        if (savedProfile == null) {
                                            Toast.makeText(
                                                context,
                                                "Сначала пройдите обучение",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                            return@Button
                                        }

                                        val result =
                                            analyzer.verify(savedProfile!!, currentMetricsList)
                                        if (result.isOwner) {
                                            Toast.makeText(
                                                context,
                                                "ДОСТУП РАЗРЕШЕН (Аномалия: ${"%.2f".format(result.anomalyScore)})",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        } else {
                                            Toast.makeText(
                                                context,
                                                "ВЗЛОМ (Аномалия: ${"%.2f".format(result.anomalyScore)})",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                        currentPin = ""; currentMetricsList.clear()
                                    }
                                },
                                modifier = Modifier.size(80.dp),
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray)
                            ) { Text("OK", fontSize = 20.sp) }
                        } else {
                            BiometricKey(key = key) { event, dTime, fTime, p, s, ax, ay, az, gx, gy, gz ->
                                if (currentPin.length < 4) { // Ограничим ПИН 4 цифрами
                                    currentPin += key

                                    val accMag = sqrt(ax.pow(2) + ay.pow(2) + az.pow(2))
                                    val gyroMag = sqrt(gx.pow(2) + gy.pow(2) + gz.pow(2))

                                    currentMetricsList.add(
                                        KeystrokeMetrics(
                                            key,
                                            dTime.toFloat(),
                                            fTime.toFloat(),
                                            p,
                                            s,
                                            accMag,
                                            gyroMag
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    @Composable
    fun BiometricKey(
        key: String,
        onKeyEvent: (String, Long, Long, Float, Float, Float, Float, Float, Float, Float, Float) -> Unit
    ) {
        var lastUpTime by remember { mutableLongStateOf(0L) }

        Box(
            modifier = Modifier
                .size(80.dp)
                .background(MaterialTheme.colorScheme.primary, shape = CircleShape)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val downTime = System.currentTimeMillis()
                        val downEvent = awaitPointerEvent().motionEvent
                        val p = downEvent?.getPressure(0) ?: 0f
                        val s = downEvent?.getSize(0) ?: 0f

                        val ax = accel[0];
                        val ay = accel[1];
                        val az = accel[2]
                        val gx = gyro[0];
                        val gy = gyro[1];
                        val gz = gyro[2]

                        val upEvent = waitForUpOrCancellation()
                        val upTime = System.currentTimeMillis()

                        if (upEvent != null) {
                            val dwellTime = upTime - downTime
                            val flightTime = if (lastUpTime == 0L) 0L else downTime - lastUpTime
                            lastUpTime = upTime

                            onKeyEvent(key, dwellTime, flightTime, p, s, ax, ay, az, gx, gy, gz)
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Text(text = key, fontSize = 32.sp, color = Color.White)
        }
    }
}
