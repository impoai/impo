package ai.impo.minigames

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import android.view.View
import kotlin.math.round

/** Screen axes, zeroed at the player's chosen grip. No compass or hardware coordinates cross the bridge. */
internal class TiltControl(private val view: View, private val emit: (Int, Float, Float, Boolean) -> Unit) {
    companion object {
        fun available(context: Context): Boolean {
            val sensors = context.getSystemService(SensorManager::class.java) ?: return false
            return sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null &&
                sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) != null
        }
    }

    private var listener: SensorEventListener? = null
    private var active: Int? = null
    private var reference = -1
    private var x0 = 0f
    private var y0 = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var last = 0L
    private var cooldown = 0L

    fun center(key: Int) {
        if (key == active) reference = -1
    }

    fun stop(key: Int? = null) {
        if (key != null && key != active) return
        val old = listener
        listener = null
        active = null
        if (old != null) view.context.getSystemService(SensorManager::class.java)?.unregisterListener(old)
        reference = -1
        last = 0L
        cooldown = 0L
        x0 = 0f; y0 = 0f; lastX = 0f; lastY = 0f
    }

    /** [keep] is asked before every sample. The first no ends the control. */
    fun start(key: Int, keep: (() -> Boolean)? = null): Boolean {
        if (listener != null) return false
        val sensors = view.context.getSystemService(SensorManager::class.java) ?: return false
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: return false
        val listenerForPage = object : SensorEventListener {
            private val matrix = FloatArray(9)
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            override fun onSensorChanged(event: SensorEvent) {
                if (listener !== this) return
                if (keep?.invoke() == false) return stop(key)
                if (!view.isShown || !view.hasWindowFocus()) return
                val now = event.timestamp / 1_000_000
                if (now - last < 30) return
                SensorManager.getRotationMatrixFromVector(matrix, event.values)
                val rotation = view.display?.rotation ?: return
                val a = -matrix[6]
                val b = matrix[7]
                val (x,y) = when (rotation) {
                    Surface.ROTATION_90 -> -b to a
                    Surface.ROTATION_180 -> -a to -b
                    Surface.ROTATION_270 -> b to -a
                    else -> a to b
                }
                if (!x.isFinite() || !y.isFinite()) return
                if (reference != rotation) {
                    reference = rotation
                    x0 = x; y0 = y
                    last = 0L
                }
                val dx = x - lastX
                val dy = y - lastY
                val dt = (now - last) / 1000f
                val flick = now >= cooldown && dt in 0.025f..0.12f && dx*dx+dy*dy > 6.25f*dt*dt
                if (flick) cooldown = now + 520
                last = now; lastX = x; lastY = y
                fun axis(delta: Float) = round((delta / .4f).coerceIn(-1f,1f)*32f)/32f
                emit(key, axis(x-x0), axis(y-y0), flick)
            }
        }
        reference = -1
        active = key
        listener = listenerForPage
        if (runCatching { sensors.registerListener(listenerForPage, sensor, 33_333) }.getOrDefault(false)) return true
        stop()
        return false
    }
}
