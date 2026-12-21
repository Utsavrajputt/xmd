package com.invictus.xmd.share

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.share.storage.FileStorageAdapter
import com.invictus.xmd.share.storage.Mount
import com.invictus.xmd.share.storage.MultiRootStorage
import java.io.File

/** A folder Transfer can share: one of XMD's built-ins or one the user added. */
data class SharedFolder(val id: String, val label: String, val dir: File, val builtIn: Boolean)

/**
 * Which folders Transfer shares. They all appear side by side under one parent root on the web
 * page (see [MultiRootStorage]). Everything is on by default; the user turns folders off or adds
 * their own in Transfer settings.
 */
object SharedFolders {
    const val XMD_ID = "xmd"
    private const val CUSTOM_PREFIX = "c:"

    /** Built-ins first (Xmd leads: it is where uploads land by default), then the user's own. */
    fun all(settings: ShareSettings): List<SharedFolder> = builtIns() + settings.customFolders.map(::custom)

    fun builtIns(): List<SharedFolder> = listOf(
        SharedFolder(XMD_ID, "Xmd", File(Settings.defaultSaveLocation()), true),
        SharedFolder("downloads", "Downloads", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), true),
        SharedFolder("movies", "Movies", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), true),
        SharedFolder("music", "Music", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), true),
    )

    fun custom(path: String): SharedFolder {
        val dir = File(path)
        return SharedFolder(CUSTOM_PREFIX + path, dir.name.ifEmpty { path }, dir, false)
    }

    fun isEnabled(settings: ShareSettings, folder: SharedFolder): Boolean = folder.id !in settings.disabledFolders

    /** Folders that are on and usable right now (exist or can be created, readable and writable). */
    fun enabled(settings: ShareSettings): List<SharedFolder> {
        val seen = HashSet<String>()
        return all(settings).filter { f ->
            if (!isEnabled(settings, f)) return@filter false
            val ok = (f.dir.isDirectory || f.dir.mkdirs()) && f.dir.canRead() && f.dir.canWrite()
            // The same directory added twice (e.g. a custom pick of Downloads) is shared once.
            ok && seen.add(runCatching { f.dir.canonicalPath }.getOrDefault(f.dir.path))
        }
    }

    /** Storage over the enabled folders, or null when none is usable (usually: no storage access yet). */
    fun openStorage(settings: ShareSettings): MultiRootStorage? {
        val mounts = mountNames(enabled(settings)).map { (name, f) -> Mount(name, f.dir, FileStorageAdapter(f.dir)) }
        return if (mounts.isEmpty()) null else MultiRootStorage(mounts)
    }

    /**
     * Name each folder appears under on the web page: its label made safe as a path segment and
     * unique ("Movies", "Movies (2)"). Pure, so it can be unit tested.
     */
    internal fun mountNames(folders: List<SharedFolder>): List<Pair<String, SharedFolder>> {
        val used = HashSet<String>()
        return folders.map { f ->
            val base = f.label.replace('/', '_').replace('\\', '_').trimStart('.', ' ').trim().ifEmpty { "Folder" }
            var name = base
            var n = 2
            while (!used.add(name.lowercase())) name = "$base (${n++})"
            name to f
        }
    }

    /** Folder picked with the system picker (a "tree" URI), as a real path; null when it is not on phone/SD storage. */
    fun fileForTree(uri: Uri): File? {
        if (uri.authority != "com.android.externalstorage.documents") return null
        val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
        return fileForDocId(docId, Environment.getExternalStorageDirectory())
    }

    /** "primary:Movies/Clips" -> <internal storage>/Movies/Clips; "1A2B-3C4D:Videos" -> /storage/1A2B-3C4D/Videos. */
    internal fun fileForDocId(docId: String, primaryRoot: File): File? {
        val volume = docId.substringBefore(':')
        val rel = docId.substringAfter(':', "")
        if (volume.isEmpty() || rel.split('/').any { it == ".." }) return null
        val base = if (volume.equals("primary", ignoreCase = true)) primaryRoot else File("/storage/$volume")
        return if (rel.isEmpty()) base else File(base, rel)
    }
}
