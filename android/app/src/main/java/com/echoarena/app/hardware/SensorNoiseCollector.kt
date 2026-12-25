package com.echoarena.app.hardware

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.echoarena.app.core.Vec3

class SensorNoiseCollector(
    context: Context,
    private val onSample: (linear: Boolean, accel: Vec3, gyro: Vec3?, tsMs: Long) -> Unit
) : SensorEventListener {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val linearAccel = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val rawAccel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private var latestGyro: Vec3? = null
    private var running = false

    fun start() {
        if (running) return
        running = true
        val periodUs = 20_000 // 50 Hz
        val targetAccel = linearAccel ?: rawAccel
        targetAccel?.let { sensorManager.registerListener(this, it, periodUs) }
        gyro?.let { sensorManager.registerListener(this, it, periodUs) }
    }

    fun stop() {
        if (!running) return
        running = false
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val tsMs = event.timestamp / 1_000_000L
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                latestGyro = Vec3(event.values[0].toDouble(), event.values[1].toDouble(), event.values[2].toDouble())
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                onSample(
                    true,
                    Vec3(event.values[0].toDouble(), event.values[1].toDouble(), event.values[2].toDouble()),
                    latestGyro,
                    tsMs
                )
            }
            Sensor.TYPE_ACCELEROMETER -> {
                if (linearAccel == null) {
                    onSample(
                        false,
                        Vec3(event.values[0].toDouble(), event.values[1].toDouble(), event.values[2].toDouble()),
                        latestGyro,
                        tsMs
                    )
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
