package com.lyd.notes

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.UUID

/** Local folder is the canonical store. External sync is handled by the user's folder sync app. */
internal class LocalNotesSource(private val folder: FolderAccess) : NotesSource {
    companion object { private val mutex = Mutex() }
    private suspend fun <T> io(action: () -> T): T = withContext(Dispatchers.IO) { mutex.withLock { action() } }
    private fun entries() = folder.children(folder.root).filter { !it.directory && isNoteFile(it.name) }
    private fun indexed(): Map<String,FolderEntry> {
        val all = entries()
        val counts = all.groupingBy { localId(it.name) }.eachCount()
        return all.associateBy { entry ->
            val id = localId(entry.name)
            if (counts[id]==1) id else UUID.nameUUIDFromBytes(("lyd-file:"+entry.name).toByteArray()).toString()
        }
    }
    private fun read(id: String, entry: FolderEntry): Note =
        decodeLocalNote(entry,folder.read(entry,MAX_LOCAL_FILE)).copy(id=id)
    private fun list(): List<Note> = indexed().map { (id,entry) -> read(id,entry) }
        .sortedWith(compareByDescending<Note> { it.pinned }.thenByDescending { it.updatedAt })
    private fun entry(id: String): FolderEntry = indexed()[id] ?: throw ApiException(404,"Note file no longer exists.")
    private fun validate(note: Note) {
        require(note.title.length<=250 && note.body.length<=250_000) { "Note is too large." }
        require(note.kind in listOf("text","canvas") && !note.locked) { "Unsupported local note type." }
        require(note.tags.size<=50 && note.tags.all { it.isNotBlank() && it.length<=64 }) { "Use up to 50 tags of 64 characters each." }
    }
    suspend fun revision(): List<FolderEntry> = io { entries().sortedBy { it.key } }
    override suspend fun notes(): List<Note> = io { list() }
    override suspend fun getNote(id: String): Note = io { read(id,entry(id)) }

    private fun createNote(note: Note, fileName: String = localName(note.title,note.id,note.kind)): Note {
        validate(note)
        require(validLocalName(fileName)) { "Invalid note filename." }
        val doc = folder.create(folder.root,fileName,if(note.kind=="canvas") "application/json" else "text/markdown")
        val bytes = encodeLocalNote(note)
        try {
            folder.write(doc,bytes)
            check(folder.read(doc,MAX_LOCAL_FILE).contentEquals(bytes)) { "File verification failed." }
        } catch (e: Exception) {
            // Never delete a file that may have been changed externally.
            throw IllegalStateException("Could not finish writing ${doc.name}. Your draft is still available.",e)
        }
        return decodeLocalNote(doc.copy(modified=System.currentTimeMillis()),bytes).copy(id=note.id)
    }

    /** SAF providers do not guarantee atomic replacement. Keep a recovery copy
     * until the replacement has been verified, and refuse stale snapshots. */
    private fun replaceNote(doc: FolderEntry, expected: Int, note: Note): Note {
        validate(note)
        val original = folder.read(doc,MAX_LOCAL_FILE)
        if(localVersion(original)!=expected) throw ApiException(409,"File changed during save. Retry with the latest note.")
        val bytes = encodeLocalNote(note)
        if(original.contentEquals(bytes)) return decodeLocalNote(doc,original).copy(id=note.id)
        val recovery = folder.create(folder.root,".lyd-recovery-${UUID.randomUUID()}.bak","application/octet-stream")
        var replaced = false
        try {
            folder.write(recovery,original)
            check(folder.read(recovery,MAX_LOCAL_FILE).contentEquals(original)) { "Recovery copy could not be verified." }
            if(!folder.read(doc,MAX_LOCAL_FILE).contentEquals(original)) {
                folder.delete(recovery)
                throw ApiException(409,"File changed before saving. Your draft was kept.")
            }
            replaced = true
            folder.write(doc,bytes)
            check(folder.read(doc,MAX_LOCAL_FILE).contentEquals(bytes)) { "File verification failed." }
            runCatching { folder.delete(recovery) }
            return decodeLocalNote(doc.copy(modified=System.currentTimeMillis()),bytes).copy(id=note.id)
        } catch(e: Exception) {
            if(!replaced) { runCatching { folder.delete(recovery) }; throw e }
            throw IllegalStateException("File save was interrupted. The original was kept as ${recovery.name}; your draft remains in the app.",e)
        }
    }

    override suspend fun save(existing: Note?, title: String, body: String, kind: String): Note = io {
        if(existing==null) return@io createNote(Note(UUID.randomUUID().toString(),title,body,1,System.currentTimeMillis(),kind=kind))
        val doc = entry(existing.id)
        val remote = read(existing.id,doc)
        require(remote.kind==kind && existing.kind==kind) { "Note type changed." }
        val mergedTitle = if(remote.version==existing.version) title
            else mergeDraft(existing.title,remote.title,title) ?: throw ApiException(409,"Title changed in another device.")
        val mergedBody = if(remote.version==existing.version) body else if(kind=="text")
            mergeDraft(existing.body,remote.body,body) ?: throw ApiException(409,"Overlapping file edits. Keep your draft as a conflict copy.")
        else throw ApiException(409,"Canvas changed on another device. Keep your draft as a copy.")
        replaceNote(doc,remote.version,remote.copy(title=mergedTitle,body=mergedBody))
    }

    override suspend fun updateMetadata(note: Note, archived: Boolean, pinned: Boolean, tags: List<String>): Note = io {
        val doc=entry(note.id)
        val remote=read(note.id,doc)
        if(remote.version!=note.version) throw ApiException(409,"File changed on another device. Refresh first.")
        replaceNote(doc,remote.version,remote.copy(archived=archived,pinned=pinned,tags=tags.map { it.trim() }.distinct()))
    }
    override suspend fun delete(note: Note) = io {
        val doc=entry(note.id)
        if(read(note.id,doc).version!=note.version) throw ApiException(409,"File changed. Refresh before deleting.")
        folder.delete(doc)
    }

    private fun photoDirectory(create: Boolean): FolderEntry? {
        val entry = folder.children(folder.root).find { it.name=="photos" }
        if(entry!=null) { require(entry.directory) { "A file named photos blocks the photo folder." }; return entry }
        return if(create) folder.create(folder.root,"photos",DocumentsContract.Document.MIME_TYPE_DIR) else null
    }
    private fun photoBytes(encoded: String): ByteArray {
        require(encoded.length<=1_400_000) { "Photo is too large." }
        val bytes=Base64.getDecoder().decode(encoded)
        require(bytes.size in 4..1_000_000 && bytes[0]==0xff.toByte() && bytes[1]==0xd8.toByte() &&
            bytes[bytes.size-2]==0xff.toByte() && bytes.last()==0xd9.toByte()) { "Expected a JPEG of at most 1 MB." }
        return bytes
    }
    private fun savePhoto(id: String, bytes: ByteArray) {
        require(NOTE_ID.matches(id))
        val parent=photoDirectory(true)!!
        val existing=folder.children(parent.key).find { it.name=="$id.jpg" }
        if(existing!=null) {
            require(folder.read(existing,1_000_000).contentEquals(bytes)) { "Photo ID already contains different data." }
            return
        }
        val doc=folder.create(parent.key,"$id.jpg","image/jpeg")
        folder.write(doc,bytes)
        check(folder.read(doc,1_000_000).contentEquals(bytes)) { "Photo write could not be verified." }
    }
    override suspend fun uploadPhoto(encoded: String): String = io {
        val id=UUID.randomUUID().toString();savePhoto(id,photoBytes(encoded));id
    }
    override suspend fun photo(id: String): Bitmap = io {
        require(NOTE_ID.matches(id))
        val parent=photoDirectory(false) ?: throw ApiException(404,"Photo unavailable.")
        val doc=folder.children(parent.key).find { it.name=="$id.jpg" } ?: throw ApiException(404,"Photo unavailable.")
        val bytes=folder.read(doc,1_000_000)
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        require(bounds.outWidth>0 && bounds.outHeight>0) { "Unsupported photo." }
        var sample=1
        while(maxOf(bounds.outWidth,bounds.outHeight)/sample>1600) sample*=2
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply { inSampleSize=sample })
            ?: error("Unable to decode photo.")
    }

    private fun destinationMap(body: String, transform: (String)->String): String =
        Regex("\\]\\(([^)]+)\\)").replace(body) { match -> "]("+transform(match.groupValues[1])+")" }
    override suspend fun exportBackup(password: String?): JSONObject = io {
        val notes=list()
        val names=notes.associateBy { it.localName }
        val array=JSONArray()
        for(note in notes) {
            val body=if(note.kind=="text") destinationMap(note.body) { dest ->
                if(dest.matches(Regex("photos/[a-f0-9-]{36}\\.jpg"))) "/api/photos/"+dest.removePrefix("photos/").removeSuffix(".jpg")
                else names[decodedLocalLink(dest)]?.let { "/note/${it.id}" } ?: dest
            } else note.body
            array.put(JSONObject().put("id",note.id).put("title",note.title).put("body",body)
                .put("created_at",note.updatedAt).put("updated_at",note.updatedAt).put("archived",note.archived)
                .put("pinned",note.pinned).put("tags",JSONArray(note.tags)).put("kind",note.kind)
                .put("locked",false).put("local_name",note.localName))
        }
        val photos=JSONArray()
        var estimatedBytes=array.toString().toByteArray().size
        photoDirectory(false)?.let { dir ->
            for(doc in folder.children(dir.key).filter { !it.directory && it.name.endsWith(".jpg") && NOTE_ID.matches(it.name.removeSuffix(".jpg")) }) {
                val bytes=folder.read(doc,1_000_000)
                estimatedBytes += bytes.size*4/3+100
                require(estimatedBytes<=MAX_BACKUP_BYTES) { "Backup exceeds 32 MB." }
                photos.put(JSONObject().put("id",doc.name.removeSuffix(".jpg")).put("data",Base64.getEncoder().encodeToString(bytes)))
            }
        }
        val result=JSONObject().put("format","lyd-notes-backup").put("version",1).put("notes",array).put("photos",photos)
        require(result.toString().toByteArray().size<=MAX_BACKUP_BYTES) { "Backup exceeds 32 MB." }
        result
    }
    override suspend fun restoreBackup(data: JSONObject): JSONObject = io {
        require(data.optString("format")=="lyd-notes-backup" && data.optInt("version")==1) { "Invalid backup." }
        val input=data.getJSONArray("notes")
        val photos=data.optJSONArray("photos") ?: JSONArray()
        require(input.length()<=10000 && photos.length()<=10000) { "Backup exceeds supported limits." }
        val existing=list()
        val existingIds=existing.map { it.id }.toSet()
        val names=folder.children(folder.root).map { it.name }.toMutableSet()
        val map=existing.associate { it.id to requireNotNull(it.localName) }.toMutableMap()
        val records=mutableListOf<Note>()
        var skipped=0
        val seen=mutableSetOf<String>()
        for(i in 0 until input.length()) {
            val record=input.getJSONObject(i);val id=record.getString("id")
            require(NOTE_ID.matches(id) && seen.add(id)) { "Invalid or duplicate note ID." }
            require(!record.optBoolean("locked")) { "This backup contains locked notes. Remove their locks on the server before exporting a plaintext folder backup." }
            val note=Note(id,record.getString("title"),record.getString("body"),1,record.optLong("updated_at"),
                record.optBoolean("archived"),record.optBoolean("pinned"),
                record.optJSONArray("tags")?.let { tags -> List(tags.length()) { tags.getString(it) } }.orEmpty(),record.optString("kind","text"))
            validate(note)
            if(id in existingIds) { skipped++;continue }
            val preferred=record.optString("local_name")
            val name=if(validLocalName(preferred) && localId(preferred)==id && preferred !in names &&
                (note.kind=="canvas")==preferred.endsWith(".canvas.json")) preferred else localName(note.title,id,note.kind)
            require(names.add(name)) { "A backup filename conflicts with an existing file. Nothing has been overwritten." }
            map[id]=name;records.add(note.copy(localName=name))
        }
        val photoRecords=mutableListOf<Pair<String,ByteArray>>()
        val photoIds=mutableSetOf<String>()
        for(i in 0 until photos.length()){
            val photo=photos.getJSONObject(i);val id=photo.getString("id")
            require(NOTE_ID.matches(id)&&photoIds.add(id)){"Invalid or duplicate photo ID."}
            photoRecords.add(id to photoBytes(photo.getString("data")))
        }
        val existingPhotos=photoDirectory(false)?.let { folder.children(it.key).associateBy { doc -> doc.name } }.orEmpty()
        for((id,bytes) in photoRecords) existingPhotos["$id.jpg"]?.let { require(folder.read(it,1_000_000).contentEquals(bytes)) {"Photo ID conflict. No notes imported."} }
        for((id,bytes) in photoRecords) savePhoto(id,bytes)
        var imported=0
        for(note in records){
            val body=if(note.kind=="text") destinationMap(note.body) { dest ->
                when {
                    dest.matches(Regex("/api/photos/[a-f0-9-]{36}")) -> "photos/"+dest.removePrefix("/api/photos/")+".jpg"
                    dest.startsWith("/note/") -> map[dest.removePrefix("/note/")]?.let(::encodedLocalLink) ?: dest
                    else -> dest
                }
            } else note.body
            createNote(note.copy(body=body),requireNotNull(note.localName));imported++
        }
        JSONObject().put("imported",imported).put("skipped",skipped)
    }
}
