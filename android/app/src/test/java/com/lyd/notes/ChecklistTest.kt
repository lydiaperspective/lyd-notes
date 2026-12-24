package com.lyd.notes

import org.junit.Assert.*
import org.junit.Test

class ChecklistTest {
    @Test fun parsesUnorderedOrderedAndNestedTasks() {
        val body = "Shopping\n- [ ] Milk\n  * [x] Bread\n1. [X] Eggs\n2) [ ] Butter\n- Ordinary bullet"
        val parsed = Checklist.parse(body)
        assertEquals(listOf("Milk", "Bread", "Eggs", "Butter"), parsed.tasks.map { it.label })
        assertEquals(listOf(false, true, true, false), parsed.tasks.map { it.checked })
        assertEquals(listOf(1, 2, 3, 4), parsed.tasks.map { it.line })
    }

    @Test fun togglesOnlyMarkerPreservingWhitespaceAndCrLf() {
        val body = "Intro\r\n  - [ ]  Milk  \r\n- [X] Bread\r\n"
        val shape = Checklist.parse(body).structure
        val checked = Checklist.apply(body, shape, 1, true)!!
        assertEquals("Intro\r\n  - [x]  Milk  \r\n- [X] Bread\r\n", checked)
        assertEquals(shape, Checklist.parse(checked).structure)
        assertEquals(checked, Checklist.apply(checked, shape, 1, true))
        assertEquals(body, Checklist.apply(checked, shape, 1, false))
    }

    @Test fun refusesChangedTextOrReorderedItems() {
        val body = "- [ ] Milk\n- [ ] Bread"
        val shape = Checklist.parse(body).structure
        assertNull(Checklist.apply("- [ ] Bread\n- [ ] Milk", shape, 0, true))
        assertNull(Checklist.apply("- [ ] Oat milk\n- [ ] Bread", shape, 0, true))
        assertNull(Checklist.apply(body, shape, 99, true))
    }

    @Test fun mergesOtherCheckedStatesAndLeavesFencedExamplesAlone() {
        val body = "~~~md\n- [ ] example\n~~~\n- [ ] Milk\n- [ ] Bread"
        val parsed = Checklist.parse(body)
        assertEquals(listOf(3, 4), parsed.tasks.map { it.line })
        val remote = body.replace("[ ] Milk", "[x] Milk")
        val result = Checklist.apply(remote, parsed.structure, 4, true)
        assertEquals("~~~md\n- [ ] example\n~~~\n- [x] Milk\n- [x] Bread", result)
    }

    @Test fun snapshotBoundsTasksForRemoteViews() {
        val body = (1..120).joinToString("\n") { "- [ ] Item $it" }
        val snapshot = WidgetSnapshot.from(Note("id", "Checklist", body, 7, 0L))
        assertEquals(100, snapshot.tasks.size)
        assertEquals(120, snapshot.taskCount)
        assertEquals(7, snapshot.version)
    }
}
