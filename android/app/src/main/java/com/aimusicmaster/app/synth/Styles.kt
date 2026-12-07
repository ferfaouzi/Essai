package com.aimusicmaster.app.synth

enum class Harmony { DRONE, CHORDS, STABS, SKANK, ARP, NONE }

/**
 * How a style is played: meter, percussion patterns ('X' accent, 'x' normal, 'o' ghost, '.' rest; one char per step),
 * bass rhythm ('R' root, 'F' fifth, 'O' octave, '.' rest), instruments for each role, harmony and usual modes.
 */
data class StyleProfile(
    val id: String,
    val beats: Int,
    val steps: Int,
    val drums: Map<Inst, String>,
    val bass: String,
    val bassInst: Inst,
    val lead: Inst,
    val answer: Inst,
    val solo: Inst,
    val harmony: Harmony,
    val pad: Inst?,
    val arabic: Boolean,
    val sadScales: List<Scale>,
    val happyScales: List<Scale>,
    val swing: Float = 0f,
    val humanize: Boolean = true,
    val chorusExtra: Map<Inst, String> = emptyMap(),
    val noteRate: Int = 2,            // melody subdivision per beat (1 = slow, 2 = eighths, 3 = busy)
    val fill: Inst? = Inst.TEK,
) {
    val stepsPerBar get() = beats * steps
}

private val AR_SAD = listOf(Scale.BAYATI, Scale.HIJAZ, Scale.KURD, Scale.SABA, Scale.NAHAWAND)
private val AR_HAPPY = listOf(Scale.HIJAZ, Scale.RAST, Scale.BAYATI)
private val W_SAD = listOf(Scale.MINOR, Scale.HARMONIC_MINOR)
private val W_HAPPY = listOf(Scale.MAJOR)

private fun p(vararg pairs: Pair<Inst, String>) = mapOf(*pairs)

// 2/4 and 4/4 use 4 steps per beat; 6/8 and 12/8 use 3 steps per dotted beat.
val STYLES: Map<String, StyleProfile> = listOf(
    StyleProfile("mezoued", 2, 4, p(Inst.DOUM to "X..x....", Inst.TEK to "..x.x.xx", Inst.KA to ".o...o..", Inst.BENDIR to "X...X..."),
        "R..R.F..", Inst.BASS, Inst.MEZOUED, Inst.TEK, Inst.MEZOUED, Harmony.DRONE, Inst.ACCORDION, true, AR_SAD, AR_HAPPY,
        chorusExtra = p(Inst.CLAP to "....X..."), noteRate = 3),
    StyleProfile("rkrouki", 2, 3, p(Inst.DOUM to "X...x.", Inst.TEK to "..x..x", Inst.KA to ".o..o.", Inst.BENDIR to "X..X.."),
        "R..F..", Inst.BASS, Inst.MEZOUED, Inst.TEK, Inst.MEZOUED, Harmony.DRONE, null, true, listOf(Scale.HIJAZ, Scale.BAYATI), AR_HAPPY,
        chorusExtra = p(Inst.CLAP to "...X.X"), noteRate = 3),
    StyleProfile("gasba", 2, 3, p(Inst.BENDIR to "X..x..", Inst.KA to "...o.o"),
        "R.....", Inst.BASS, Inst.GASBA, Inst.GASBA, Inst.GASBA, Harmony.DRONE, null, true, AR_SAD, AR_HAPPY,
        chorusExtra = p(Inst.CLAP to "...X.."), noteRate = 2, fill = Inst.BENDIR),
    StyleProfile("stambali", 4, 3, p(Inst.SHAKER to "X.xX.xX.xX.x", Inst.BENDIR to "X.....X....."),
        "R..R.FR..O.F", Inst.GUMBRI, Inst.GUMBRI, Inst.SHAKER, Inst.GUMBRI, Harmony.NONE, null, true,
        listOf(Scale.MINOR_PENTA, Scale.KURD), listOf(Scale.MINOR_PENTA), noteRate = 2, fill = Inst.SHAKER),
    StyleProfile("tunisian_chaabi", 2, 4, p(Inst.DOUM to "X...X...", Inst.TEK to "..x..xx.", Inst.KA to ".o.o...o", Inst.RIQ to "x.x.x.x."),
        "R...F...", Inst.BASS, Inst.VIOLIN, Inst.OUD, Inst.ORGAN, Harmony.DRONE, Inst.ORGAN, true, AR_SAD, AR_HAPPY, noteRate = 3),
    StyleProfile("tunisian_rap", 4, 4, p(Inst.KICK to "X.........X..x..", Inst.SNARE to "........X.......", Inst.HAT to "x.x.x.x.x.xxx.x.",
        Inst.TEK to "......x.......x."), "R.........R.....", Inst.SUB808, Inst.OUD, Inst.PIANO, Inst.OUD, Harmony.CHORDS, Inst.PAD, true,
        listOf(Scale.HIJAZ, Scale.HARMONIC_MINOR, Scale.KURD), listOf(Scale.HARMONIC_MINOR), humanize = false, noteRate = 2, fill = Inst.HAT),
    StyleProfile("tunisian_pop", 4, 4, p(Inst.KICK to "X.......X.X.....", Inst.SNARE to "....X.......X...", Inst.HAT to "x.x.x.x.x.x.x.x.",
        Inst.DOUM to "X.....X.........", Inst.TEK to "..x...x...x.x.x."), "R..R..F.R..R..O.", Inst.SYNTH_BASS, Inst.SYNTH_LEAD, Inst.OUD,
        Inst.MEZOUED, Harmony.CHORDS, Inst.PAD, true, AR_SAD, AR_HAPPY, noteRate = 2),
    StyleProfile("rai", 4, 4, p(Inst.KICK to "X.....X.X.......", Inst.CLAP to "....X.......X...", Inst.TEK to "..x...x...x...x.",
        Inst.HAT to "x.x.x.x.x.x.x.x."), "R..R..F.R..R..F.", Inst.SYNTH_BASS, Inst.SYNTH_LEAD, Inst.ACCORDION, Inst.SAX,
        Harmony.CHORDS, Inst.PAD, true, listOf(Scale.HIJAZ, Scale.HARMONIC_MINOR), listOf(Scale.HIJAZ, Scale.HARMONIC_MINOR), swing = 0.18f),
    StyleProfile("rai_sentimental", 4, 4, p(Inst.KICK to "X.......X.......", Inst.CLAP to "....X.......X...", Inst.TEK to "......x.......x.",
        Inst.HAT to "x...x...x...x..."), "R.......F.......", Inst.SYNTH_BASS, Inst.SAX, Inst.ACCORDION, Inst.SAX, Harmony.CHORDS,
        Inst.STRINGS, true, listOf(Scale.HIJAZ, Scale.HARMONIC_MINOR, Scale.NAHAWAND), listOf(Scale.HIJAZ), swing = 0.15f, noteRate = 1),
    StyleProfile("chaoui", 2, 3, p(Inst.BENDIR to "X..X.x", Inst.DOUM to "X.....", Inst.KA to ".o..o."),
        "R..F..", Inst.BASS, Inst.GASBA, Inst.GASBA, Inst.GASBA, Harmony.DRONE, null, true, AR_SAD, AR_HAPPY,
        chorusExtra = p(Inst.CLAP to "...X.."), noteRate = 3, fill = Inst.BENDIR),
    StyleProfile("kabyle", 2, 3, p(Inst.BENDIR to "X..x..", Inst.DOUM to "X.....", Inst.TEK to "..x.xx"),
        "R..F..", Inst.BASS, Inst.MANDOLE, Inst.NAY, Inst.MANDOLE, Harmony.DRONE, null, true, AR_SAD, listOf(Scale.RAST, Scale.MAJOR),
        chorusExtra = p(Inst.CLAP to "...X.."), noteRate = 3),
    StyleProfile("algerian_chaabi", 4, 4, p(Inst.DOUM to "X.......X.......", Inst.TEK to "....x..x....x.x.", Inst.KA to "..o.......o....."),
        "R...F...R...F...", Inst.BASS, Inst.MANDOLE, Inst.PIANO, Inst.QANUN, Harmony.STABS, Inst.PIANO, true, AR_SAD, AR_HAPPY, swing = 0.2f),
    StyleProfile("moroccan_chaabi", 2, 3, p(Inst.DOUM to "X..x..", Inst.TEK to ".x.x.x", Inst.BENDIR to "X..X.."),
        "R..F..", Inst.BASS, Inst.VIOLIN, Inst.OUD, Inst.VIOLIN, Harmony.DRONE, null, true, AR_SAD, AR_HAPPY,
        chorusExtra = p(Inst.CLAP to "...X.X"), noteRate = 3),
    StyleProfile("gnawa", 4, 3, p(Inst.SHAKER to "X.xX.xX.xX.x", Inst.BENDIR to "X.....X....."),
        "R..R..F.OR..", Inst.GUMBRI, Inst.GUMBRI, Inst.SHAKER, Inst.GUMBRI, Harmony.NONE, null, true,
        listOf(Scale.MINOR_PENTA), listOf(Scale.MINOR_PENTA), fill = Inst.SHAKER),
    StyleProfile("aita", 2, 3, p(Inst.TEK to "x.xx.x", Inst.BENDIR to "X..X..", Inst.DOUM to "X....."),
        "R..F..", Inst.BASS, Inst.VIOLIN, Inst.OUD, Inst.VIOLIN, Harmony.DRONE, null, true, AR_SAD, AR_HAPPY, noteRate = 3),
    StyleProfile("moroccan_pop", 4, 4, p(Inst.KICK to "X.......X..X....", Inst.SNARE to "....X.......X...", Inst.HAT to "x.x.x.x.x.x.x.x.",
        Inst.TEK to "..x...x.....x.x."), "R..R....R..R..F.", Inst.SYNTH_BASS, Inst.SYNTH_LEAD, Inst.OUD, Inst.VIOLIN,
        Harmony.CHORDS, Inst.PAD, true, AR_SAD, AR_HAPPY),
    StyleProfile("egyptian_pop", 4, 4, p(Inst.DOUM to "X.......X.......", Inst.TEK to "..x...x.....x...", Inst.KA to ".o.o..o..o.o..o.",
        Inst.RIQ to "x.x.x.x.x.x.x.x."), "R.....R.R...F...", Inst.BASS, Inst.STRINGS, Inst.ACCORDION, Inst.ACCORDION,
        Harmony.CHORDS, Inst.STRINGS, true, AR_SAD, AR_HAPPY),
    StyleProfile("lebanese_pop", 4, 4, p(Inst.DOUM to "X.X...X.X.......", Inst.TEK to "....x.....x.x.x.", Inst.KICK to "X.......X.......",
        Inst.SNARE to "....X.......X..."), "R.R...R.R...F...", Inst.BASS, Inst.OUD, Inst.VIOLIN, Inst.MANDOLE,
        Harmony.CHORDS, Inst.STRINGS, true, AR_SAD, AR_HAPPY, chorusExtra = p(Inst.CLAP to "....X.......X...")),
    StyleProfile("khaliji", 2, 3, p(Inst.DOUM to "X..x..", Inst.CLAP to "...X.X", Inst.TEK to ".x...."),
        "R..R..", Inst.BASS, Inst.OUD, Inst.QANUN, Inst.OUD, Harmony.DRONE, Inst.STRINGS, true, AR_SAD, AR_HAPPY),
    StyleProfile("tarab", 4, 4, p(Inst.DOUM to "X.......X.......", Inst.TEK to "..x...x.....x...", Inst.RIQ to "x...x...x...x..."),
        "R.......R.......", Inst.BASS, Inst.VIOLIN, Inst.QANUN, Inst.NAY, Harmony.DRONE, Inst.STRINGS, true,
        listOf(Scale.BAYATI, Scale.SABA, Scale.RAST, Scale.HIJAZ), listOf(Scale.RAST, Scale.BAYATI), noteRate = 2, fill = Inst.RIQ),
    StyleProfile("pop", 4, 4, p(Inst.KICK to "X.......X.X.....", Inst.SNARE to "....X.......X...", Inst.HAT to "x.x.x.x.x.x.x.x."),
        "R.R.....R.R...F.", Inst.SYNTH_BASS, Inst.SYNTH_LEAD, Inst.PIANO, Inst.EGUITAR, Harmony.CHORDS, Inst.PAD, false, W_SAD, W_HAPPY,
        humanize = false, fill = Inst.SNARE),
    StyleProfile("rock", 4, 4, p(Inst.KICK to "X.....X.X.......", Inst.SNARE to "....X.......X...", Inst.OPENHAT to "x.x.x.x.x.x.x.x."),
        "R.R.R.R.R.R.R.R.", Inst.BASS, Inst.EGUITAR, Inst.EGUITAR, Inst.EGUITAR, Harmony.CHORDS, Inst.EGUITAR, false, W_SAD, W_HAPPY,
        chorusExtra = p(Inst.CRASH to "X..............."), fill = Inst.TOM),
    StyleProfile("rap", 4, 4, p(Inst.KICK to "X.........X..x..", Inst.SNARE to "........X.......", Inst.HAT to "x.x.x.x.x.xxx.x."),
        "R.........R.....", Inst.SUB808, Inst.PIANO, Inst.PIANO, Inst.SYNTH_LEAD, Harmony.CHORDS, Inst.PAD, false,
        listOf(Scale.MINOR, Scale.HARMONIC_MINOR), listOf(Scale.MINOR), humanize = false, fill = Inst.HAT),
    StyleProfile("rnb", 4, 4, p(Inst.KICK to "X......X..X.....", Inst.SNARE to "....X.......X...", Inst.HAT to "x.xxx.x.x.xxx.x."),
        "R......R..F.....", Inst.SYNTH_BASS, Inst.PIANO, Inst.PAD, Inst.SAX, Harmony.CHORDS, Inst.PAD, false, W_SAD, W_HAPPY,
        swing = 0.12f, noteRate = 1),
    StyleProfile("jazz", 4, 3, p(Inst.OPENHAT to "X..x.xX..x.x", Inst.KICK to "X...........", Inst.SNARE to "........o..."),
        "R..F..O..F..", Inst.BASS, Inst.SAX, Inst.PIANO, Inst.SAX, Harmony.STABS, Inst.PIANO, false, W_SAD, W_HAPPY, fill = Inst.SNARE),
    StyleProfile("blues", 4, 3, p(Inst.HAT to "X.xX.xX.xX.x", Inst.KICK to "X.....X.....", Inst.SNARE to "...X.....X.."),
        "R.FR.FR.OR.F", Inst.BASS, Inst.EGUITAR, Inst.PIANO, Inst.EGUITAR, Harmony.CHORDS, Inst.ORGAN, false,
        listOf(Scale.BLUES), listOf(Scale.BLUES), fill = Inst.SNARE),
    StyleProfile("reggae", 4, 4, p(Inst.KICK to "........X.......", Inst.SNARE to "........X.......", Inst.HAT to "x.x.x.x.x.x.x.x."),
        "R..R....F..R....", Inst.BASS, Inst.ORGAN, Inst.GUITAR, Inst.ORGAN, Harmony.SKANK, Inst.GUITAR, false, W_SAD, W_HAPPY,
        swing = 0.1f, fill = Inst.SNARE),
    StyleProfile("afrobeat", 4, 4, p(Inst.KICK to "X..x..X...X..x..", Inst.SNARE to "....X.......X...", Inst.SHAKER to "xxxxxxxxxxxxxxxx",
        Inst.CLAP to "......X......X.."), "R..R..F...R..F..", Inst.BASS, Inst.GUITAR, Inst.SAX, Inst.SAX, Harmony.SKANK, Inst.GUITAR, false,
        W_SAD, W_HAPPY, fill = Inst.TOM),
    StyleProfile("edm", 4, 4, p(Inst.KICK to "X...X...X...X...", Inst.CLAP to "....X.......X...", Inst.OPENHAT to "..x...x...x...x.",
        Inst.HAT to "xxxxxxxxxxxxxxxx"), ".RRR.RRR.RRR.RRR", Inst.SYNTH_BASS, Inst.SYNTH_LEAD, Inst.SYNTH_LEAD, Inst.SYNTH_LEAD,
        Harmony.ARP, Inst.PAD, false, W_SAD, W_HAPPY, humanize = false, chorusExtra = p(Inst.CRASH to "X..............."), fill = Inst.SNARE),
    StyleProfile("house", 4, 4, p(Inst.KICK to "X...X...X...X...", Inst.CLAP to "....X.......X...", Inst.OPENHAT to "..x...x...x...x.",
        Inst.HAT to "x.x.x.x.x.x.x.x."), "..R...R...R...R.", Inst.SYNTH_BASS, Inst.PIANO, Inst.SYNTH_LEAD, Inst.PIANO, Harmony.STABS,
        Inst.PIANO, false, W_SAD, W_HAPPY, humanize = false, fill = Inst.CLAP),
    StyleProfile("techno", 4, 4, p(Inst.KICK to "X...X...X...X...", Inst.OPENHAT to "..x...x...x...x.", Inst.HAT to "xxxxxxxxxxxxxxxx",
        Inst.CLAP to "....X.......X..."), "R.RRR.RRR.RRR.RR", Inst.SYNTH_BASS, Inst.SYNTH_LEAD, Inst.SYNTH_LEAD, Inst.SYNTH_LEAD,
        Harmony.ARP, Inst.PAD, false, listOf(Scale.MINOR), listOf(Scale.MINOR), humanize = false, noteRate = 1, fill = Inst.HAT),
    StyleProfile("classical", 4, 4, emptyMap(), "R.......F.......", Inst.STRINGS, Inst.VIOLIN, Inst.PIANO, Inst.PIANO,
        Harmony.CHORDS, Inst.STRINGS, false, W_SAD, W_HAPPY, noteRate = 2, fill = null),
    StyleProfile("cinematic", 4, 4, p(Inst.TOM to "X.....x.X.......", Inst.CRASH to "................"),
        "R.......R.......", Inst.STRINGS, Inst.STRINGS, Inst.CHOIR, Inst.CHOIR, Harmony.CHORDS, Inst.CHOIR, false,
        listOf(Scale.MINOR, Scale.HARMONIC_MINOR), W_HAPPY, noteRate = 1, chorusExtra = p(Inst.TOM to "X.x.X.x.X.x.X.xx"), fill = Inst.TOM),
).associateBy { it.id }

/** Studio instrument ids (catalog) mapped to engine sounds and the role they can take. */
val CATALOG_INSTRUMENTS: Map<String, Inst> = mapOf(
    "mezoued" to Inst.MEZOUED, "gasba" to Inst.GASBA, "oud" to Inst.OUD, "qanun" to Inst.QANUN, "nay" to Inst.NAY,
    "violin" to Inst.VIOLIN, "gumbri" to Inst.GUMBRI, "mandole" to Inst.MANDOLE, "accordion" to Inst.ACCORDION,
    "saxophone" to Inst.SAX, "piano" to Inst.PIANO, "acoustic_guitar" to Inst.GUITAR, "electric_guitar" to Inst.EGUITAR,
    "electronic_bass" to Inst.SYNTH_BASS, "808" to Inst.SUB808, "synth" to Inst.SYNTH_LEAD, "strings" to Inst.STRINGS,
    "orchestra" to Inst.STRINGS, "choir" to Inst.CHOIR,
    "darbouka" to Inst.TEK, "bendir" to Inst.BENDIR, "handclaps" to Inst.CLAP, "modern_drums" to Inst.KICK,
)

val LEAD_CAPABLE = setOf(Inst.MEZOUED, Inst.GASBA, Inst.NAY, Inst.VIOLIN, Inst.SAX, Inst.ACCORDION, Inst.SYNTH_LEAD,
    Inst.EGUITAR, Inst.QANUN, Inst.OUD, Inst.MANDOLE, Inst.PIANO, Inst.GUITAR, Inst.STRINGS, Inst.ORGAN)
