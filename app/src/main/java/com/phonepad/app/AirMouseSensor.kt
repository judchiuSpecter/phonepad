package com.phonepad.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs

/**
 * Turns the phone into an "air mouse": gyroscope yaw/pitch rate drives cursor
 * movement, the accelerometer's gravity vector corrects for how the phone is
 * tilted/held, and a small deadzone + exponential smoothing keep the cursor
 * calm when the hand is merely trembling.
 *
 * Call [start] to begin listening and [stop] to release the sensors (e.g. on
 * screen exit or when switching back to trackpad mode). [frozen] pauses
 * output without unregistering listeners, used for the hold-to-freeze button.
 */
class AirMouseSensor(
    context: Context,
    private val onDelta: (dx: Float, dy: Float) -> Unit,
) : SensorEventListener {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyroscope: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val gravitySensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
        ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    var sensitivity: Float = 1f
    var frozen: Boolean = false

    /**
     * Sign correction for each axis. Defaults reflect the "corrected" mapping
     * verified in portrait orientation (moving the phone right moves the
     * cursor right, tilting up moves the cursor up). Exposed so the BT mouse
     * screen can offer per-host Invert X / Invert Y toggles for calibration.
     */
    var invertX: Boolean = true
    var invertY: Boolean = true

    /** True once both sensors resolved at [start] time; false means air mouse can't run on this phone. */
    var available: Boolean = false
        private set

    private var lastGyroTimeNs = 0L
    private var gravity = floatArrayOf(0f, 0f, SensorManager.GRAVITY_EARTH)
    private var smoothDx = 0f
    private var smoothDy = 0f

    fun start(): Boolean {
        available = gyroscope != null && gravitySensor != null
        if (!available) return false
        sensorManager.registerListener(this, gyroscope, SensorManager.SENSOR_DELAY_GAME)
        sensorManager.registerListener(this, gravitySensor, SensorManager.SENSOR_DELAY_GAME)
        lastGyroTimeNs = 0L
        return true
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    /** Recenters by discarding accumulated smoothing state (used by the recenter button). */
    fun recenter() {
        smoothDx = 0f
        smoothDy = 0f
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER -> {
                gravity = event.values.copyOf()
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (lastGyroTimeNs != 0L) {
                    val dt = (event.timestamp - lastGyroTimeNs) / 1_000_000_000f
                    if (dt in 0f..0.25f) processGyro(event.values, dt)
                }
                lastGyroTimeNs = event.timestamp
            }
        }
    }

    private fun processGyro(rate: FloatArray, dt: Float) {
        if (frozen) return

        // Normalize gravity so pitch/roll correction is scale-independent of
        // sensor units; this is what keeps yaw/pitch mapping stable whether
        // the phone is held flat, tilted, or upright ("gravity correction").
        val gx = gravity[0]; val gy = gravity[1]; val gz = gravity[2]
        val gMag = kotlin.math.sqrt(gx * gx + gy * gy + gz * gz).coerceAtLeast(0.1f)
        val nx = gx / gMag; val ny = gy / gMag; val nz = gz / gMag

        // Device gyro axes: x = pitch rate (tilt up/down), y = roll rate, z = yaw rate.
        // Blend yaw and roll into horizontal movement, and pitch into vertical movement,
        // weighted by how upright vs. flat the phone currently is (the gravity vector).
        val uprightWeight = abs(nz) // 1 when lying flat (screen up/down), 0 when vertical
        val verticalWeight = 1f - uprightWeight

        val yawRate = rate[2]
        val pitchRate = rate[0]
        val rollRate = rate[1]

        var rawDx = (yawRate * uprightWeight + rollRate * verticalWeight) * dt
        var rawDy = (pitchRate) * dt

        // Sign correction: raw sensor mapping was found to be backwards on
        // both axes in portrait orientation, so the corrected default flips
        // both; invertX/invertY let the BT mouse screen flip either back per
        // host for calibration.
        if (invertX) rawDx = -rawDx
        if (invertY) rawDy = -rawDy

        val scale = 700f * sensitivity
        var targetDx = rawDx * scale
        var targetDy = rawDy * scale

        // Deadzone: ignore tiny hand tremor below this per-frame magnitude.
        if (abs(targetDx) < DEADZONE) targetDx = 0f
        if (abs(targetDy) < DEADZONE) targetDy = 0f

        // Exponential smoothing for a steadier cursor.
        smoothDx += (targetDx - smoothDx) * SMOOTHING
        smoothDy += (targetDy - smoothDy) * SMOOTHING

        if (abs(smoothDx) > 0.05f || abs(smoothDy) > 0.05f) {
            onDelta(smoothDx, smoothDy)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    companion object {
        private const val DEADZONE = 0.4f
        private const val SMOOTHING = 0.35f
    }
}
