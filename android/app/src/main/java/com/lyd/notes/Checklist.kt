package com.lyd.notes

import java.security.MessageDigest

internal data class ChecklistTask(val line: Int, val label: String, val checked: Boolean)
internal data class ParsedChecklist(val structure: String, val tasks: List<ChecklistTask>, internal val markers: Map<Int, Int>)

internal fun sha256(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

/**
 * Recognizes Markdown task-list markers, including ordered and nested lists.
 * The fingerprint ignores only task completion marks: a click can merge with
 * other checkbox changes but never silently target a reworded/moved item.
 */
internal object Checklist {
    private val task = Regex("""^[ \t]*(?:[-+*]|[0-9]{1,9}[.)])[ \t]+\[([ xX])\]([ \t]+(.*)|$)""")
    private val fence = Regex("""^[ \t]*([`~]{3,})(.*)$""")

    fun parse(body: String): ParsedChecklist {
        val normalized = body.toCharArray()
        val tasks = mutableListOf<ChecklistTask>()
        val markers = mutableMapOf<Int, Int>()
        var offset = 0
        var openFence: Char? = null
        var fenceLength = 0
        body.split('\n').forEachIndexed { lineNumber, raw ->
            val line = raw.removeSuffix("\r")
            val boundary = fence.matchEntire(line)
            val fenceRun = boundary?.groupValues?.get(1)
            val uniform = fenceRun != null && fenceRun.all { it == fenceRun.first() }
            if (openFence != null) {
                if (uniform && fenceRun!!.first() == openFence && fenceRun.length >= fenceLength &&
                    boundary!!.groupValues[2].isBlank()) {
                    openFence = null
                }
            } else if (uniform) {
                openFence = fenceRun!!.first()
                fenceLength = fenceRun.length
            } else {
                val match = task.matchEntire(line)
                if (match != null) {
                    val marker = offset + match.groups[1]!!.range.first
                    val checked = normalized[marker] != ' '
                    normalized[marker] = ' '
                    val content = match.groupValues[3].trim()
                    tasks.add(ChecklistTask(lineNumber, content.ifBlank { "Untitled task" }, checked))
                    markers[lineNumber] = marker
                }
            }
            offset += raw.length + 1
        }
        return ParsedChecklist(sha256(String(normalized)), tasks, markers)
    }

    // null means the displayed list's structure has changed; refresh and ask
    // for a new tap rather than modifying an ambiguous or different task.
    fun apply(body: String, structure: String, line: Int, checked: Boolean): String? {
        val parsed = parse(body)
        if (parsed.structure != structure) return null
        val marker = parsed.markers[line] ?: return null
        if ((body[marker] != ' ') == checked) return body
        return body.replaceRange(marker, marker + 1, if (checked) "x" else " ")
    }
}
