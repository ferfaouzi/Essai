package com.aimusicmaster.app.ui.library

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration

/** Texts of the Library screens in French, English and Arabic. */
object LibraryText {
    private val T: Map<String, Triple<String, String, String>> = mapOf(
        "all" to Triple("Tout", "All", "الكل"),
        "favorites" to Triple("Favoris", "Favourites", "المفضلة"),
        "src_studio" to Triple("Studio", "Studio", "الاستوديو"),
        "src_singer" to Triple("Chant IA", "AI Singer", "الغناء بالذكاء"),
        "src_remix" to Triple("Remix", "Remix", "ريمكس"),
        "src_rhythm" to Triple("Rythmes", "Rhythms", "الإيقاعات"),
        "src_restored" to Triple("Restaurées", "Restored", "مسترجعة"),
        "sort" to Triple("Trier", "Sort", "ترتيب"),
        "sort_NEWEST" to Triple("Plus récentes", "Newest", "الأحدث"),
        "sort_OLDEST" to Triple("Plus anciennes", "Oldest", "الأقدم"),
        "sort_TITLE" to Triple("Titre A → Z", "Title A → Z", "العنوان أ ← ي"),
        "sort_LONGEST" to Triple("Plus longues", "Longest", "الأطول"),
        "sort_SHORTEST" to Triple("Plus courtes", "Shortest", "الأقصر"),
        "count" to Triple("%1\$d chansons · %2\$s", "%1\$d songs · %2\$s", "%1\$d أغنية · %2\$s"),
        "empty" to Triple("Aucune chanson pour l'instant. Chaque chanson créée dans Studio, Rythmes, Chant IA ou Remix est enregistrée ici automatiquement.",
            "No songs yet. Every song made in Studio, Rhythms, AI Singer or Remix is saved here automatically.",
            "لا توجد أغانٍ بعد. كل أغنية تُصنع في الاستوديو أو الإيقاعات أو الغناء بالذكاء أو الريمكس تُحفظ هنا تلقائياً."),
        "empty_filter" to Triple("Aucune chanson ne correspond à ce filtre.", "No song matches this filter.", "لا توجد أغنية تطابق هذا الاختيار."),
        "restore" to Triple("Restaurer mes chansons", "Restore my songs", "استرجاع أغانيّ"),
        "restore_help" to Triple("Chaque chanson a aussi une copie de sécurité dans Documents › AI Music Master › Bibliothèque, qui reste sur le téléphone même si l'application est désinstallée. Après une réinstallation, touchez « Restaurer mes chansons » puis choisissez ce dossier et touchez « Utiliser ce dossier ».",
            "Every song also has a safety copy in Documents › AI Music Master › Bibliothèque, which stays on the phone even if the app is uninstalled. After reinstalling, tap \"Restore my songs\", pick that folder and tap \"Use this folder\".",
            "لكل أغنية نسخة احتياطية في Documents › AI Music Master › Bibliothèque تبقى على الهاتف حتى بعد إزالة التطبيق. بعد إعادة التثبيت اضغط «استرجاع أغانيّ» واختر هذا المجلد."),
        "restoring" to Triple("Restauration… %1\$d / %2\$d", "Restoring… %1\$d / %2\$d", "جارٍ الاسترجاع… %1\$d / %2\$d"),
        "restored" to Triple("%1\$d chanson(s) restaurée(s), %2\$d déjà présente(s), %3\$d illisible(s).",
            "%1\$d song(s) restored, %2\$d already there, %3\$d unreadable.", "تم استرجاع %1\$d، موجودة مسبقاً %2\$d، غير مقروءة %3\$d."),
        "restore_failed" to Triple("Impossible de lire ce dossier.", "Could not read this folder.", "تعذّرت قراءة هذا المجلد."),
        "duplicate" to Triple("Dupliquer", "Duplicate", "نسخ"),
        "copy_suffix" to Triple("(copie)", "(copy)", "(نسخة)"),
        "duplicated" to Triple("Copie créée dans la Bibliothèque.", "Copy added to the Library.", "أُضيفت نسخة إلى المكتبة."),
        "export_mp3" to Triple("Exporter MP3", "Export MP3", "تصدير MP3"),
        "export_wav" to Triple("Exporter WAV", "Export WAV", "تصدير WAV"),
        "export_txt" to Triple("Paroles TXT", "Lyrics TXT", "الكلمات TXT"),
        "export_quality" to Triple("Qualité MP3", "MP3 quality", "جودة MP3"),
        "exporting" to Triple("Exportation en cours…", "Exporting…", "جارٍ التصدير…"),
        "exported_audio" to Triple("Enregistré dans Musique › AI Music Master : %1\$s", "Saved in Music › AI Music Master: %1\$s", "حُفظ في Music › AI Music Master: %1\$s"),
        "exported_txt" to Triple("Enregistré dans Documents › AI Music Master : %1\$s", "Saved in Documents › AI Music Master: %1\$s", "حُفظ في Documents › AI Music Master: %1\$s"),
        "export_failed" to Triple("L'exportation a échoué : %1\$s", "Export failed: %1\$s", "فشل التصدير: %1\$s"),
        "delete_help" to Triple("La chanson et sa copie de sécurité seront supprimées définitivement.",
            "The song and its safety copy will be deleted for good.", "ستُحذف الأغنية ونسختها الاحتياطية نهائياً."),
        "no_lyrics" to Triple("Cette chanson n'a pas de paroles.", "This song has no lyrics.", "هذه الأغنية بلا كلمات."),
        "details" to Triple("%1\$s · %2\$s · %3\$s", "%1\$s · %2\$s · %3\$s", "%1\$s · %2\$s · %3\$s"),
    )

    fun get(lang: String, key: String, vararg args: Any): String {
        val t = T[key] ?: return key
        val s = when (lang) { "fr" -> t.first; "ar" -> t.third; else -> t.second }
        return if (args.isEmpty()) s else String.format(s, *args)
    }
}

@Composable
fun ltr(key: String, vararg args: Any): String = LibraryText.get(LocalConfiguration.current.locales[0].language, key, *args)

/** "2026-12-11T10:00:00Z" -> "11 déc. 2026" in the phone's language. */
fun shortDate(iso: String): String = try {
    val d = java.time.Instant.parse(iso).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    d.format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM))
} catch (e: Exception) { "" }

fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> String.format("%.1f Go", b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> String.format("%.0f Mo", b / (1L shl 20).toDouble())
    else -> String.format("%.0f Ko", b / 1024.0)
}
