package com.irremote.tv

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs

/** Moves the pointer by tilting and turning the phone, like a magic remote. Hold it flat, top towards the TV. */
class AirMouse(context: Context, private val move: (Float, Float) -> Unit) : SensorEventListener {
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gyroscope = sensors?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private var last = 0L

    val available: Boolean = gyroscope != null

    var on = false
        set(value) {
            if (field == value || gyroscope == null) return
            field = value
            last = 0L
            if (value) sensors?.registerListener(this, gyroscope, SensorManager.SENSOR_DELAY_GAME) else sensors?.unregisterListener(this)
        }

    override fun onSensorChanged(event: SensorEvent) = turned(event.values[0], event.values[2], event.timestamp)

    /** Rates in radians per second around the phone's short side ([pitch]) and its screen ([yaw]). */
    fun turned(pitch: Float, yaw: Float, timeNs: Long) {
        val seconds = if (last == 0L) 0f else minOf((timeNs - last) / 1e9f, .1f)
        last = timeNs
        fun steady(rate: Float) = if (abs(rate) < TREMBLE) 0f else rate
        val x = -steady(yaw) * seconds * SPEED
        val y = -steady(pitch) * seconds * SPEED
        if (x != 0f || y != 0f) move(x, y)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        const val SPEED = 1100f // pointer steps per radian
        const val TREMBLE = .02f
    }
}
