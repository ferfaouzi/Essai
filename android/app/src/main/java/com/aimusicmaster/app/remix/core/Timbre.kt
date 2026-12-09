package com.aimusicmaster.app.remix.core

import com.aimusicmaster.app.synth.Inst

/**
 * Instruments a track can be replayed with. Western instruments are real recorded samples from the GeneralUser GS
 * SoundFont (General MIDI program numbers); oriental ones (oud, qanun, nay, mezoued...) have no General MIDI sample,
 * so they use the app's own physical-model synthesiser (Karplus-Strong oud, plucked qanun, breathy nay).
 * [low]..[high]: playable range; notes outside are moved by octaves so the instrument sounds natural.
 */
enum class Timbre(
    val id: String,
    val program: Int = -1,
    val bank: Int = 0,
    val synth: Inst? = null,
    val low: Int = 0,
    val high: Int = 127,
    val drums: Boolean = false,
    val oriental: Boolean = false,
) {
    OUD("oud", synth = Inst.OUD, low = 40, high = 79, oriental = true),
    QANUN("qanun", synth = Inst.QANUN, low = 45, high = 93, oriental = true),
    NAY("nay", synth = Inst.NAY, low = 55, high = 91, oriental = true),
    MEZOUED("mezoued", synth = Inst.MEZOUED, low = 55, high = 86, oriental = true),
    GASBA("gasba", synth = Inst.GASBA, low = 60, high = 91, oriental = true),
    MANDOLE("mandole", synth = Inst.MANDOLE, low = 43, high = 81, oriental = true),
    GUMBRI("gumbri", synth = Inst.GUMBRI, low = 28, high = 55, oriental = true),
    VIOLIN_ORIENTAL("violin_oriental", synth = Inst.VIOLIN, low = 55, high = 96, oriental = true),
    PIANO("piano", program = 0, low = 21, high = 108),
    ELECTRIC_PIANO("electric_piano", program = 4, low = 28, high = 103),
    NYLON_GUITAR("nylon_guitar", program = 24, low = 40, high = 84),
    STEEL_GUITAR("steel_guitar", program = 25, low = 40, high = 84),
    ELECTRIC_GUITAR("electric_guitar", program = 27, low = 40, high = 86),
    DISTORTION_GUITAR("distortion_guitar", program = 30, low = 40, high = 86),
    VIOLIN("violin", program = 40, low = 55, high = 100),
    CELLO("cello", program = 42, low = 36, high = 76),
    STRINGS("strings", program = 48, low = 28, high = 96),
    HARP("harp", program = 46, low = 24, high = 103),
    FLUTE("flute", program = 73, low = 60, high = 96),
    CLARINET("clarinet", program = 71, low = 50, high = 91),
    ALTO_SAX("alto_sax", program = 65, low = 49, high = 81),
    TENOR_SAX("tenor_sax", program = 66, low = 44, high = 76),
    TRUMPET("trumpet", program = 56, low = 54, high = 86),
    ACCORDION("accordion", program = 21, low = 41, high = 89),
    ORGAN("organ", program = 16, low = 36, high = 96),
    SYNTH_PAD("synth_pad", program = 89, low = 36, high = 96),
    SITAR("sitar", program = 104, low = 48, high = 84),
    ACOUSTIC_BASS("acoustic_bass", program = 32, low = 28, high = 55),
    ELECTRIC_BASS("electric_bass", program = 33, low = 28, high = 60),
    SYNTH_BASS("synth_bass", program = 38, low = 24, high = 60),
    // drum kits: hits found on the drum track are replayed with these sounds at the same moments
    DARBOUKA("darbouka", synth = Inst.DOUM, drums = true, oriental = true),
    BENDIR("bendir", synth = Inst.BENDIR, drums = true, oriental = true),
    ACOUSTIC_KIT("acoustic_kit", program = 0, bank = 128, drums = true),
    ELECTRONIC_KIT("electronic_kit", program = 25, bank = 128, drums = true);

    val usesSoundFont get() = synth == null

    companion object {
        fun byId(id: String) = entries.firstOrNull { it.id == id }

        /** One-tap "make it oriental": the replacement for each separated track. */
        val ORIENTAL_PRESET = mapOf(
            "guitar" to OUD, "piano" to QANUN, "other" to NAY, "bass" to GUMBRI, "drums" to DARBOUKA,
        )

        fun melodic() = entries.filter { !it.drums }
        fun kits() = entries.filter { it.drums }
    }
}
