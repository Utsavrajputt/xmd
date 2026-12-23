package com.invictus.xmd.share.storage

import java.io.InputStream
import java.io.OutputStream

data class StorageEntry(
    val name: String,
    /** Path relative to the shared root. */
    val path: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Long,
)

/** Thrown by storage; carries only a kind (never a path) so nothing internal leaks into responses. */
class StorageError(val kind: Kind) : Exception(kind.name) {
    enum class Kind { NOT_FOUND, INVALID, CONFLICT, IO }
}

/** A file being written. Data goes to a hidden temp file; [commit] moves it into place. */
interface UploadTarget {
    val output: OutputStream
    /** Closes the stream and moves the temp file to its final name. Returns the final relative path. */
    fun commit(): String
    /** Closes the stream and deletes the partial file. Safe to call more than once. */
    fun abort()
}

interface StorageAdapter {
    fun stat(path: String): StorageEntry?
    fun list(path: String): List<StorageEntry>
    /** Relative paths of every visible file under [path] (or [path] itself when it is a file). */
    fun walk(path: String): List<String>
    fun openRead(path: String, offset: Long): InputStream
    /** The real file behind [path] (already checked to be inside the shared folder). */
    fun fileOf(path: String): java.io.File
    fun beginWrite(dirPath: String, rawName: String?, overwrite: Boolean): UploadTarget
    /** The hidden partial file [partName] of a resumable upload inside [dirPath] (may not exist yet). */
    fun partialFile(dirPath: String, partName: String): java.io.File
    /** Moves a finished partial file to a free name based on [rawName]. Returns the final relative path. */
    fun commitPartial(dirPath: String, partName: String, rawName: String?): String
    fun mkdir(path: String)
    /** Creates [path] and any missing parents; succeeds when it already exists as a folder. */
    fun ensureDir(path: String)
    fun rename(path: String, newName: String): String
    fun move(path: String, toDir: String): String
    fun delete(path: String)
}
