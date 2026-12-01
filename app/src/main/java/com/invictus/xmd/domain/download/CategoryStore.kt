package com.invictus.xmd.domain.download

import com.invictus.xmd.preferences.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/** One download category: what it is called, where it saves and which extensions it catches. */
data class CategoryDef(
    val id: String,
    val label: String,
    val folder: String,
    val extensions: List<String>,
    val builtin: Boolean,
    /** Absolute folder this category saves into directly; blank = <default location>/<folder>. */
    val path: String = "",
    /** Optional final-name template, e.g. "{show} - S{season}E{episode}.{ext}"; blank = keep the name. */
    val renameTemplate: String = "",
) {
    /** Built-ins other than these three are fully extension based. */
    val rulesBased: Boolean get() = builtin && id in RULE_BASED_IDS

    companion object {
        /** Shows = episode pattern, Movies = long duration, Others = catch-all. */
        val RULE_BASED_IDS = setOf("SHOWS", "MOVIES", "OTHERS")
    }
}

/** Why a category edit was refused. */
enum class CategoryError { BLANK_NAME, BAD_FOLDER, FOLDER_IN_USE }

/**
 * User-editable download categories (name, folder, extensions, plus custom ones),
 * persisted as simple tab-separated lines in [Settings]. Built-ins always exist and
 * fall back to their defaults, so an uninitialised or corrupt store never breaks downloads.
 * Existing queue rows store only the category id, so renaming a folder affects new downloads only.
 */
object CategoryStore {

    private const val CUSTOM_PREFIX = "CUSTOM_"

    private val DEFAULTS: List<CategoryDef> = listOf(
        CategoryDef(
            "VIDEOS", "Videos", "Videos",
            listOf("mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "m4v", "mpg", "mpeg", "3gp", "ts"), true,
        ),
        CategoryDef("MOVIES", "Movies", "Movies", emptyList(), true),
        CategoryDef("SHOWS", "Shows", "Shows", emptyList(), true),
        CategoryDef(
            "MUSIC", "Music", "Music",
            listOf("mp3", "wav", "flac", "aac", "ogg", "m4a", "wma", "opus", "aiff"), true,
        ),
        CategoryDef(
            "DOCUMENTS", "Documents", "Documents",
            listOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "epub", "csv", "rtf", "odt"), true,
        ),
        CategoryDef("APPS", "Apps", "Apps", listOf("apk", "exe", "msi", "dmg", "deb", "rpm", "appimage"), true),
        CategoryDef("OTHERS", "Others", "Others", emptyList(), true),
    )

    private val _state = MutableStateFlow(DEFAULTS)

    /** Live list for the settings UI. */
    val flow: StateFlow<List<CategoryDef>>
        get() {
            all() // make sure the saved edits are loaded into the flow
            return _state.asStateFlow()
        }

    @Volatile private var cache: List<CategoryDef>? = null

    fun defaults(): List<CategoryDef> = DEFAULTS
    fun defaultOf(id: String): CategoryDef? = DEFAULTS.firstOrNull { it.id == id }

    fun all(): List<CategoryDef> = cache ?: load().also { cache = it; _state.value = it }

    fun get(id: String): CategoryDef? = all().firstOrNull { it.id == id }

    fun folderOf(id: String): String = (get(id) ?: defaultOf(id))?.folder ?: id
    fun labelOf(id: String): String = (get(id) ?: defaultOf(id))?.label ?: id

    /** The category's own save folder, or null when it uses the default location. */
    fun pathOf(id: String): String? = get(id)?.path?.takeIf { it.isNotBlank() }

    /** Category whose extension list contains [ext] (custom ones win over built-ins), or null. */
    fun categoryIdForExtension(ext: String): String? {
        val e = ext.lowercase(Locale.ROOT)
        val list = all()
        return (list.filter { !it.builtin } + list.filter { it.builtin }).firstOrNull { e in it.extensions }?.id
    }

    /** extension -> label of the category that already owns it (other than [exceptId]). */
    fun conflicts(extensions: List<String>, exceptId: String?): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        extensions.forEach { e ->
            all().firstOrNull { it.id != exceptId && e in it.extensions }?.let { out[e] = it.label }
        }
        return out
    }

    // ---- editing -------------------------------------------------------

    /** Saves an edit of [def]; extensions claimed here are removed from other categories. */
    fun update(def: CategoryDef): CategoryError? {
        val label = def.label.trim()
        if (label.isEmpty()) return CategoryError.BLANK_NAME
        val folder = sanitizeFolder(def.folder) ?: return CategoryError.BAD_FOLDER
        if (all().any { it.id != def.id && it.folder.equals(folder, ignoreCase = true) }) return CategoryError.FOLDER_IN_USE
        val exts = if (def.rulesBased) emptyList() else normalizeExtensions(def.extensions)
        val path = def.path.trim().takeIf { it.startsWith("/") }?.trimEnd('/').orEmpty()
        val updated = def.copy(label = label, folder = folder, extensions = exts, path = path, renameTemplate = def.renameTemplate.trim().take(120))
        val next = all().map { c ->
            when {
                c.id == def.id -> updated
                exts.isNotEmpty() -> c.copy(extensions = c.extensions.filterNot { it in exts })
                else -> c
            }
        }
        persist(if (next.any { it.id == def.id }) next else next + updated)
        return null
    }

    fun addCustom(label: String, folder: String, extensions: List<String>, path: String = ""): CategoryError? {
        val id = CUSTOM_PREFIX + java.lang.Long.toString(System.currentTimeMillis(), 36).uppercase(Locale.ROOT)
        return update(CategoryDef(id, label, folder, extensions, builtin = false, path = path))
    }

    fun deleteCustom(id: String) {
        if (get(id)?.builtin != false) return
        persist(all().filterNot { it.id == id })
    }

    fun resetBuiltin(id: String) {
        val d = defaultOf(id) ?: return
        // Give back extensions a custom category may have taken, so the default really is the default.
        val next = all().map { c ->
            when {
                c.id == id -> d
                d.extensions.isNotEmpty() -> c.copy(extensions = c.extensions.filterNot { it in d.extensions })
                else -> c
            }
        }
        persist(next)
    }

    fun resetAll() = persist(DEFAULTS)

    // ---- helpers -------------------------------------------------------

    fun sanitizeFolder(raw: String): String? {
        val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|\\t\\r\\n]"), " ").trim().trim('.').replace(Regex("\\s+"), " ")
        return cleaned.takeIf { it.isNotEmpty() && it.length <= 60 }
    }

    /** Lowercase, no dot, letters/digits only, 1..10 chars, no duplicates. */
    fun normalizeExtensions(raw: List<String>): List<String> =
        raw.flatMap { it.split(',', ' ', ';', '\n') }
            .map { it.trim().trimStart('.').lowercase(Locale.ROOT) }
            .filter { it.length in 1..10 && it.all { ch -> ch.isLetterOrDigit() } }
            .distinct()

    private fun clean(text: String) = text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()

    private fun persist(list: List<CategoryDef>) {
        val raw = list.joinToString("\n") { c ->
            listOf(c.id, clean(c.label), clean(c.folder), c.extensions.joinToString(","), if (c.builtin) "1" else "0", clean(c.path), clean(c.renameTemplate))
                .joinToString("\t")
        }
        cache = merge(list).also { _state.value = it }
        runCatching { Settings.setDownloadCategoriesRaw(raw) }
    }

    private fun load(): List<CategoryDef> {
        val raw = runCatching { Settings.downloadCategoriesRaw() }.getOrDefault("")
        if (raw.isBlank()) return DEFAULTS
        val saved = raw.lines().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size < 5 || p[0].isBlank()) return@mapNotNull null
            CategoryDef(p[0], p[1], p[2], p[3].split(',').filter { it.isNotBlank() }, p[4] == "1", p.getOrElse(5) { "" }, p.getOrElse(6) { "" })
        }
        return merge(saved)
    }

    /** Built-ins first (defaults fill anything missing), then custom ones in saved order. */
    private fun merge(saved: List<CategoryDef>): List<CategoryDef> {
        val byId = saved.associateBy { it.id }
        val builtins = DEFAULTS.map { d ->
            val s = byId[d.id]
            if (s == null) d else s.copy(
                builtin = true,
                label = s.label.ifBlank { d.label },
                folder = s.folder.ifBlank { d.folder },
                extensions = if (d.id in CategoryDef.RULE_BASED_IDS) emptyList() else s.extensions,
                path = s.path,
                renameTemplate = s.renameTemplate,
            )
        }
        return builtins + saved.filter { !it.builtin && DEFAULTS.none { d -> d.id == it.id } }
    }
}
