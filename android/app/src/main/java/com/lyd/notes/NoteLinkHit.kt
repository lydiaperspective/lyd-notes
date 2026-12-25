package com.lyd.notes

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.OffsetMapping

internal data class NoteLinkSpan(val start: Int,val end: Int,val destination: String)

/** Use the same inline parser as the renderer; do not turn code or photo text into links. */
internal fun noteLinks(text: String): List<NoteLinkSpan> {
    val result = mutableListOf<NoteLinkSpan>()
    var offset = 0
    var fence: Char? = null
    for(line in text.split('\n')) {
        val marker = Regex("^ {0,3}(`{3,}|~{3,})").find(line)?.groupValues?.get(1)?.first()
        if(marker!=null) {
            if(fence==null) fence=marker else if(fence==marker) fence=null
            offset += line.length+1
            continue
        }
        if(fence==null) inlinePairs(line,offset).filter { it.opening=="[" && it.contentEnd>it.contentStart }.forEach {
            result += NoteLinkSpan(it.contentStart,it.contentEnd,it.closing.removePrefix("](").removeSuffix(")"))
        }
        offset += line.length+1
    }
    return result
}

/** Hit test visible link glyphs, rather than assigning taps anywhere on the line to a link. */
internal fun linkAtPosition(layout: TextLayoutResult,mapping: OffsetMapping,links: List<NoteLinkSpan>,position: Offset): NoteLinkSpan? {
    if(position.x<0 || position.y<0 || position.x>layout.size.width || position.y>layout.size.height) return null
    val offset = layout.getOffsetForPosition(position)
    val length = layout.layoutInput.text.length
    for (candidate in listOf(offset,offset-1)) {
        if(candidate !in 0 until length) continue
        val bounds = layout.getBoundingBox(candidate)
        if(!bounds.contains(position)) continue
        val link = links.firstOrNull { candidate in mapping.originalToTransformed(it.start) until mapping.originalToTransformed(it.end) }
        if(link!=null) return link
    }
    return null
}
