package com.lyd.notes

import androidx.compose.ui.text.TextRange

private data class EditSpan(val start: Int, val end: Int, val inserted: String)

private fun editSpan(base: String, modified: String): EditSpan {
    var start = 0
    while (start < minOf(base.length,modified.length) && base[start] == modified[start]) start++
    var suffix = 0
    while (suffix < minOf(base.length,modified.length)-start &&
        base[base.length-suffix-1] == modified[modified.length-suffix-1]) suffix++
    return EditSpan(start,base.length-suffix,modified.substring(start,modified.length-suffix))
}

/** Same conservative, single-contiguous-edit merge as the server. Null preserves a conflicting local draft. */
internal fun mergeDraft(base: String, remote: String, local: String): String? {
    if (remote == base || local == remote) return local
    if (local == base) return remote
    if (drawingMergeConflict(base, remote, local)) return null
    val a = editSpan(base,remote); val b = editSpan(base,local)
    if (a.start == a.end && a.start == b.start && b.start == b.end)
        return base.substring(0,a.start)+a.inserted+b.inserted+base.substring(a.start)
    val (first,second) = when {
        a.start < b.start && a.end <= b.start -> a to b
        b.start < a.start && b.end <= a.start -> b to a
        else -> return null
    }
    return base.substring(0,first.start)+first.inserted+base.substring(first.end,second.start)+
        second.inserted+base.substring(second.end)
}

internal fun remapSelection(old: String, new: String, selection: TextRange): TextRange {
    val edit = editSpan(old,new)
    fun offset(value: Int): Int = when {
        value < edit.start -> value
        value >= edit.end -> value + edit.inserted.length - (edit.end-edit.start)
        else -> edit.start + edit.inserted.length
    }.coerceIn(0,new.length)
    return TextRange(offset(selection.start),offset(selection.end))
}
