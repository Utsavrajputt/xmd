package com.invictus.xmd.share.storage

import java.io.File
import java.io.InputStream

/** One shared folder as the web page sees it: a top-level folder called [name]. */
class Mount(val name: String, val dir: File, val adapter: StorageAdapter)

/**
 * Presents several shared folders as one tree: the root lists each folder by name, and
 * "Movies/a/b.mp4" is "a/b.mp4" inside the folder called Movies. The folders themselves can't be
 * created, renamed, moved or deleted from here, and nothing moves between two folders.
 * Uploads that name no folder go to the first one ([primary]).
 */
class MultiRootStorage(mounts: List<Mount>) : StorageAdapter {
    private val byName = LinkedHashMap<String, Mount>().apply { mounts.forEach { put(it.name, it) } }

    init { require(byName.isNotEmpty()) { "no shared folders" } }

    /** Where uploads without a folder go, and where files added from the phone are saved. */
    val primary: String = byName.keys.first()

    private class Loc(val mount: Mount, val rest: String)

    /** Null for the root itself. Unknown top-level names are NOT_FOUND; bad paths INVALID. */
    private fun locate(path: String): Loc? {
        val norm = PathGuard.normalize(path) ?: throw StorageError(StorageError.Kind.INVALID)
        if (norm.isEmpty()) return null
        val mount = byName[norm.substringBefore('/')] ?: throw StorageError(StorageError.Kind.NOT_FOUND)
        return Loc(mount, norm.substringAfter('/', ""))
    }

    private fun join(mount: String, rel: String) = if (rel.isEmpty()) mount else "$mount/$rel"

    private fun wrap(mount: Mount, e: StorageEntry) =
        e.copy(path = join(mount.name, e.path), name = if (e.path.isEmpty()) mount.name else e.name)

    private fun rootEntry() = StorageEntry(name = "", path = "", isDir = true, size = 0L, modified = 0L)

    override fun stat(path: String): StorageEntry? {
        val loc = try { locate(path) } catch (e: StorageError) {
            if (e.kind == StorageError.Kind.NOT_FOUND) return null else throw e
        } ?: return rootEntry()
        return loc.mount.adapter.stat(loc.rest)?.let { wrap(loc.mount, it) }
    }

    override fun list(path: String): List<StorageEntry> {
        val loc = locate(path)
            ?: return byName.values.map { StorageEntry(it.name, it.name, true, 0L, it.dir.lastModified()) }
        return loc.mount.adapter.list(loc.rest).map { wrap(loc.mount, it) }
    }

    override fun walk(path: String): List<String> {
        val loc = locate(path)
            ?: return byName.values.flatMap { m -> m.adapter.walk("").map { join(m.name, it) } }
        return loc.mount.adapter.walk(loc.rest).map { join(loc.mount.name, it) }
    }

    override fun openRead(path: String, offset: Long): InputStream {
        val loc = locate(path) ?: throw StorageError(StorageError.Kind.NOT_FOUND)
        return loc.mount.adapter.openRead(loc.rest, offset)
    }

    override fun fileOf(path: String): File {
        val loc = locate(path) ?: throw StorageError(StorageError.Kind.INVALID)
        return loc.mount.adapter.fileOf(loc.rest)
    }

    override fun beginWrite(dirPath: String, rawName: String?, overwrite: Boolean): UploadTarget {
        val loc = locate(dirPath)
        val mount = loc?.mount ?: byName.getValue(primary)
        val inner = mount.adapter.beginWrite(loc?.rest ?: "", rawName, overwrite)
        return object : UploadTarget {
            override val output = inner.output
            override fun commit(): String = join(mount.name, inner.commit())
            override fun abort() = inner.abort()
        }
    }

    override fun partialFile(dirPath: String, partName: String): File {
        val loc = locate(dirPath)
        val mount = loc?.mount ?: byName.getValue(primary)
        return mount.adapter.partialFile(loc?.rest ?: "", partName)
    }

    override fun commitPartial(dirPath: String, partName: String, rawName: String?): String {
        val loc = locate(dirPath)
        val mount = loc?.mount ?: byName.getValue(primary)
        return join(mount.name, mount.adapter.commitPartial(loc?.rest ?: "", partName, rawName))
    }

    override fun mkdir(path: String) {
        val loc = locate(path)
        if (loc == null || loc.rest.isEmpty()) throw StorageError(StorageError.Kind.INVALID)
        loc.mount.adapter.mkdir(loc.rest)
    }

    override fun ensureDir(path: String) {
        val loc = locate(path) ?: return
        if (loc.rest.isEmpty()) return // the shared folder itself already exists
        loc.mount.adapter.ensureDir(loc.rest)
    }

    override fun rename(path: String, newName: String): String {
        val loc = locate(path)
        if (loc == null || loc.rest.isEmpty()) throw StorageError(StorageError.Kind.INVALID)
        return join(loc.mount.name, loc.mount.adapter.rename(loc.rest, newName))
    }

    override fun move(path: String, toDir: String): String {
        val src = locate(path)
        val dst = locate(toDir)
        if (src == null || src.rest.isEmpty() || dst == null || dst.mount !== src.mount) {
            throw StorageError(StorageError.Kind.INVALID)
        }
        return join(src.mount.name, src.mount.adapter.move(src.rest, dst.rest))
    }

    override fun delete(path: String) {
        val loc = locate(path)
        if (loc == null || loc.rest.isEmpty()) throw StorageError(StorageError.Kind.INVALID)
        loc.mount.adapter.delete(loc.rest)
    }
}
