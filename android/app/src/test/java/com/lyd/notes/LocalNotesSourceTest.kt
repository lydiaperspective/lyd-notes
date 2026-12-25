package com.lyd.notes

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.UUID

private class MemoryFolder : FolderAccess {
    override val root="root"
    private data class Stored(var entry:FolderEntry,val parent:String,var bytes:ByteArray)
    private val files=linkedMapOf<String,Stored>()
    var failWriteTo: String?=null
    private var time=1L
    override fun children(parent:String)=files.values.filter { it.parent==parent }.map { it.entry }
    override fun create(parent:String,name:String,mime:String):FolderEntry {
        require(children(parent).none{it.name==name})
        val entry=FolderEntry(UUID.randomUUID().toString(),name,mime=="vnd.android.document/directory",time++)
        files[entry.key]=Stored(entry,parent,byteArrayOf())
        return entry
    }
    override fun read(entry:FolderEntry,limit:Int):ByteArray=files.getValue(entry.key).bytes.copyOf().also{require(it.size<=limit)}
    override fun write(entry:FolderEntry,bytes:ByteArray){
        val stored=files.getValue(entry.key)
        if(failWriteTo==entry.key){stored.bytes=bytes.take(3).toByteArray();failWriteTo=null;error("Simulated interrupted write")}
        stored.bytes=bytes.copyOf();stored.entry=stored.entry.copy(modified=time++)
    }
    override fun delete(entry:FolderEntry){files.remove(entry.key)}
    fun add(name:String,content:String):FolderEntry=create(root,name,"text/markdown").also{write(it,content.toByteArray())}
}

class LocalNotesSourceTest {
    @Test fun ordinaryMarkdownWithMetadataAndStableFilename()=runBlocking {
        val folder=MemoryFolder()
        val store=LocalNotesSource(folder)
        val note=store.save(null,"My / note","## Hello\n\n**world**\n")
        val file=folder.children(folder.root).single()
        assertTrue(file.name.endsWith(".md"))
        assertEquals(note.id,localId(file.name))
        val raw=folder.read(file,MAX_LOCAL_FILE).toString(Charsets.UTF_8)
        assertTrue(raw.startsWith("---\nlyd-notes: 1\n"))
        assertTrue(raw.endsWith("## Hello\n\n**world**\n"))
        val pinned=store.updateMetadata(note,pinned=true,archived=true,tags=listOf("home"))
        val changed=store.save(pinned,"Renamed","Changed")
        assertEquals(file.name,changed.localName)
        assertEquals(note.id,changed.id)
        assertEquals(listOf("home"),store.notes().single().tags)
        assertTrue(changed.pinned && changed.archived)
    }

    @Test fun externalFilesAndSyncthingConflictsAreDistinct()=runBlocking {
        val folder=MemoryFolder()
        val original=folder.add("Shopping.md","Milk\nBread")
        val store=LocalNotesSource(folder)
        val first=store.notes().single()
        assertEquals("Shopping",first.title)
        assertEquals("Milk\nBread",first.body)
        folder.write(original,"Milk\nEggs".toByteArray())
        assertEquals("Milk\nEggs",store.getNote(first.id).body)
        folder.add("Shopping.sync-conflict-20261224.md","Milk\nButter")
        assertEquals(2,store.notes().map { it.id }.distinct().size)
        assertTrue(store.notes().any{it.body.contains("Butter")})
    }

    @Test fun separateEditsMergeAndOverlappingEditsPreserveFile()=runBlocking {
        val folder=MemoryFolder();val store=LocalNotesSource(folder)
        val base=store.save(null,"Editing","one two three")
        val file=folder.children(folder.root).single()
        val remote=base.copy(body="ONE two three")
        folder.write(file,encodeLocalNote(remote))
        val merged=store.save(base,base.title,"one two THREE")
        assertEquals("ONE two THREE",merged.body)
        try { store.save(base,base.title,"FIRST two three");fail("Expected conflict") }
        catch(e:ApiException){assertEquals(409,e.status)}
        assertEquals("ONE two THREE",store.getNote(base.id).body)
    }

    @Test fun recoveryFileProtectsOriginalAfterInterruptedWrite()=runBlocking {
        val folder=MemoryFolder();val store=LocalNotesSource(folder)
        val base=store.save(null,"A","Old")
        val file=folder.children(folder.root).single()
        val original=folder.read(file,MAX_LOCAL_FILE)
        folder.failWriteTo=file.key
        try { store.save(base,"A","New");fail("Expected failure") }
        catch(e:IllegalStateException){assertTrue(e.message!!.contains("recovery"))}
        val backup=folder.children(folder.root).single{it.name.startsWith(".lyd-recovery-")}
        assertArrayEquals(original,folder.read(backup,MAX_LOCAL_FILE))
    }

    @Test fun backupRoundTripPhotosCanvasLinksAndArchive()=runBlocking {
        val one=MemoryFolder();val source=LocalNotesSource(one)
        val target=source.save(null,"Other note","Target")
        val photo=source.uploadPhoto(Base64.getEncoder().encodeToString(byteArrayOf(-1,-40,-1,12,-1,-39)))
        val link=encodedLocalLink(requireNotNull(target.localName))
        val written=source.save(null,"Linked","[Other]($link)\n![Photo](photos/$photo.jpg)")
        source.updateMetadata(written,archived=true,tags=listOf("project"))
        val canvas=source.save(null,"Diagram","{\"strokes\":[]}",kind="canvas")
        val backup=source.exportBackup()
        assertTrue(backup.getJSONArray("notes").toString().contains("/api/photos/$photo"))
        val two=MemoryFolder();val restored=LocalNotesSource(two)
        val result=restored.restoreBackup(backup)
        assertEquals(3,result.getInt("imported"))
        val recovered=restored.getNote(written.id)
        assertTrue(recovered.archived)
        assertEquals(written.body,recovered.body)
        assertEquals("canvas",restored.getNote(canvas.id).kind)
        assertEquals(3,restored.restoreBackup(backup).getInt("skipped"))
    }

    @Test fun lockedServerBackupsAreNotSilentlyDecrypted()=runBlocking {
        val folder=MemoryFolder();val source=LocalNotesSource(folder)
        val locked=JSONObject().put("id",UUID.randomUUID().toString()).put("title","Protected").put("body","secret").put("locked",true)
        val backup=JSONObject().put("format","lyd-notes-backup").put("version",1).put("notes",JSONArray().put(locked))
        try{source.restoreBackup(backup);fail("Expected protected-note rejection")}
        catch(e:IllegalArgumentException){assertTrue(e.message!!.contains("locked notes"))}
        assertTrue(folder.children(folder.root).isEmpty())
    }
}
