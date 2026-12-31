package com.lyd.notes

/** Never search or preview a protected body; canvas JSON is not user-visible text. */
internal fun visibleNotes(notes: List<Note>, query: String, archived: Boolean, tag: String): List<Note> {
    val search = query.trim()
    return notes.asSequence().filter { note ->
        note.archived == archived && (tag.isEmpty() || tag in note.tags) &&
            (search.isEmpty() || note.title.contains(search, ignoreCase = true) ||
                note.tags.any { it.contains(search, ignoreCase = true) } ||
                (!note.locked && note.kind != "canvas" && note.body.contains(search, ignoreCase = true)))
    }.sortedWith(compareByDescending<Note> { it.pinned }.thenByDescending { it.updatedAt }).toList()
}

internal fun noteExcerpt(note: Note): String = when {
    note.locked -> "Locked note"
    note.kind == "canvas" -> "Canvas drawing"
    else -> {
        val content = if ("lyd-drawing " in note.body) drawingSummary(note.body) else note.body
        content.lineSequence().filter { it.isNotBlank() }.take(2).joinToString(" ")
            .replace(Regex("!\\[[^]]*]\\([^)]*\\)"), "[Photo]")
            .replace(Regex("^#{1,6}\\s+"), "").take(160)
    }
}
