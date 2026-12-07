package com.aimusicmaster.app.local

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import java.io.File
import java.security.MessageDigest
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Same artwork recipe as backend/app/covers.py: seeded by the song id, shaped by its waveform, black/gold/purple/blue. */
object CoverArt {
    private val PALETTES = listOf(
        intArrayOf(Color.rgb(10, 10, 14), Color.rgb(212, 175, 55), Color.rgb(124, 58, 237)),
        intArrayOf(Color.rgb(8, 8, 18), Color.rgb(59, 130, 246), Color.rgb(212, 175, 55)),
        intArrayOf(Color.rgb(12, 6, 20), Color.rgb(168, 85, 247), Color.rgb(34, 211, 238)),
        intArrayOf(Color.rgb(6, 6, 10), Color.rgb(245, 196, 81), Color.rgb(37, 99, 235)),
    )

    fun make(seed: String, waveform: List<Float>, dest: File, size: Int = 768) {
        val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray())
        val rnd = Random(digest.fold(0L) { acc, b -> acc * 31 + b })
        val (bg, a, b) = PALETTES[rnd.nextInt(PALETTES.size)].let { Triple(it[0], it[1], it[2]) }
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(bg)
        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { maskFilter = BlurMaskFilter(size / 6f, BlurMaskFilter.Blur.NORMAL); alpha = 140 }
        repeat(4) {
            glow.color = if (rnd.nextBoolean()) a else b
            glow.alpha = 140
            val r = rnd.nextInt(size / 4, size / 2).toFloat()
            c.drawCircle(rnd.nextInt(size).toFloat(), rnd.nextInt(size).toFloat(), r, glow)
        }
        val wf = waveform.ifEmpty { List(160) { rnd.nextFloat() } }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = maxOf(2f, size / 300f) }
        val cx = size / 2f
        val rings = rnd.nextInt(3, 7)
        for (k in 0 until rings) {
            val base = size * (0.16f + 0.06f * k)
            val path = Path()
            for (i in 0..wf.size) {
                val ang = 2 * Math.PI * i / wf.size
                val rr = base + wf[i % wf.size] * size * 0.05f * (1 + k * 0.3f)
                val x = cx + (rr * cos(ang)).toFloat()
                val y = cx + (rr * sin(ang)).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            line.color = if (k % 2 == 0) a else b
            c.drawPath(path, line)
        }
        c.drawCircle(cx, cx, size * 0.05f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = a })
        dest.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bmp.recycle()
    }
}
