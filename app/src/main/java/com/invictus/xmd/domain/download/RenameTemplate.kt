package com.invictus.xmd.domain.download

import com.invictus.xmd.preferences.Settings
import java.util.Locale

/**
 * Final-name rules applied when a download finishes: an optional per-category template
 * ({name} {show} {season} {episode} {year} {ext}) and a global "clean name" pass
 * (dots/underscores -> spaces, release tags stripped).
 */
object RenameTemplate {

    val TOKENS = listOf("{name}", "{show}", "{season}", "{episode}", "{year}", "{ext}")

    private val YEAR = Regex("""(?<![0-9])((?:19|20)\d{2})(?![0-9])""")
    private val TAGS = Regex(
        """(?i)(?<![a-z0-9])(?:2160p|1080p|720p|576p|480p|4k|uhd|web[ ._-]?dl|webrip|bluray|blu[ ._-]ray|brrip|bdrip|hdrip|hdtv|dvdrip|x264|x265|h[ ._]?264|h[ ._]?265|hevc|10bit|aac\d?(?:[ .]\d)?|ddp?\d(?:[ .]\d)?|atmos|amzn|nf|dsnp|hmax|proper|repack|extended)(?![a-z0-9])""",
    )

    /** Splits "Name.ext" into base + ext, treating only short alphanumeric suffixes as an extension. */
    private fun split(file: String): Pair<String, String> {
        val dot = file.lastIndexOf('.')
        if (dot <= 0) return file to ""
        val ext = file.substring(dot + 1)
        return if (ext.length in 1..5 && ext.all { it.isLetterOrDigit() }) file.substring(0, dot) to ext else file to ""
    }

    fun clean(base: String): String {
        val hadTags = TAGS.containsMatchIn(base.replace('.', ' ').replace('_', ' '))
        var s = base.replace('.', ' ').replace('_', ' ')
        s = s.replace(Regex("""\[[^\]]*]"""), " ")
        s = TAGS.replace(s, " ")
        // a trailing "-GROUP" is only a release group when tags were present
        if (hadTags) s = s.replace(Regex("""\s*-\s*[A-Za-z0-9]+\s*$"""), "")
        return s.replace(Regex("""\s+"""), " ").trim(' ', '-', '.')
    }

    /** Renders [template] for [fileName]; blank tokens collapse their separators. Never returns an empty/illegal name. */
    fun render(template: String, fileName: String, cleanName: Boolean = false): String {
        val (base, ext) = split(fileName)
        val info = ShowDetector.parseEpisode(base)
        var name = if (cleanName) clean(base) else base
        val yearText = YEAR.find(base)?.groupValues?.get(1).orEmpty()
        // {name} and {year} together would repeat the year, so drop it from the name.
        if (template.contains("{year}") && yearText.isNotEmpty()) {
            name = name.replace(Regex("""[\s.(\[-]*$yearText[)\]]?"""), " ").replace(Regex("""\s+"""), " ").trim(' ', '-', '.')
        }
        val show = info?.show.orEmpty()
        val season = info?.season?.let { "%02d".format(Locale.ROOT, it) }.orEmpty()
        val episode = info?.episode?.let { "%02d".format(Locale.ROOT, it) }.orEmpty()
        val year = YEAR.find(base)?.groupValues?.get(1).orEmpty()
        var out = template
            .replace("{name}", name)
            .replace("{show}", show)
            .replace("{season}", season)
            .replace("{episode}", episode)
            .replace("{year}", year)
        val extToken = template.contains("{ext}")
        out = out.replace("{ext}", ext)
        out = out.replace(Regex("""\(\s*\)|\[\s*]"""), "")
            .replace(Regex("""\s+"""), " ")
            .replace(Regex("""[\\/:*?"<>|]"""), " ")
            .trim(' ', '-', '.')
        if (out.isBlank()) return fileName
        return if (extToken || ext.isEmpty()) out else "$out.$ext"
    }

    /** The name a finished download should get in [category]; unchanged when nothing applies. */
    fun apply(category: DownloadCategory, fileName: String): String {
        val cleanOn = Settings.cleanFileNames()
        val template = CategoryStore.get(category.name)?.renameTemplate.orEmpty().trim()
        return when {
            template.isNotEmpty() -> render(template, fileName, cleanOn)
            cleanOn -> {
                val (base, ext) = split(fileName)
                val c = clean(base)
                if (c.isBlank()) fileName else if (ext.isEmpty()) c else "$c.$ext"
            }
            else -> fileName
        }
    }
}
