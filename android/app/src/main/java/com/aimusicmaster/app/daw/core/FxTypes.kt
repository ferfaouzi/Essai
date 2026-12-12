package com.aimusicmaster.app.daw.core

/**
 * A parameter of an effect. [choices] > 0 means a list of named options (value = index), shown as buttons; the
 * names are text keys "fxc_<key>_<index>".
 */
data class ParamSpec(
    val key: String,
    val min: Float,
    val max: Float,
    val default: Float,
    val unit: String = "",
    val choices: Int = 0,
    /** Logarithmic slider (frequencies, times). */
    val log: Boolean = false,
)

private fun p(key: String, min: Float, max: Float, def: Float, unit: String = "", log: Boolean = false) = ParamSpec(key, min, max, def, unit, 0, log)
private fun choice(key: String, n: Int, def: Int = 0) = ParamSpec(key, 0f, (n - 1).toFloat(), def.toFloat(), "", n)

/** Every effect of the studio; text keys are "fx_<name in lower case>". */
enum class FxType(val params: List<ParamSpec>) {
    EQ10(EQ_FREQS.indices.map { p("b$it", -12f, 12f, 0f, "dB") } + p("out", -12f, 12f, 0f, "dB")),
    COMPRESSOR(listOf(p("thr", -60f, 0f, -18f, "dB"), p("ratio", 1f, 20f, 4f, ":1"), p("att", 0.1f, 100f, 10f, "ms", true),
        p("rel", 10f, 1000f, 120f, "ms", true), p("makeup", 0f, 24f, 3f, "dB"))),
    REVERB(listOf(p("mix", 0f, 1f, 0.25f), p("size", 0f, 1f, 0.7f), p("damp", 0f, 1f, 0.4f), p("pre", 0f, 100f, 12f, "ms"))),
    DELAY(listOf(p("time", 10f, 2000f, 375f, "ms", true), choice("sync", 5, 0), p("fb", 0f, 0.95f, 0.35f), p("mix", 0f, 1f, 0.25f),
        choice("pingpong", 2, 1), p("tone", 1000f, 20000f, 7000f, "Hz", true))),
    CHORUS(listOf(p("rate", 0.05f, 5f, 0.8f, "Hz", true), p("depth", 0.5f, 10f, 3f, "ms"), p("mix", 0f, 1f, 0.45f))),
    DISTORTION(listOf(p("drive", 0f, 40f, 14f, "dB"), p("tone", 500f, 12000f, 4500f, "Hz", true), p("mix", 0f, 1f, 1f), p("out", -24f, 6f, -8f, "dB"))),
    PITCH_SHIFT(listOf(p("semi", -12f, 12f, 0f, "st"), p("cents", -50f, 50f, 0f, "ct"), p("mix", 0f, 1f, 1f))),
    PITCH_CORRECT(listOf(choice("key", 12, 0), choice("scale", 4, 0), p("speed", 0f, 1f, 0.6f), p("mix", 0f, 1f, 1f))),
    AUTOTUNE(listOf(choice("key", 12, 0), choice("scale", 4, 0), p("speed", 0f, 1f, 0f), p("mix", 0f, 1f, 1f))),
    NOISE_REDUCTION(listOf(p("amount", 0f, 30f, 14f, "dB"), p("sens", 0f, 1f, 0.5f))),
    VOCAL_ENHANCER(listOf(p("amount", 0f, 1f, 0.6f), p("air", 0f, 1f, 0.5f), p("deess", 0f, 1f, 0.4f))),
    BASS_BOOST(listOf(p("amount", 0f, 15f, 6f, "dB"), p("freq", 40f, 200f, 90f, "Hz", true), p("harm", 0f, 1f, 0.3f))),
    STEREO_WIDTH(listOf(p("width", 0f, 2f, 1.4f), p("bassmono", 0f, 300f, 120f, "Hz"))),
    LIMITER(listOf(p("gain", 0f, 18f, 0f, "dB"), p("ceil", -12f, 0f, -1f, "dB"), p("rel", 10f, 500f, 80f, "ms", true))),
    MASTERING(listOf(choice("preset", 5, 0), p("loud", 0f, 12f, 4f, "dB"), p("width", 0f, 1.6f, 1.1f), p("ceil", -3f, 0f, -1f, "dB")));

    fun param(key: String): ParamSpec = params.firstOrNull { it.key == key } ?: error("$name has no parameter $key")

    companion object {
        /** Effects offered in the "Add effect" list, in this order. */
        val MENU = listOf(EQ10, COMPRESSOR, REVERB, DELAY, CHORUS, DISTORTION, PITCH_SHIFT, PITCH_CORRECT, AUTOTUNE,
            NOISE_REDUCTION, VOCAL_ENHANCER, BASS_BOOST, STEREO_WIDTH, LIMITER, MASTERING)
    }
}

val EQ_FREQS = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)

/** Delay sync divisions (choice "sync"): 0 = free time in ms, then 1/4, 1/8, 1/8 dotted, 1/16 of a bar of 4/4. */
val DELAY_SYNC_BEATS = floatArrayOf(0f, 1f, 0.5f, 0.75f, 0.25f)

/** Scales for pitch correction (choice "scale"): chromatic, major, minor, Hijaz (maqam on the tonic). */
val SCALES: Array<IntArray> = arrayOf(
    IntArray(12) { it },
    intArrayOf(0, 2, 4, 5, 7, 9, 11),
    intArrayOf(0, 2, 3, 5, 7, 8, 10),
    intArrayOf(0, 1, 4, 5, 7, 8, 10),
)
