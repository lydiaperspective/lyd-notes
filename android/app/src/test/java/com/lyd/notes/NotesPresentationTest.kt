package com.lyd.notes

import org.junit.Assert.*
import org.junit.Test

class NotesPresentationTest {
    private fun note(id: String, title: String = id, body: String = "", updated: Long = 1,
                     pinned: Boolean = false, archived: Boolean = false, tags: List<String> = emptyList(),
                     kind: String = "text", locked: Boolean = false) =
        Note(id, title, body, 1, updated, archived, pinned, tags, kind, locked)

    @Test fun pinnedThenRecentAndArchiveAreDistinct() {
        val notes = listOf(note("old", updated = 1), note("new", updated = 9),
            note("pinned", updated = 0, pinned = true), note("archived", archived = true))
        assertEquals(listOf("pinned", "new", "old"), visibleNotes(notes, "", false, "").map { it.id })
        assertEquals(listOf("archived"), visibleNotes(notes, "", true, "").map { it.id })
    }

    @Test fun searchesTitleBodyAndTagsWithoutProtectedOrCanvasData() {
        val notes = listOf(note("body", body = "Project Alpha", tags = listOf("work")),
            note("title", title = "ALPHA"), note("tag", tags = listOf("alpha", "work")),
            note("locked", body = "alpha", locked = true),
            note("canvas", body = "alpha", kind = "canvas"))
        assertEquals(setOf("body", "title", "tag"), visibleNotes(notes, " Alpha ", false, "").map { it.id }.toSet())
        assertEquals(setOf("body", "tag"), visibleNotes(notes, "alpha", false, "work").map { it.id }.toSet())
        assertEquals("Locked note", noteExcerpt(notes[3]))
        assertEquals("Canvas drawing", noteExcerpt(notes[4]))
    }

    @Test fun excerptUsesReadableHeadingAndPhotoPlaceholder() {
        val note = note("a", body = "# Project\n![photo](/api/photos/secret.jpg)\nthird line")
        assertEquals("Project [Photo]", noteExcerpt(note))
    }
}
