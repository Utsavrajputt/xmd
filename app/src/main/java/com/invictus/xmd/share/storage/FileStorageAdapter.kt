package com.invictus.xmd.share.storage

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom

/** [StorageAdapter] over a plain directory. Every resolved path is checked to stay inside the root. */
class FileStorageAdapter(root: File) : StorageAdapter {

    private val rootFile: File = root.canonicalFile
    private val rootPath: String = rootFile.path

    private fun resolve(path: String): File {
        val norm = PathGuard.normalize(path) ?: throw StorageError(StorageError.Kind.INVALID)
        val f = if (norm.isEmpty()) rootFile else File(rootFile, norm)
        if (!isInside(f)) throw StorageError(StorageError.Kind.INVALID)
        return f
    }

    private fun isInside(f: File): Boolean {
        val canon = try { f.canonicalPath } catch (e: IOException) { return false }
        return canon == rootPath || canon.startsWith(rootPath + File.separator)
    }

    private fun relOf(f: File): String = f.path.removePrefix(rootPath).trimStart(File.separatorChar)

    private fun entryOf(f: File): StorageEntry = StorageEntry(
        name = f.name,
        path = relOf(f),
        isDir = f.isDirectory,
        size = if (f.isFile) f.length() else 0L,
        modified = f.lastModified(),
    )

    override fun stat(path: String): StorageEntry? {
        val f = resolve(path)
        return if (f.exists()) entryOf(f) else null
    }

    override fun list(path: String): List<StorageEntry> {
        val dir = resolve(path)
        if (!dir.isDirectory) throw StorageError(StorageError.Kind.NOT_FOUND)
        val children = dir.listFiles() ?: throw StorageError(StorageError.Kind.IO)
        return children
            .filter { !it.name.startsWith(".") && isInside(it) }
            .map(::entryOf)
            .sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }

    override fun walk(path: String): List<String> {
        val start = resolve(path)
        if (!start.exists()) throw StorageError(StorageError.Kind.NOT_FOUND)
        if (start.isFile) return listOf(relOf(start))
        val out = ArrayList<String>()
        fun rec(dir: File) {
            val kids = dir.listFiles()?.sortedBy { it.name } ?: return
            for (c in kids) {
                if (c.name.startsWith(".")) continue
                if (Files.isSymbolicLink(c.toPath()) || !isInside(c)) continue
                if (c.isDirectory) rec(c) else if (c.isFile) out.add(relOf(c))
                if (out.size > MAX_WALK) throw StorageError(StorageError.Kind.INVALID)
            }
        }
        rec(start)
        return out
    }

    override fun fileOf(path: String): File = resolve(path)

    override fun openRead(path: String, offset: Long): InputStream {
        val f = resolve(path)
        if (!f.isFile) throw StorageError(StorageError.Kind.NOT_FOUND)
        return try {
            FileInputStream(f).also { if (offset > 0) it.channel.position(offset) }
        } catch (e: IOException) {
            throw StorageError(StorageError.Kind.IO)
        }
    }

    override fun beginWrite(dirPath: String, rawName: String?, overwrite: Boolean): UploadTarget {
        val dir = resolve(dirPath)
        if (!dir.isDirectory) throw StorageError(StorageError.Kind.NOT_FOUND)
        val name = sanitizeName(rawName)
        val tmp = File(dir, ".part-" + randomHex() + ".tmp")
        val out: OutputStream = try {
            BufferedOutputStream(FileOutputStream(tmp), 256 * 1024)
        } catch (e: IOException) {
            throw StorageError(StorageError.Kind.IO)
        }
        return object : UploadTarget {
            override val output: OutputStream = out

            override fun commit(): String {
                try {
                    out.close()
                    val target: File
                    if (overwrite) {
                        target = File(dir, name)
                        if (target.isDirectory) throw StorageError(StorageError.Kind.CONFLICT)
                        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    } else {
                        target = moveToUnique(tmp, dir, name)
                    }
                    return relOf(target)
                } catch (e: StorageError) {
                    tmp.delete(); throw e
                } catch (e: IOException) {
                    tmp.delete(); throw StorageError(StorageError.Kind.IO)
                }
            }

            override fun abort() {
                runCatching { out.close() }
                tmp.delete()
            }
        }
    }

    override fun partialFile(dirPath: String, partName: String): File {
        if (!partName.startsWith(".") || '/' in partName) throw StorageError(StorageError.Kind.INVALID)
        return File(resolve(dirPath), partName)
    }

    override fun commitPartial(dirPath: String, partName: String, rawName: String?): String {
        val part = partialFile(dirPath, partName)
        if (!part.isFile) throw StorageError(StorageError.Kind.NOT_FOUND)
        return try {
            relOf(moveToUnique(part, resolve(dirPath), sanitizeName(rawName)))
        } catch (e: IOException) {
            throw StorageError(StorageError.Kind.IO)
        }
    }

    private fun moveToUnique(tmp: File, dir: File, name: String): File {
        val dot = name.lastIndexOf('.')
        val hasExt = dot > 0 && name.length - dot <= 16
        val base = if (hasExt) name.substring(0, dot) else name
        val ext = if (hasExt) name.substring(dot) else ""
        for (n in 0..9999) {
            val candidate = File(dir, if (n == 0) name else "$base ($n)$ext")
            if (candidate.exists()) continue
            try {
                Files.move(tmp.toPath(), candidate.toPath())
                return candidate
            } catch (e: FileAlreadyExistsException) {
                continue
            }
        }
        throw StorageError(StorageError.Kind.CONFLICT)
    }

    override fun mkdir(path: String) {
        val norm = PathGuard.normalize(path)
        if (norm.isNullOrEmpty()) throw StorageError(StorageError.Kind.INVALID)
        val f = resolve(norm)
        if (f.exists()) throw StorageError(StorageError.Kind.CONFLICT)
        val parent = f.parentFile
        if (parent == null || !parent.isDirectory) throw StorageError(StorageError.Kind.NOT_FOUND)
        if (!f.mkdir()) throw StorageError(StorageError.Kind.IO)
    }

    override fun ensureDir(path: String) {
        val f = resolve(path)
        if (f.isDirectory) return
        if (f.exists()) throw StorageError(StorageError.Kind.CONFLICT) // a file is in the way
        if (!f.mkdirs() && !f.isDirectory) throw StorageError(StorageError.Kind.IO)
    }

    override fun rename(path: String, newName: String): String {
        val src = resolveNotRoot(path)
        if (!src.exists()) throw StorageError(StorageError.Kind.NOT_FOUND)
        val dst = File(src.parentFile, sanitizeName(newName))
        if (dst.exists()) throw StorageError(StorageError.Kind.CONFLICT)
        if (!src.renameTo(dst)) throw StorageError(StorageError.Kind.IO)
        return relOf(dst)
    }

    override fun move(path: String, toDir: String): String {
        val src = resolveNotRoot(path)
        if (!src.exists()) throw StorageError(StorageError.Kind.NOT_FOUND)
        val dir = resolve(toDir)
        if (!dir.isDirectory) throw StorageError(StorageError.Kind.NOT_FOUND)
        if (src.isDirectory) {
            val s = src.canonicalPath
            val d = dir.canonicalPath
            if (d == s || d.startsWith(s + File.separator)) throw StorageError(StorageError.Kind.INVALID)
        }
        val dst = File(dir, src.name)
        if (dst.exists()) throw StorageError(StorageError.Kind.CONFLICT)
        if (!src.renameTo(dst)) throw StorageError(StorageError.Kind.IO)
        return relOf(dst)
    }

    override fun delete(path: String) {
        val f = resolveNotRoot(path)
        if (!f.exists() && !Files.isSymbolicLink(f.toPath())) throw StorageError(StorageError.Kind.NOT_FOUND)
        val ok = if (Files.isSymbolicLink(f.toPath())) f.delete() else f.deleteRecursively()
        if (!ok) throw StorageError(StorageError.Kind.IO)
    }

    private fun resolveNotRoot(path: String): File {
        val norm = PathGuard.normalize(path)
        if (norm.isNullOrEmpty()) throw StorageError(StorageError.Kind.INVALID)
        return resolve(norm)
    }

    companion object {
        private const val MAX_WALK = 20_000
        private const val MAX_NAME_BYTES = 240
        private val rng = SecureRandom()

        private fun randomHex(): String {
            val b = ByteArray(6); rng.nextBytes(b)
            return b.joinToString("") { "%02x".format(it) }
        }

        /**
         * Makes an uploaded/renamed name safe: drops any directory part, control characters,
         * leading dots/spaces and trailing dots/spaces; replaces characters that some filesystems
         * reject; keeps it under the filename byte limit. Never returns an empty name.
         */
        fun sanitizeName(raw: String?): String {
            var s = (raw ?: "").substringAfterLast('/').substringAfterLast('\\')
            s = s.filter { it.code >= 0x20 && it.code != 0x7f }
            s = s.map { if (it in ":*?\"<>|") '_' else it }.joinToString("")
            s = s.trimStart('.', ' ').trimEnd('.', ' ')
            if (s.isEmpty()) return "file"
            return limitBytes(s)
        }

        private fun limitBytes(name: String): String {
            if (name.toByteArray().size <= MAX_NAME_BYTES) return name
            val dot = name.lastIndexOf('.')
            val ext = if (dot > 0 && name.length - dot <= 16) name.substring(dot) else ""
            var base = name.removeSuffix(ext)
            while (base.isNotEmpty() && (base + ext).toByteArray().size > MAX_NAME_BYTES) {
                base = base.substring(0, base.offsetByCodePoints(base.length, -1))
            }
            return base.ifEmpty { "file" } + ext
        }
    }
}
