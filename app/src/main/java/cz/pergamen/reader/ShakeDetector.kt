package cz.pergamen.reader

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.sqrt

class ShakeDetector(
    context: Context,
    private val onShake: () -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var lastPeakTime = 0L
    private var peakCount = 0
    private var lastTriggerTime = 0L

    companion object {
        private const val SHAKE_THRESHOLD_G = 2.35f
        private const val MIN_PEAK_GAP_MS = 85L
        private const val PEAK_WINDOW_MS = 650L
        private const val TRIGGER_COOLDOWN_MS = 1200L
    }

    fun start() {
        val sensor = accelerometer ?: return
        sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    fun stop() {
        sensorManager?.unregisterListener(this)
        peakCount = 0
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val values = event?.values ?: return
        val gx = values[0] / SensorManager.GRAVITY_EARTH
        val gy = values[1] / SensorManager.GRAVITY_EARTH
        val gz = values[2] / SensorManager.GRAVITY_EARTH
        val gForce = sqrt(gx * gx + gy * gy + gz * gz)

        if (gForce < SHAKE_THRESHOLD_G) return

        val now = SystemClock.uptimeMillis()
        if (now - lastTriggerTime < TRIGGER_COOLDOWN_MS) return

        if (now - lastPeakTime > PEAK_WINDOW_MS) {
            peakCount = 1
            lastPeakTime = now
        } else if (now - lastPeakTime >= MIN_PEAK_GAP_MS) {
            peakCount++
            lastPeakTime = now
            if (peakCount >= 2) {
                peakCount = 0
                lastTriggerTime = now
                onShake()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // Not needed
    }
}
