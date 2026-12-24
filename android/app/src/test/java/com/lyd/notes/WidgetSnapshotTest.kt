package com.lyd.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetSnapshotTest {
    @Test fun snapshotUsesSavedNoteIdentityAndTitle() {
        val note = Note("id", "Shopping list", "- Apples\n- Milk", 3, 0L)
        val snapshot = WidgetSnapshot.from(note)
        assertEquals(note.id, snapshot.id)
        assertEquals(note.title, snapshot.title)
        assertEquals(note.body, snapshot.excerpt)
        assertFalse(snapshot.missing)
    }

    @Test fun snapshotIsBoundedForLauncherRendering() {
        val note = Note("id", "Large note", "a".repeat(8000), 1, 0L)
        assertEquals(1800, WidgetSnapshot.from(note).excerpt.length)
    }

    @Test fun deletedSnapshotDoesNotKeepContent() {
        val snapshot = WidgetSnapshot("id", "", "", missing = true)
        assertTrue(snapshot.missing)
        assertEquals("", snapshot.title)
        assertEquals("", snapshot.excerpt)
    }
}
