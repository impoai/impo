package ai.impo.minigames

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sign
import kotlin.math.sqrt

/** Same weak perspective and variance-weighted expression fit as web/gnm/fit.mjs. */
internal class GnmFit(basis: ByteBuffer, private val action: String) {
    private val base = DoubleArray(33 * STRIDE) { (basis.float * 1000f).toDouble() }
    private val lower = (0 until POINTS).filter { base[it*3+1] < 259 && base[it*3+2] > 94 }.toIntArray()
    private val rows = Array(4) { DoubleArray(6) }
    private val row = DoubleArray(6)
    private val columns = Array(32) { DoubleArray(POINTS * 2) }
    private val residual = DoubleArray(POINTS * 2)
    private val coeff = DoubleArray(32)
    private var filtered = Double.NaN

    fun sample(xy: FloatArray, variance: FloatArray): Double? {
        if (xy.any { !it.isFinite() } || variance.any { !it.isFinite() || it < 0 }) {
            filtered = Double.NaN
            return null
        }
        val scale = pose(xy, variance)
        val value = when {
            !scale.isFinite() -> Double.NaN
            action == "tilt" -> (-atan2(rows[0][5] * sign(rows[0][4]), abs(rows[0][4])) / .42).coerceIn(-1.0, 1.0)
            else -> jaw(xy, variance, scale)
        }
        if (!value.isFinite()) {
            filtered = Double.NaN
            return null
        }
        filtered = if (filtered.isFinite()) .42 * filtered + .58 * value else value
        return floor(filtered * 32 + .5) / 32
    }

    private fun project(i: Int, axis: Int): Double {
        val j = i * 3
        return rows[3][axis] + rows[0][axis]*base[j] + rows[1][axis]*(base[j+1]-290) + rows[2][axis]*(base[j+2]-110)
    }

    private fun pose(xy: FloatArray, variance: FloatArray): Double {
        rows.forEach { it.fill(0.0) }
        var count = 0
        for (i in ANCHORS) {
            val x = xy[2*i].toDouble()
            val y = xy[2*i+1].toDouble()
            val v = variance[i].toDouble()
            if (!(x >= 0 && y >= 0 && x < 448 && y < 448 && v >= 0 && v < 144)) continue
            row[0] = base[3*i]
            row[1] = base[3*i+1] - 290
            row[2] = base[3*i+2] - 110
            row[3] = 1.0
            row[4] = x
            row[5] = y
            for (a in 0..3) for (b in 0..5) rows[a][b] += row[a]*row[b]/(9+v)
            count++
        }
        if (count < 34) return Double.NaN
        for (a in 0..3) {
            val d = rows[a][a]
            if (!(d > 1e-6)) return Double.NaN
            for (b in a..5) rows[a][b] /= d
            for (k in 0..3) if (k != a) {
                val f = rows[k][a]
                for (b in a..5) rows[k][b] -= f * rows[a][b]
            }
        }
        fun scale(axis: Int) = hypot(hypot(rows[0][axis], rows[1][axis]), rows[2][axis])
        val sx = scale(4)
        val sy = scale(5)
        if (!(sx > .6 && sx < 3.8 && sy > sx*.62 && sy < sx*1.5 &&
                rows[1][5] < -.45*sy && abs(rows[0][4]) > sx*.45)) return Double.NaN
        var error = 0.0
        count = 0
        for (i in ANCHORS) if (variance[i] < 100) {
            error += hypot(xy[i*2] - project(i, 4), xy[i*2+1] - project(i, 5))
            count++
        }
        return if (count > 28 && error/count < 12*sx) sx else Double.NaN
    }

    private fun jaw(xy: FloatArray, variance: FloatArray, scale: Double): Double {
        var good = 0
        for (i in lower) {
            val w = sqrt(9.0 / (9.0 + variance[i])) / scale
            if (w*scale > .3) good++
            for (axis in 0..1) {
                val a = 2*i + axis
                val b = axis + 4
                residual[a] = w * (xy[a] - project(i, b))
                for (k in columns.indices) {
                    val j = (k+1)*STRIDE + 3*i
                    columns[k][a] = w*(rows[0][b]*base[j] + rows[1][b]*base[j+1] + rows[2][b]*base[j+2])
                }
            }
        }
        if (good < lower.size * .45) return Double.NaN
        coeff.fill(0.0)
        repeat(3) {
            for (k in columns.indices) {
                val col = columns[k]
                var dot = 0.0
                var norm = 0.0
                for (i in lower) {
                    val a = 2*i
                    dot += residual[a]*col[a] + residual[a+1]*col[a+1]
                    norm += col[a]*col[a] + col[a+1]*col[a+1]
                }
                val value = ((dot + coeff[k]*norm)/(norm+18)).coerceIn(-4.0, 4.0)
                val delta = value - coeff[k]
                coeff[k] = value
                for (i in lower) {
                    residual[2*i] -= col[2*i]*delta
                    residual[2*i+1] -= col[2*i+1]*delta
                }
            }
        }
        fun vertex(j: Int): Double {
            var value = base[j]
            for (k in coeff.indices) value += coeff[k]*base[(k+1)*STRIDE+j]
            return value
        }
        fun gap(up: Int, down: Int): Double {
            fun diff(axis: Int) = vertex(up*3+axis) - vertex(down*3+axis)
            return hypot(hypot(diff(0), diff(1)), diff(2))
        }
        val sum = gap(233, 226) + gap(234, 227) + gap(603, 597) + gap(320, 311)
        return ((sum/4-1.5)/15).coerceIn(0.0, 1.0)
    }

    fun clear() {
        filtered = Double.NaN
        row.fill(0.0)
        rows.forEach { it.fill(0.0) }
        coeff.fill(0.0)
        columns.forEach { it.fill(0.0) }
        residual.fill(0.0)
    }

    companion object {
        const val POINTS = 729
        const val STRIDE = POINTS * 3
        private val ANCHORS = intArrayOf(
            245,246,613,60,445,59,444,242,610,26,241,609,412,240,446,61,434,49,7,46,431,4,405,19,
            3,197,568,538,167,5,539,168,0,436,51,569,198,186,557,58,15,430,45,443,401,27,413,182,
            553,452,68,20,40,466,83,425,406,1,196,567,520,149,78,8,213,67,16,199,570,181,552,185
        )
    }
}
