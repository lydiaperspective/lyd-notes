package com.lyd.notes

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream

internal data class FolderEntry(val key: String, val name: String, val directory: Boolean, val modified: Long, val size: Long = -1L)
internal interface FolderAccess {
    val root: String
    fun children(parent: String): List<FolderEntry>
    fun create(parent: String, name: String, mime: String): FolderEntry
    fun read(entry: FolderEntry, limit: Int): ByteArray
    fun write(entry: FolderEntry, bytes: ByteArray)
    fun delete(entry: FolderEntry)
}

/** Storage Access Framework: no broad storage permission or hard-coded path. */
internal class SafFolderAccess(context: Context, private val tree: Uri) : FolderAccess {
    private val resolver = context.contentResolver
    override val root = DocumentsContract.getTreeDocumentId(tree)
    private fun uri(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree,id)
    private val projection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_SIZE
    )
    init {
        require(resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission }) {
            "Folder access was revoked. Select the folder again."
        }
    }
    override fun children(parent: String): List<FolderEntry> {
        val results = mutableListOf<FolderEntry>()
        resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent),projection,null,null,null)?.use { cursor ->
            while (cursor.moveToNext()) {
                results.add(FolderEntry(cursor.getString(0),cursor.getString(1),
                    cursor.getString(2)==DocumentsContract.Document.MIME_TYPE_DIR,cursor.getLong(3),cursor.getLong(4)))
            }
        } ?: error("Could not read the selected folder.")
        return results
    }
    override fun create(parent: String, name: String, mime: String): FolderEntry {
        val newUri = DocumentsContract.createDocument(resolver,uri(parent),mime,name) ?: error("Unable to create $name.")
        val entry = resolver.query(newUri,projection,null,null,null)?.use { cursor ->
            if (cursor.moveToFirst()) FolderEntry(cursor.getString(0),cursor.getString(1),
                cursor.getString(2)==DocumentsContract.Document.MIME_TYPE_DIR,cursor.getLong(3),cursor.getLong(4)) else null
        } ?: error("Unable to read newly created file.")
        if (entry.name != name) {
            runCatching { delete(entry) }
            error("A file named $name already exists.")
        }
        return entry
    }
    override fun read(entry: FolderEntry, limit: Int): ByteArray {
        return resolver.openInputStream(uri(entry.key))?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                require(output.size()+size <= limit) { "File ${entry.name} is too large." }
                output.write(buffer,0,size)
            }
            output.toByteArray()
        } ?: error("Unable to read ${entry.name}.")
    }
    override fun write(entry: FolderEntry, bytes: ByteArray) {
        resolver.openOutputStream(uri(entry.key),"wt")?.use { it.write(bytes); it.flush() }
            ?: error("Unable to write ${entry.name}.")
    }
    override fun delete(entry: FolderEntry) {
        check(DocumentsContract.deleteDocument(resolver,uri(entry.key))) { "Unable to delete ${entry.name}." }
    }
}

internal fun sourceFor(context: Context): NotesSource? {
    val session = SessionStore(context)
    session.localFolder?.let { return LocalNotesSource(SafFolderAccess(context,Uri.parse(it))) }
    val token = session.token() ?: return null
    return Api(session.address,token)
}
