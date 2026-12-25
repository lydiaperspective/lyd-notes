package com.lyd.notes

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

internal const val MAX_LOCAL_FILE = 2_000_000
internal const val MAX_BACKUP_BYTES = 32_000_000
internal val NOTE_ID = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
internal val PHOTO_REFERENCE = Regex("!?\\[[^]]*]\\((?:/api/photos/|photos/)([a-f0-9-]{36})(?:\\.jpg)?\\)")
private val MARKDOWN = Regex("(?i)\\.(md|markdown)$")
private const val CANVAS_SUFFIX = ".canvas.json"

internal fun isNoteFile(name: String): Boolean = !name.startsWith(".lyd-") &&
    (MARKDOWN.containsMatchIn(name) || name.endsWith(CANVAS_SUFFIX,ignoreCase=true))

internal fun localId(name: String): String {
    val stem = name.replace(MARKDOWN,"").removeSuffix(CANVAS_SUFFIX)
    val suffix = stem.takeLast(36)
    return if (NOTE_ID.matches(suffix) && (stem.length==36 || stem.dropLast(36).endsWith("--"))) suffix
    else UUID.nameUUIDFromBytes(("lyd-file:"+name).toByteArray(Charsets.UTF_8)).toString()
}

internal fun localVersion(bytes: ByteArray): Int =
    (ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(bytes)).int and Int.MAX_VALUE).coerceAtLeast(1)

internal fun localName(title: String, id: String, kind: String): String {
    val safe = title.map { if (it in "\\/:*?\"<>|" || it.isISOControl()) '_' else it }.joinToString("").trim().trim('.').take(70).ifBlank { "Untitled" }
    return "$safe--$id" + if (kind=="canvas") CANVAS_SUFFIX else ".md"
}

internal fun encodedLocalLink(name: String): String = URLEncoder.encode(name,"UTF-8").replace("+","%20")
internal fun decodedLocalLink(name: String): String = runCatching {
    URLDecoder.decode(name.replace("+","%2B"),"UTF-8")
}.getOrDefault(name)

internal fun validLocalName(name: String): Boolean =
    name.length in 1..220 && name !in listOf(".","..") && !name.contains('/') && !name.contains('\\') &&
        name.none { it.isISOControl() } && isNoteFile(name)

/**
 * Ordinary Markdown with a compact, valid YAML front matter. The body
 * remains byte-for-byte Markdown text. File names (rather than embedded IDs)
 * identify Syncthing conflict copies as independent, recoverable notes.
 */
internal fun encodeLocalNote(note: Note): ByteArray {
    require(!note.locked) { "Locked notes cannot be written as plaintext files." }
    val raw = if (note.kind=="canvas") JSONObject().put("lyd_canvas",1).put("title",note.title)
        .put("body",note.body).put("pinned",note.pinned).put("archived",note.archived)
        .put("tags",JSONArray(note.tags)).toString()
    else buildString {
        appendLine("---")
        appendLine("lyd-notes: 1")
        appendLine("title: ${JSONObject.quote(note.title)}")
        appendLine("pinned: ${note.pinned}")
        appendLine("archived: ${note.archived}")
        appendLine("tags: ${JSONArray(note.tags)}")
        appendLine("---")
        append(note.body)
    }
    return raw.toByteArray(Charsets.UTF_8)
}

private fun jsonTags(value: JSONArray?): List<String> =
    if (value==null) emptyList() else List(value.length()) { value.getString(it) }

internal fun decodeLocalNote(entry: FolderEntry, bytes: ByteArray): Note {
    val raw = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    val id = localId(entry.name)
    val title = entry.name.replace(MARKDOWN,"").removeSuffix(CANVAS_SUFFIX).ifBlank { "Untitled" }
    val base = Note(id,title,raw,localVersion(bytes),entry.modified,localName=entry.name)
    if (entry.name.endsWith(CANVAS_SUFFIX,ignoreCase=true)) {
        runCatching {
            val json = JSONObject(raw)
            require(json.optInt("lyd_canvas")==1)
            return base.copy(title=json.getString("title"),body=json.getString("body"),kind="canvas",
                pinned=json.optBoolean("pinned"),archived=json.optBoolean("archived"),tags=jsonTags(json.optJSONArray("tags")))
        }
    }
    val magic = Regex("^---\\r?\\nlyd-notes: 1\\r?\\n").find(raw) ?: return base
    val end = Regex("(?m)^---\\r?$").find(raw,magic.range.last+1) ?: return base
    return runCatching {
        val header = raw.substring(magic.range.last+1,end.range.first).lineSequence()
            .mapNotNull { line -> val index=line.indexOf(':'); if(index<0)null else line.substring(0,index).trim() to line.substring(index+1).trim() }
            .toMap()
        val after = end.range.last+1
        val bodyStart = if(raw.getOrNull(after)=='\n') after+1 else after
        base.copy(title=header["title"]?.let { JSONTokener(it).nextValue() as String } ?: title,
            body=raw.substring(bodyStart),pinned=header["pinned"]=="true",archived=header["archived"]=="true",
            tags=header["tags"]?.let { jsonTags(JSONArray(it)) }.orEmpty())
    }.getOrDefault(base)
}
