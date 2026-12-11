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
        "storage" to Triple("Stockage et données", "Storage and data", "التخزين والبيانات"),
        "st_songs" to Triple("Chansons de la Bibliothèque", "Library songs", "أغاني المكتبة"),
        "st_engine" to Triple("Moteur de chant IA", "AI singing engine", "محرك الغناء"),
        "st_singer" to Triple("Projet Chant IA en cours", "Current AI Singer project", "مشروع الغناء الحالي"),
        "st_remix" to Triple("Projet Remix en cours", "Current Remix project", "مشروع الريمكس الحالي"),
        "st_voices" to Triple("Mes voix", "My voices", "أصواتي"),
        "st_cache" to Triple("Cache et fichiers temporaires", "Cache and temporary files", "الذاكرة المؤقتة والملفات المؤقتة"),
        "st_total" to Triple("Total utilisé par l'application : %1\$s · libre sur le téléphone : %2\$s", "Used by the app: %1\$s · free on the phone: %2\$s", "مستعمل من التطبيق: %1\$s · متاح في الهاتف: %2\$s"),
        "clear_cache" to Triple("Vider le cache", "Clear the cache", "مسح الذاكرة المؤقتة"),
        "clear_cache_q" to Triple("Vider le cache ?", "Clear the cache?", "مسح الذاكرة المؤقتة؟"),
        "clear_cache_text" to Triple("Les aperçus et fichiers de travail seront supprimés. Vos chansons, projets, voix et le moteur de chant ne sont pas touchés.",
            "Previews and work files will be deleted. Your songs, projects, voices and the singing engine are not touched.",
            "ستُحذف المعاينات وملفات العمل. أغانيك ومشاريعك وأصواتك ومحرك الغناء لا تُمس."),
        "cache_cleared" to Triple("%1\$s libérés.", "%1\$s freed.", "تم تحرير %1\$s."),
        "cache_busy" to Triple("Une création est en cours : attendez la fin avant de vider le cache.", "Something is being made: wait for it to finish before clearing the cache.", "هناك عمل جارٍ: انتظر انتهاءه قبل مسح الذاكرة المؤقتة."),
        "backup_title" to Triple("Sauvegarde complète", "Full backup", "نسخة احتياطية كاملة"),
        "backup_help" to Triple("Un seul fichier .zip avec toutes vos chansons (audio, pochettes, paroles, détails) et vos voix enregistrées. Gardez-le sur le téléphone, une carte SD ou envoyez-le-vous.",
            "One .zip file with all your songs (audio, covers, lyrics, details) and your recorded voices. Keep it on the phone, an SD card or send it to yourself.",
            "ملف .zip واحد فيه كل أغانيك (الصوت والصور والكلمات والتفاصيل) وأصواتك المسجلة."),
        "backup_make" to Triple("Créer une sauvegarde", "Make a backup", "إنشاء نسخة احتياطية"),
        "backup_restore" to Triple("Restaurer une sauvegarde", "Restore a backup", "استرجاع نسخة احتياطية"),
        "backup_running" to Triple("Sauvegarde en cours… %1\$d %%", "Backing up… %1\$d %%", "جارٍ الحفظ… %1\$d %%"),
        "backup_done" to Triple("Sauvegarde terminée : %1\$d chanson(s).", "Backup done: %1\$d song(s).", "تم الحفظ: %1\$d أغنية."),
        "restore_done" to Triple("%1\$d chanson(s) ajoutée(s), %2\$d déjà présente(s), %3\$d voix.", "%1\$d song(s) added, %2\$d already there, %3\$d voice file(s).", "أُضيفت %1\$d، موجودة مسبقاً %2\$d، أصوات %3\$d."),
        "backup_failed" to Triple("Échec : %1\$s", "Failed: %1\$s", "فشل: %1\$s"),
        "exports_where" to Triple("Les exports audio vont dans Musique › AI Music Master, les paroles dans Documents › AI Music Master, et la copie de sécurité de chaque chanson dans Documents › AI Music Master › Bibliothèque.",
            "Audio exports go to Music › AI Music Master, lyrics to Documents › AI Music Master, and each song's safety copy to Documents › AI Music Master › Bibliothèque.",
            "الصوت يُصدَّر إلى Music › AI Music Master، والكلمات إلى Documents › AI Music Master، والنسخة الاحتياطية لكل أغنية إلى Documents › AI Music Master › Bibliothèque."),
        "ace_delete_q" to Triple("Supprimer le moteur de chant ?", "Delete the singing engine?", "حذف محرك الغناء؟"),
        "ace_delete_text" to Triple("Cela libère %1\$s. Pour chanter à nouveau, il faudra retélécharger le moteur (3,3 Go, Wi-Fi conseillé). Vos chansons restent.",
            "This frees %1\$s. To sing again you will need to download the engine again (3.3 GB, Wi-Fi advised). Your songs stay.",
            "هذا يحرر %1\$s. للغناء من جديد يجب إعادة تنزيل المحرك (3.3 جيجا). أغانيك تبقى."),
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
