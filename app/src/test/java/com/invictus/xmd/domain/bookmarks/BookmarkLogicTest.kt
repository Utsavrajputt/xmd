package com.invictus.xmd.domain.bookmarks

import com.invictus.xmd.database.entities.Bookmark
import com.invictus.xmd.database.entities.BookmarkFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarkLogicTest {

    private val folders = listOf(
        BookmarkFolder("a", "A & <B>", "", 1_000),
        BookmarkFolder("b", "Inner", "a", 2_000),
        BookmarkFolder("c", "Phone", "mobile", 3_000),
    )
    private val links = listOf(
        Bookmark("1", "Q \"x\"", "https://e.com/?a=1&b=2", createdAtMs = 5_000, folderId = "b"),
        Bookmark("2", "Mobile one", "https://m.com", createdAtMs = 6_000),
    )

    @Test
    fun folderCannotMoveIntoItself() {
        assertFalse(BookmarkTree.canMoveFolder(folders, "a", "a"))
        assertFalse(BookmarkTree.canMoveFolder(folders, "a", "b"))
        assertTrue(BookmarkTree.canMoveFolder(folders, "b", "mobile"))
    }

    @Test
    fun brokenDataIsRepaired() {
        val cycle = listOf(BookmarkFolder("x", "x", "y"), BookmarkFolder("y", "y", "x"))
        val (fixed, fixedLinks) = BookmarkTree.sanitize(cycle, links)
        assertEquals(listOf("", ""), fixed.map { it.parentId })
        assertEquals(listOf("mobile", "mobile"), fixedLinks.map { it.folderId })
    }

    @Test
    fun htmlRoundTripKeepsTheTree() {
        val html = BookmarkHtml.export(folders, links, "Mobile bookmarks")
        var id = 0
        val read = BookmarkHtml.parse(html, "Imported", 0) { "n${id++}" }
        val names = read.folders.associateBy { it.id }
        fun path(folderId: String): String =
            names[folderId]?.let { path(it.parentId) + "/" + it.name }.orEmpty()
        assertEquals(
            setOf("/Imported/Mobile bookmarks/Phone", "/Imported/A & <B>/Inner"),
            read.folders.map { path(it.id) }.filter { it.count { c -> c == '/' } == 3 }.toSet(),
        )
        assertEquals(
            setOf("Q \"x\" https://e.com/?a=1&b=2 /Imported/A & <B>/Inner", "Mobile one https://m.com /Imported/Mobile bookmarks"),
            read.bookmarks.map { "${it.title} ${it.url} ${path(it.folderId)}" }.toSet(),
        )
    }

    @Test
    fun onlyWebLinksAreImported() {
        val html = "<DL><p><DT><A HREF=\"javascript:alert(1)\">bad</A><DT><A HREF='x'>no</A></DL>"
        var id = 0
        assertTrue(BookmarkHtml.parse(html, "Imported", 0) { "${id++}" }.bookmarks.isEmpty())
    }
}
