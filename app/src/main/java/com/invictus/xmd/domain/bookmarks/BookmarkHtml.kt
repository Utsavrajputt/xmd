package com.invictus.xmd.domain.bookmarks

import com.invictus.xmd.database.entities.Bookmark
import com.invictus.xmd.database.entities.BookmarkFolder
import com.invictus.xmd.database.entities.BookmarkFolder.Companion.MOBILE
import com.invictus.xmd.database.entities.BookmarkFolder.Companion.ROOT

/** The "Netscape bookmark file" HTML that Chrome, Firefox and Edge export and import. */
object BookmarkHtml {

    data class Imported(val folders: List<BookmarkFolder>, val bookmarks: List<Bookmark>)

    fun export(folders: List<BookmarkFolder>, bookmarks: List<Bookmark>, mobileName: String): String {
        val childFolders = folders.groupBy { it.parentId }
        val links = bookmarks.groupBy { it.folderId }
        val seen = HashSet<String>()
        val out = StringBuilder(
            "<!DOCTYPE NETSCAPE-Bookmark-file-1>\n" +
                "<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n" +
                "<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n",
        )
        fun folder(id: String, name: String, createdAtMs: Long, indent: String) {
            if (!seen.add(id)) return
            out.append("$indent<DT><H3 ADD_DATE=\"${createdAtMs / 1000}\">${escape(name)}</H3>\n")
            out.append("$indent<DL><p>\n")
            childFolders[id].orEmpty().forEach { folder(it.id, it.name, it.createdAtMs, "$indent    ") }
            links[id].orEmpty().forEach {
                out.append("$indent    <DT><A HREF=\"${escape(it.url)}\" ADD_DATE=\"${it.createdAtMs / 1000}\">")
                out.append("${escape(it.title)}</A>\n")
            }
            out.append("$indent</DL><p>\n")
        }
        folder(MOBILE, mobileName, 0L, "    ")
        childFolders[ROOT].orEmpty().forEach { folder(it.id, it.name, it.createdAtMs, "    ") }
        return out.append("</DL><p>\n").toString()
    }

    private val token = Regex(
        "<h3([^>]*)>(.*?)</h3>|<a\\s([^>]*)>(.*?)</a>|<dl[^>]*>|</dl>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    /**
     * Reads [html] into a single new top-level folder called [rootName]. Only web links are kept.
     * [newId] must return a fresh id on every call.
     */
    fun parse(html: String, rootName: String, now: Long, newId: () -> String): Imported {
        val root = BookmarkFolder(newId(), rootName, ROOT, now)
        val folders = arrayListOf(root)
        val bookmarks = ArrayList<Bookmark>()
        val open = ArrayList<String>() // one entry per unclosed <DL>
        var named: String? = null // folder whose <DL> comes next
        for (match in token.findAll(html)) {
            val tag = match.value.take(4).lowercase()
            val current = open.lastOrNull() ?: root.id
            when {
                tag.startsWith("<h3") -> {
                    val name = text(match.groupValues[2]).ifBlank { "Folder" }
                    val folder = BookmarkFolder(newId(), name, current, dateOf(match.groupValues[1], now))
                    folders.add(folder)
                    named = folder.id
                }
                tag.startsWith("<a") -> {
                    val url = attribute(match.groupValues[3], "href") ?: continue
                    if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) continue
                    bookmarks.add(
                        Bookmark(
                            id = newId(),
                            title = text(match.groupValues[4]).ifBlank { url },
                            url = url,
                            createdAtMs = dateOf(match.groupValues[3], now),
                            folderId = current,
                        ),
                    )
                }
                tag.startsWith("</dl") -> open.removeLastOrNull()
                else -> {
                    open.add(named ?: current)
                    named = null
                }
            }
        }
        return Imported(folders, bookmarks)
    }

    private fun attribute(attributes: String, name: String): String? =
        Regex("(?:^|\\s)$name\\s*=\\s*\"([^\"]*)\"", RegexOption.IGNORE_CASE)
            .find(attributes)?.groupValues?.get(1)?.let(::unescape)

    private fun dateOf(attributes: String, fallback: Long): Long =
        attribute(attributes, "add_date")?.toLongOrNull()?.takeIf { it > 0 }?.times(1000) ?: fallback

    private fun text(inner: String): String = unescape(inner.replace(Regex("<[^>]*>"), "")).trim()

    private fun escape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private val entity = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos);")

    private fun unescape(s: String): String = entity.replace(s) { match ->
        val name = match.groupValues[1]
        when (name) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            else -> {
                val code = if (name.startsWith("#x")) name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull()
                if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else match.value
            }
        }
    }
}
