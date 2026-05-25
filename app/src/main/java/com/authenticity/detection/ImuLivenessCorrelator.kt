package com.authenticity.detection

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import kotlin.math.*

/**
 * ImuLivenessCorrelator
 *
 * Corrèle le mouvement physique du téléphone (gyroscope) avec le flot optique.
 */
class ImuLivenessCorrelator(context: Context) : SensorEventListener {

    companion object {
        private const val TAG = "ImuLivenessCorrelator"
        private const val SENSOR_DELAY = SensorManager.SENSOR_DELAY_GAME   // ~50Hz
        private const val GYRO_STILL_THRESHOLD = 0.08f    // rad/s
        private const val GYRO_MOVING_THRESHOLD = 0.40f   // rad/s
        private const val BUFFER_SIZE = 30
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    // Dernières mesures IMU
    @Volatile private var gyroX = 0f
    @Volatile private var gyroY = 0f
    @Volatile private var gyroZ = 0f
    @Volatile private var accelX = 0f
    @Volatile private var accelY = 0f
    @Volatile private var accelZ = 9.81f

    // Historique IMU pour lissage
    private val gyroMagnitudeHistory = ArrayDeque<Float>(BUFFER_SIZE)
    private var isRegistered = false

    data class ImuSample(
        val gyroMagnitude: Float,
        val gyroSmoothed: Float,
        val accelMagnitude: Float,
        val isDeviceStill: Boolean,
        val isDeviceMoving: Boolean
    )

    data class CorrelationResult(
        val correlationScore: Float,
        val gyroMagnitude: Float,
        val isDeviceStill: Boolean,
        val imuVerdict: ImuVerdict
    )

    enum class ImuVerdict {
        DEVICE_STILL_GOOD,
        DEVICE_MOVING_SUSPECT,
        INCONCLUSIVE
    }

    fun register() {
        if (!isRegistered) {
            gyroscope?.let { sensorManager.registerListener(this, it, SENSOR_DELAY) }
            accelerometer?.let { sensorManager.registerListener(this, it, SENSOR_DELAY) }
            isRegistered = true
            Log.d(TAG, "IMU registered. Gyro available: ${gyroscope != null}")
        }
    }

    fun unregister() {
        if (isRegistered) {
            sensorManager.unregisterListener(this)
            isRegistered = false
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                gyroX = event.values[0]
                gyroY = event.values[1]
                gyroZ = event.values[2]
                val mag = sqrt(gyroX.pow(2) + gyroY.pow(2) + gyroZ.pow(2))
                if (gyroMagnitudeHistory.size >= BUFFER_SIZE) gyroMagnitudeHistory.removeFirst()
                gyroMagnitudeHistory.addLast(mag)
            }
            Sensor.TYPE_ACCELEROMETER -> {
                accelX = event.values[0]
                accelY = event.values[1]
                accelZ = event.values[2]
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    fun currentSample(): ImuSample {
        val instantMag = sqrt(gyroX.pow(2) + gyroY.pow(2) + gyroZ.pow(2))
        val smoothed = if (gyroMagnitudeHistory.isEmpty()) instantMag
                       else gyroMagnitudeHistory.average().toFloat()
        val accelMagnitude = sqrt(accelX.pow(2) + accelY.pow(2) + accelZ.pow(2))

        return ImuSample(
            gyroMagnitude  = instantMag,
            gyroSmoothed   = smoothed,
            accelMagnitude = accelMagnitude,
            isDeviceStill  = smoothed < GYRO_STILL_THRESHOLD,
            isDeviceMoving = smoothed > GYRO_MOVING_THRESHOLD
        )
    }

    fun computeCorrelation(
        flowMagnitude: Float,
        flowDivergence: Float,
        isFlowLocalized: Boolean
    ): CorrelationResult {
        val sample = currentSample()

        if (sample.isDeviceStill && flowMagnitude > 0.5f && flowDivergence > 0.15f) {
            val score = (
                (1f - sample.gyroSmoothed / GYRO_STILL_THRESHOLD).coerceIn(0f, 1f) * 0.4f +
                (flowDivergence / 0.5f).coerceIn(0f, 1f) * 0.4f +
                if (isFlowLocalized) 0.2f else 0f
            )
            return CorrelationResult(
                correlationScore = score.coerceIn(0f, 1f),
                gyroMagnitude    = sample.gyroSmoothed,
                isDeviceStill    = true,
                imuVerdict       = ImuVerdict.DEVICE_STILL_GOOD
            )
        }

        if (sample.isDeviceMoving) {
            val penalty = (sample.gyroSmoothed / GYRO_MOVING_THRESHOLD).coerceIn(0f, 1f)
            return CorrelationResult(
                correlationScore = (0.3f - penalty * 0.2f).coerceIn(0f, 1f),
                gyroMagnitude    = sample.gyroSmoothed,
                isDeviceStill    = false,
                imuVerdict       = ImuVerdict.DEVICE_MOVING_SUSPECT
            )
        }

        val baseScore = if (flowDivergence > 0.10f && isFlowLocalized) 0.5f else 0.3f
        return CorrelationResult(
            correlationScore = baseScore,
            gyroMagnitude    = sample.gyroSmoothed,
            isDeviceStill    = sample.isDeviceStill,
            imuVerdict       = ImuVerdict.INCONCLUSIVE
        )
    }

    fun isAvailable() = gyroscope != null

    fun reset() {
        gyroMagnitudeHistory.clear()
        gyroX = 0f; gyroY = 0f; gyroZ = 0f
    }
}
