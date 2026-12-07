package com.aimusicmaster.app.local.offline

import com.aimusicmaster.app.data.LyricsIn
import com.aimusicmaster.app.data.SuggestedSettingsDto
import com.aimusicmaster.app.local.LocalCatalog
import kotlin.random.Random

/** Themes the local lyricist knows (each has its own phrase bank and musical defaults). */
enum class Theme { LOVE, SAD, JOY, LIFE }

/** What the app understood from a request, without any AI: theme, language, styles, tempo, mood, key. */
data class SongIdea(
    val theme: Theme,
    val language: String,
    val bankLanguage: String,
    val explicitStyles: List<String>,
    val settings: SuggestedSettingsDto,
)

/**
 * Keyword analysis of the user's idea (Arabic, Tunisian, French, English). Used by both the AI lyricist
 * (to prefill settings) and the phrase-bank lyricist, and for the "suggest styles" feature.
 */
class SongIdeas(private val catalog: LocalCatalog) {

    fun bankLanguage(lang: String): String = when (lang) {
        "tn", "dz", "ma" -> "tn"
        "msa", "eg", "lb" -> "msa"
        "fr" -> "fr"
        else -> "en"
    }

    fun detectLanguage(text: String): String {
        val arabic = text.count { it in '؀'..'ۿ' }
        val latin = text.count { it in 'a'..'z' || it in 'A'..'Z' }
        if (arabic > latin) {
            return if (TN_MARKERS.any { it in text }) "tn" else if (MSA_MARKERS.any { it in text }) "msa" else "tn"
        }
        val words = text.lowercase().split(Regex("[^\\p{L}']+")).toSet()
        val fr = words.count { it in FR_WORDS } + if (text.any { it in "éèêàçùâôî" }) 2 else 0
        val en = words.count { it in EN_WORDS }
        return if (fr >= en && fr > 0) "fr" else "en"
    }

    fun theme(req: LyricsIn): Theme {
        when (req.songType) {
            "romantic" -> return Theme.LOVE
            "sad" -> return Theme.SAD
            "wedding", "family_names", "children", "comedy" -> return Theme.JOY
            "social", "protest", "patriotic", "motivational", "rap", "freestyle", "religious" -> return Theme.LIFE
        }
        val text = (req.idea + " " + req.existingLyrics.take(400)).lowercase()
        val scores = Theme.entries.associateWith { t -> KEYWORDS.getValue(t).count { it in text } }.toMutableMap()
        when (req.mood) {
            "romantic" -> scores[Theme.LOVE] = scores.getValue(Theme.LOVE) + 2
            "sad", "melancholic", "nostalgic", "dark" -> scores[Theme.SAD] = scores.getValue(Theme.SAD) + 2
            "happy", "festive", "playful" -> scores[Theme.JOY] = scores.getValue(Theme.JOY) + 2
            "hopeful", "epic", "angry" -> scores[Theme.LIFE] = scores.getValue(Theme.LIFE) + 2
        }
        val best = scores.maxByOrNull { it.value }!!
        return if (best.value == 0) Theme.LOVE else best.key
    }

    /** Style ids whose name (any UI language) or id appears in the text. */
    fun stylesIn(text: String): List<String> {
        val t = " " + fold(text) + " "
        return catalog.dto.styles.filter { s ->
            val names = s.names.values.map { fold(it.substringBefore(" (")) } + s.id.replace('_', ' ')
            names.any { n -> n.length >= 3 && t.contains(n) }
        }.sortedByDescending { s -> s.names.values.maxOf { it.length } }.map { it.id }.take(3)
    }

    fun instrumentsIn(text: String): List<String> {
        val t = fold(text)
        return catalog.dto.instruments.filter { i ->
            (i.names.values.map { fold(it.substringBefore(" (")) } + i.id.replace('_', ' ')).any { it.length >= 3 && it in t }
        }.map { it.id }.take(6)
    }

    fun analyze(req: LyricsIn, seed: Int): SongIdea {
        val rnd = Random(seed)
        val lang = req.language.ifBlank { detectLanguage(req.idea + " " + req.existingLyrics) }
        val theme = theme(req)
        val text = req.idea + " " + (req.settings?.customStyle ?: "")
        val explicit = (req.settings?.styles.orEmpty() + stylesIn(text)).filter { it in catalog.styleById }.distinct().take(3)
        val rap = req.songType in setOf("rap", "freestyle")
        val styles = explicit.ifEmpty { listOf(defaultStyle(lang, theme, rap)) }
        val main = catalog.styleById.getValue(styles[0])
        val lo = main.bpm.getOrElse(0) { 90 }
        val hi = main.bpm.getOrElse(1) { 120 }
        val pos = when (theme) { Theme.SAD -> 0.15; Theme.LOVE -> 0.4; Theme.LIFE -> 0.5; Theme.JOY -> 0.75 } + rnd.nextDouble(-0.1, 0.1)
        val bpm = req.settings?.bpm ?: (lo + (hi - lo) * pos.coerceIn(0.0, 1.0)).toInt().coerceIn(60, 200)
        val mood = req.mood.ifBlank { req.settings?.mood.orEmpty() }.ifBlank {
            when (theme) { Theme.LOVE -> "romantic"; Theme.SAD -> "melancholic"; Theme.JOY -> "festive"; Theme.LIFE -> "hopeful" }
        }
        val arabicStyle = main.region in ARABIC_REGIONS
        val keys = if (arabicStyle) when (theme) {
            Theme.SAD -> listOf("Maqam Bayati", "Maqam Saba", "Maqam Kurd")
            Theme.LOVE -> listOf("Maqam Kurd", "Maqam Nahawand", "Maqam Bayati")
            Theme.JOY -> listOf("Maqam Rast", "Maqam Hijaz")
            Theme.LIFE -> listOf("Maqam Hijaz", "Maqam Nahawand", "Maqam Kurd")
        } else when (theme) {
            Theme.SAD -> listOf("A minor", "D minor", "E minor")
            Theme.LOVE -> listOf("G major", "D major", "B minor")
            Theme.JOY -> listOf("C major", "F major", "G major")
            Theme.LIFE -> listOf("C minor", "F minor", "A minor")
        }
        val key = req.settings?.key?.takeIf { it.isNotBlank() && it != "auto" } ?: keys[rnd.nextInt(keys.size)]
        val intensity = when (theme) { Theme.SAD -> 40; Theme.LOVE -> 55; Theme.LIFE -> 70; Theme.JOY -> 85 }
        val emotion = when (theme) { Theme.SAD -> "heartfelt"; Theme.LOVE -> "tender"; Theme.LIFE -> "determined"; Theme.JOY -> "joyful" }
        val settings = SuggestedSettingsDto(
            styles = styles,
            instruments = (req.settings?.instruments.orEmpty() + instrumentsIn(text)).distinct().take(6),
            bpm = bpm,
            vocals = req.settings?.vocals ?: "male",
            vocalEmotion = emotion,
            key = key,
            mood = mood,
            musicIntensity = req.settings?.musicIntensity ?: intensity,
            vocalIntensity = req.settings?.vocalIntensity ?: intensity,
        )
        return SongIdea(theme, lang, bankLanguage(lang), explicit, settings)
    }

    fun defaultStyle(lang: String, theme: Theme, rap: Boolean): String {
        if (rap) return if (lang == "tn") "tunisian_rap" else "rap"
        val id = when (lang) {
            "tn" -> when (theme) { Theme.JOY -> "mezoued"; Theme.LIFE -> "tunisian_chaabi"; else -> "tunisian_pop" }
            "dz" -> when (theme) { Theme.SAD -> "rai_sentimental"; Theme.JOY -> "chaoui"; else -> "rai" }
            "ma" -> when (theme) { Theme.JOY -> "moroccan_chaabi"; Theme.LIFE -> "gnawa"; else -> "moroccan_pop" }
            "eg" -> "egyptian_pop"
            "lb" -> "lebanese_pop"
            "msa" -> when (theme) { Theme.JOY -> "khaliji"; Theme.LIFE -> "cinematic"; else -> "tarab" }
            else -> when (theme) { Theme.LOVE -> "rnb"; Theme.SAD -> "pop"; Theme.JOY -> "afrobeat"; Theme.LIFE -> "rock" }
        }
        return if (id in catalog.styleById) id else catalog.dto.styles.first().id
    }

    companion object {
        private val MARKS = Regex("\\p{Mn}+")
        /** Lowercase without accents or Arabic diacritics, so "Raï" matches "rai" and "مِزْود" matches "مزود". */
        fun fold(s: String): String = MARKS.replace(java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD), "")

        val ARABIC_REGIONS = setOf("tunisia", "algeria", "morocco", "arabic")
        private val TN_MARKERS = listOf("برشا", "توّا", "توا", "شنوّة", "شنوة", "باهي", "ياسر", "نحبّك", "نحبك", "كيفاش", "علاش", "ماهوش", "لميمة", "الحومة", "زوالي", "حرقة", "مزود")
        private val MSA_MARKERS = listOf("سوف", "لقد", "إنّ", "إن ", "الذي", "التي", "لماذا", "كيف", "هذا", "هذه")
        private val FR_WORDS = setOf("le", "la", "les", "une", "un", "je", "tu", "et", "de", "des", "pour", "chanson", "amour", "mon", "ma", "sur", "avec", "est", "qui", "d'", "l'")
        private val EN_WORDS = setOf("the", "a", "an", "i", "you", "and", "of", "for", "song", "love", "my", "about", "with", "is", "who", "to")
        val KEYWORDS: Map<Theme, List<String>> = mapOf(
            Theme.LOVE to listOf("حب", "نحب", "غرام", "عشق", "قلب", "حبيب", "غالية", "هوى", "amour", "aime", "cœur", "coeur", "chérie", "love", "heart", "darling", "romant", "baby"),
            Theme.SAD to listOf("حزن", "حزين", "فراق", "غربة", "دموع", "بكاء", "وحيد", "جرح", "حرقة", "موت", "ذكرى", "triste", "exil", "larme", "seul", "absence", "manque", "adieu", "sad", "miss", "tears", "lonely", "goodbye", "broken", "nostalg"),
            Theme.JOY to listOf("عرس", "فرح", "زواج", "مبروك", "عيد", "حفلة", "زغرود", "عروس", "ميلاد", "mariage", "fête", "fete", "joie", "anniversaire", "danse", "wedding", "party", "birthday", "happy", "celebrat", "dance"),
            Theme.LIFE to listOf("بلاد", "وطن", "شباب", "خدمة", "حياة", "زوالي", "حلم", "ثورة", "حرية", "حومة", "pays", "vie", "travail", "rêve", "liberté", "jeunes", "quartier", "life", "country", "work", "dream", "freedom", "street", "motivat", "hustle"),
        )
    }
}
