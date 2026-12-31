package com.lyd.notes

import android.app.Application
import android.net.Uri
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

enum class Screen { CONNECT, AUTH, NOTES, EDIT, SETTINGS }
sealed interface NoteShortcut {
    data object New : NoteShortcut
    data class Existing(val id: String) : NoteShortcut
}

class NotesModel(application: Application) : AndroidViewModel(application) {
    private val store = SessionStore(application)
    private val widgetStore = WidgetStore(application)
    private val drafts = application.getSharedPreferences("editor_draft", android.content.Context.MODE_PRIVATE)
    private var lastDraft: String? = null
    private val context = application
    var quickNoteEnabled by mutableStateOf(QuickNote.enabled(application))
        private set
    var notificationAllowed by mutableStateOf(QuickNote.canPost(application))
        private set
    var shortcutConfirmation by mutableStateOf(false)
        private set
    private var pendingShortcut: NoteShortcut? = null
    var screen by mutableStateOf(Screen.CONNECT)
        private set
    var localFolder by mutableStateOf(store.localFolder)
        private set
    val isLocal get() = localFolder != null
    var addressInput by mutableStateOf(store.address)
    var address by mutableStateOf(store.address)
        private set
    var status by mutableStateOf<ServerStatus?>(null)
        private set
    var authMode by mutableStateOf("login")
    var user by mutableStateOf<User?>(null)
        private set
    var notes by mutableStateOf<List<Note>>(emptyList())
        private set
    var notice by mutableStateOf("")
        private set
    var syncing by mutableStateOf(false)
        private set
    var syncMessage by mutableStateOf("")
        private set
    var syncConflict by mutableStateOf(false)
        private set
    private var foreground = true
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    var unlockTarget by mutableStateOf<Note?>(null)
        private set
    var current by mutableStateOf<Note?>(null)
        private set
    var kind by mutableStateOf("text")
        private set
    var title by mutableStateOf("")
    private val markdownInput = InlineMarkdownInput()
    var body by mutableStateOf(TextFieldValue(""))
    internal var drawingSession by mutableStateOf<DrawingSession?>(null)
        private set
    internal fun beginDrawing(data: String, block: DocumentBlock.Drawing? = null): Boolean {
        if (busy || screen != Screen.EDIT || kind != "text" || syncConflict || drawingSession != null) return false
        if (readCanvas(data) == null) return false
        val original = block?.let { target ->
            drawingBlocks(body.text).singleOrNull { it.id == target.id && it == target }?.data(body.text) ?: return false
        }
        drawingSession = DrawingSession(block?.id ?: java.util.UUID.randomUUID().toString(), body, original, data)
        return true
    }
    internal fun updateDrawing(data: String) {
        drawingSession = drawingSession?.copy(draft=data)
    }
    internal fun finishDrawing(asCopy: Boolean = false): Boolean {
        val session = drawingSession ?: return false
        if (busy || screen != Screen.EDIT || kind != "text") return false
        val next = if (session.original != null && !asCopy) {
            replaceDrawing(body, session.id, session.original, session.draft)
        } else {
            val selection = remapSelection(session.base.text, body.text, session.base.selection)
            insertDrawing(body.copy(selection=selection), session.draft,
                if (asCopy) java.util.UUID.randomUUID().toString() else session.id)
        } ?: return false
        markdownInput.reset()
        body = next
        drawingSession = null
        return true
    }
    internal fun cancelDrawing() { drawingSession = null }
    internal fun deleteDrawing(block: DocumentBlock.Drawing, expected: String): Boolean {
        if (busy || screen != Screen.EDIT) return false
        val next = removeDrawing(body, block.id, expected) ?: return false
        markdownInput.reset()
        body = next
        return true
    }
    var editorGeneration by mutableIntStateOf(0)
        private set
    var preview by mutableStateOf(false)
    val dirty get() = title != current?.title.orEmpty() || body.text != current?.body.orEmpty()
    private var token: String? = store.token()
    private fun api(): NotesSource = localFolder?.let { LocalNotesSource(SafFolderAccess(context,Uri.parse(it))) }
        ?: Api(address,token)

    init {
        QuickNote.restore(context)
        NoteWidgetProvider.renderAll(context)
        if (isLocal) openLocal() else if (address.isNotBlank()) connect()
        viewModelScope.launch {
            var lastFolderRefresh=0L
            var lastFullFolderScan=0L
            var folderRevision: List<FolderEntry>?=null
            var scannedFolder: String?=null
            while (isActive) {
                delay(700)
                if (foreground && screen == Screen.EDIT) persistDraft()
                if (foreground && screen == Screen.EDIT && status?.liveSync == true && !busy && !syncing &&
                    !syncConflict && kind == "text" && drawingSession == null && current?.locked != true && (isLocal || token != null)) syncText()
                if (foreground && isLocal && screen==Screen.NOTES && !busy && !syncing &&
                    android.os.SystemClock.elapsedRealtime()-lastFolderRefresh>2500L) {
                    lastFolderRefresh=android.os.SystemClock.elapsedRealtime()
                    val selectedFolder=localFolder
                    try {
                        val local=api() as LocalNotesSource
                        val revision=local.revision()
                        if (revision!=folderRevision || scannedFolder!=selectedFolder || lastFolderRefresh-lastFullFolderScan>15000L) {
                            val fresh=local.notes()
                            if (screen==Screen.NOTES && !busy && localFolder==selectedFolder) {
                                if (notes!=fresh) { notes=fresh;widgetStore.sync(fresh) }
                                folderRevision=revision;scannedFolder=selectedFolder;lastFullFolderScan=lastFolderRefresh
                            }
                        }
                    } catch(e: CancellationException) { throw e }
                    catch(e: Exception) { if (screen==Screen.NOTES) error=e.message ?: "Folder unavailable. Select it again." }
                }
            }
        }
    }
    fun setForeground(value: Boolean) {
        foreground = value
        if (!value) persistDraft()
    }
    private fun draftScope() = store.storageScope()?.let { "draft:$it" }
    private fun clearDraft() { lastDraft = null; drafts.edit().remove("value").apply() }
    private fun persistDraft() {
        if (screen != Screen.EDIT || current?.locked == true) return
        if (!dirty) { if (lastDraft != null) clearDraft(); return }
        val scope = draftScope() ?: return
        val json = JSONObject().put("title",title).put("body",body.text).put("kind",kind)
        current?.let { json.put("id",it.id).put("baseTitle",it.title).put("baseBody",it.body).put("version",it.version) }
        val encoded = json.toString()
        if (lastDraft == encoded) return
        runCatching { drafts.edit().putString("value",store.seal(encoded,scope)).apply(); lastDraft = encoded }
    }
    private fun recoverDraft() {
        val scope = draftScope() ?: return
        val value = runCatching { JSONObject(store.open(drafts.getString("value",null) ?: return,scope)) }.getOrNull() ?: return
        val id = value.optString("id")
        val fresh = notes.find { it.id == id }
        if (fresh?.locked == true) { clearDraft(); notice = "A previous draft belongs to a note locked on another device."; return }
        val base = fresh?.copy(title=value.optString("baseTitle"),body=value.optString("baseBody"),version=value.optInt("version",fresh.version))
        openInternal(base)
        kind = value.optString("kind","text")
        title = value.optString("title"); body = TextFieldValue(value.optString("body"))
        // If the original was deleted, recover as a separate new draft instead of recreating its ID.
        if (id.isNotBlank() && fresh == null) title = (title+" (recovered copy)").take(250)
        notice = "Recovered your unsynced local draft."
        persistDraft()
    }
    private suspend fun syncText() {
        val base = current
        val sentTitle = title
        val sentBody = body.text
        val editing = dirty
        if (!editing && base == null) return
        syncing = editing
        if (editing) syncMessage = if(isLocal) "Saving to folder…" else "Syncing…"
        try {
            val saved = if (editing) api().save(base,sentTitle,sentBody) else api().getNote(requireNotNull(base).id)
            if (!editing && (screen != Screen.EDIT || current?.id != base?.id || current?.version != base?.version || busy)) return
            if (saved.locked) { syncConflict = true; syncMessage = "Note was locked elsewhere. Save a copy or reopen."; return }
            val rebasedTitle = mergeDraft(sentTitle,saved.title,title)
            val rebasedBody = mergeDraft(sentBody,saved.body,body.text)
            if (editing || saved.version != base?.version) {
                notes = listOf(saved) + notes.filterNot { it.id == saved.id }
                widgetStore.update(saved)
            }
            current = saved
            if (rebasedTitle == null || rebasedBody == null) {
                syncConflict = true
                syncMessage = "Concurrent edits overlap. Your draft has been kept."
            } else {
                title = rebasedTitle
                if (body.text != rebasedBody) {
                    body = TextFieldValue(rebasedBody, remapSelection(body.text,rebasedBody,body.selection))
                }
                syncMessage = if (dirty) "Pending changes" else if(isLocal) "Saved to folder" else "Live · synced"
            }
        } catch (e: CancellationException) { throw e }
        catch (e: ApiException) {
            if (!editing && (screen != Screen.EDIT || current?.id != base?.id || busy)) return
            if (e.status == 423 && !dirty) {
                closeEditorInternal()
                try { notes = api().notes(); widgetStore.sync(notes) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { notes = notes.filterNot { it.id == base?.id } }
                notice = "That note was locked on another device."
                return
            }
            if (e.status in listOf(409,423,404,401)) {
                syncConflict = true
                syncMessage = e.message ?: "Sync stopped. Your draft has been kept."
            } else syncMessage = if(isLocal) "Folder unavailable · draft kept in editor" else "Sync unavailable · draft kept in editor"
        } catch (_: Exception) { syncMessage = if(isLocal) "Folder save unavailable · draft kept in editor" else "Offline · draft kept in editor" }
        finally { syncing = false; persistDraft(); processShortcut() }
    }
    fun saveConflictCopy() = task {
        val saved = api().save(null,(title.ifBlank { "Untitled" } + " (conflict copy)").take(250), body.text, kind)
        notes = listOf(saved) + notes.filterNot { it.id == saved.id }; widgetStore.update(saved)
        openInternal(saved)
    }
    fun discardConflict() = task {
        val id = current?.id
        notes = api().notes(); widgetStore.sync(notes)
        val latest = notes.find { it.id == id }
        if (latest == null || latest.locked) { closeEditorInternal(); if (latest != null) unlockTarget = latest }
        else openInternal(latest)
    }

    fun updateQuickNotePreference(enabled: Boolean) {
        QuickNote.setEnabled(context, enabled)
        quickNoteEnabled = enabled
        notificationAllowed = QuickNote.canPost(context)
    }
    fun resumeNotification() {
        QuickNote.restore(context)
        notificationAllowed = QuickNote.canPost(context)
    }

    fun settings() {
        if (!busy && user != null) { error = ""; screen = Screen.SETTINGS }
    }
    fun closeSettings() {
        if (!busy) { error = ""; screen = Screen.NOTES }
    }
    fun shortcutRequest(shortcut: NoteShortcut) {
        pendingShortcut = shortcut
        processShortcut()
    }
    fun shortcutDecision(discard: Boolean) {
        shortcutConfirmation = false
        if (!discard) pendingShortcut = null else processShortcut(force = true)
    }
    private fun processShortcut(force: Boolean = false) {
        if (busy || syncing || user == null || (!isLocal && token == null)) return
        val shortcut = pendingShortcut ?: return
        if (screen == Screen.EDIT && dirty && !force) {
            shortcutConfirmation = true
            return
        }
        pendingShortcut = null
        shortcutConfirmation = false
        when (shortcut) {
            NoteShortcut.New -> open(null)
            is NoteShortcut.Existing -> task {
                val fresh = api().notes()
                notes = fresh
                widgetStore.sync(fresh)
                val note = fresh.find { it.id == shortcut.id }
                if (note == null) {
                    closeEditorInternal()
                    error = "That note is no longer available on this account."
                } else if (note.locked) unlockTarget = note else openInternal(note)
            }
        }
    }

    private fun clearSession() {
        clearDraft()
        ReminderStore(context).clear()
        BiometricNoteAccess(context).clear()
        token = null
        store.clearToken()
        runCatching { widgetStore.clear() }
        QuickNote.cancel(context)
    }

    private fun task(action: suspend () -> Unit) {
        if (busy || syncing) return
        busy = true
        error = ""; notice = ""
        viewModelScope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                error = e.message ?: "Something went wrong. Try again."
                if (e is ApiException && e.status == 401 && user != null) {
                    // Preserve a possibly unsaved draft, but stop exposing stale widget data.
                    clearSession()
                    error = "Session expired. Copy unsaved changes, then sign out and sign in again."
                }
            }
            finally { busy = false; processShortcut() }
        }
    }

    private suspend fun enterLocal() {
        // Read the folder first: don't show a blank workspace if permission was revoked.
        val fresh=api().notes()
        status=ServerStatus(false,false,true)
        user=User("Local folder","local");notes=fresh;screen=Screen.NOTES
        QuickNote.restore(context);widgetStore.sync(fresh);NoteWidgetProvider.renderAll(context)
        recoverDraft()
    }
    private fun openLocal() = task {
        enterLocal()
    }
    fun selectLocalFolder(uri: Uri) = task {
        val flags=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val previous = localFolder
        context.contentResolver.takePersistableUriPermission(uri,flags)
        try { LocalNotesSource(SafFolderAccess(context,uri)).notes() }
        catch(e: Exception) {
            if (previous != uri.toString()) runCatching { context.contentResolver.releasePersistableUriPermission(uri,flags) }
            throw e
        }
        if (previous != uri.toString()) { clearSession(); releaseFolder() }
        localFolder=uri.toString();store.localFolder=localFolder
        enterLocal()
    }
    fun connect() = task {
        val target = normalizeAddress(addressInput)
        val result = Api(target).status()
        if (target != address || isLocal) {
            clearSession()
            releaseFolder()
        }
        address = target; addressInput = target; status = result; store.address = target
        authMode = if (result.setupRequired) "setup" else "login"
        if (token != null && !result.setupRequired) {
            try {
                val profile = Api(address,token).me()
                enter(profile)
                return@task
            } catch (e: ApiException) {
                if (e.status != 401) throw e
                clearSession()
                user = null; notes = emptyList()
            }
        } else if (result.setupRequired) clearSession()
        screen = Screen.AUTH
    }

    fun authenticate(name: String, password: String) = task {
        try {
            val session = Api(address).authenticate(authMode, name, password)
            // Widgets are session-scoped, never carried over to a different account.
            widgetStore.clear()
            store.save(address, session.token); token = session.token
            enter(session.user)
        } catch (e: ApiException) {
            if (e.status == 409 && authMode == "setup") {
                status = Api(address).status()
                if (status?.setupRequired == false) authMode = "login"
            }
            throw e
        }
    }

    private suspend fun enter(profile: User) {
        user = profile; screen = Screen.NOTES
        QuickNote.restore(context)
        notes = api().notes()
        widgetStore.sync(notes)
        NoteWidgetProvider.renderAll(context)
        recoverDraft()
    }
    fun switchAuth() {
        if (busy || status?.setupRequired != false || status?.registrationEnabled != true) return
        authMode = if (authMode == "login") "register" else "login"
        error = ""
    }
    private fun releaseFolder() {
        localFolder?.let { value ->
            runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(value),
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        }
        localFolder=null;store.localFolder=null
    }
    fun changeServer() {
        if (busy || syncing) return
        clearSession()
        releaseFolder()
        store.disconnect(); user = null; notes = emptyList()
        pendingShortcut = null; shortcutConfirmation = false
        address = ""; addressInput = ""; status = null; error = ""; screen = Screen.CONNECT
    }
    fun changeStorage() = task {
        if (!isLocal && token!=null) {
            try { api().logout() } catch(e: CancellationException) { throw e } catch (_: Exception) { }
        }
        clearSession();releaseFolder();store.disconnect()
        user=null;notes=emptyList();current=null;unlockTarget=null;title="";body=TextFieldValue("")
        pendingShortcut=null;shortcutConfirmation=false;address="";addressInput="";status=null;screen=Screen.CONNECT
    }
    fun refresh() = task {
        notes = api().notes()
        widgetStore.sync(notes)
    }
    fun updateMetadata(note: Note, archived: Boolean = note.archived, pinned: Boolean = note.pinned, tags: List<String> = note.tags) = task {
        val saved = api().updateMetadata(note, archived, pinned, tags)
        notes = notes.map { if (it.id == saved.id) (if (saved.locked) saved.copy(body = "") else saved) else it }
        if (current?.id == saved.id) current = saved
        widgetStore.update(saved)
    }
    fun deleteNote(note: Note) = task {
        api().delete(note)
        notes = notes.filterNot { it.id == note.id }
        widgetStore.deleted(note.id)
        if (current?.id == note.id) closeEditorInternal()
    }
    fun addPhoto(uri: Uri) = task {
        val encoded = withContext(Dispatchers.IO) { encodePhoto(context, uri) }
        val id = api().uploadPhoto(encoded)
        val destination=if(isLocal) "photos/$id.jpg" else "/api/photos/$id"
        insertMarkdown("\n![Photo]($destination)\n")
        notice = "Photo attached."
    }
    internal fun removePhoto(photo: DocumentBlock.Photo): Boolean {
        if(busy || screen!=Screen.EDIT) return false
        val updated=removePhotoReference(body,photo)
        if(updated==null) { notice="The photo moved. Hold it again to remove it.";return false }
        markdownInput.reset()
        body=updated
        return true
    }
    suspend fun photo(id: String) = api().photo(id)
    fun noteLink(note: Note): String = if(isLocal) note.localName?.let(::encodedLocalLink) ?: "/note/${note.id}" else "/note/${note.id}"
    fun linkedNote(destination: String): Note? = notes.find {
        destination=="/note/${it.id}" || (isLocal && decodedLocalLink(destination)==it.localName)
    }
    fun exportBackup(uri: Uri, password: String? = null) = task {
        val json = api().exportBackup(password).toString()
        withContext(Dispatchers.IO) {
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                ?: error("Could not open backup file.")
        }
        notice = "Backup exported."
    }
    fun restoreBackup(uri: Uri) = task {
        val json = withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    val count = stream.read(chunk)
                    if (count < 0) break
                    require(buffer.size() + count <= 32_000_000) { "Backup is larger than 32 MB." }
                    buffer.write(chunk, 0, count)
                }
                JSONObject(buffer.toString(Charsets.UTF_8.name()))
            } ?: error("Could not open backup file.")
        }
        val result = api().restoreBackup(json)
        notes = api().notes(); widgetStore.sync(notes)
        notice = "Restored ${result.getInt("imported")} notes; skipped ${result.getInt("skipped")} existing notes."
    }
    fun openCanvas() {
        if (busy || syncing) return
        openInternal(null)
        kind = "canvas"
    }
    fun open(note: Note?) {
        if (busy || syncing) return
        if (note?.locked == true) { error = ""; unlockTarget = note } else openInternal(note)
    }
    fun cancelUnlock() { if (!busy) { unlockTarget = null; error = "" } }
    internal fun unlock(note: Note, password: String?, deviceKey: String? = null,
                        enrollment: PendingBiometricEnrollment? = null,
                        onFailure: (Exception) -> Unit = {}) {
        val access = BiometricNoteAccess(context)
        if (busy || syncing || unlockTarget?.id != note.id) {
            enrollment?.let(access::discardEnrollment)
            onFailure(IllegalStateException("Please wait and try again."))
            return
        }
        task {
            try {
                val opened = api().unlock(note.id, password, enrollment?.credential ?: deviceKey)
                val enrolled = enrollment?.let { runCatching { access.commitEnrollment(note.id, it) }.getOrDefault(false) }
                unlockTarget = null
                openInternal(opened)
                if (enrolled != null) notice = if (enrolled) "Biometric unlock enabled."
                    else "Note unlocked, but biometric enrollment could not be saved. Enable it again next time."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A rejected biometric-only credential is no longer useful on this
                // session. Re-enable it with the password; network errors keep it.
                if (password == null && deviceKey != null && e is ApiException && e.status == 403)
                    runCatching { access.forget(note.id) }
                onFailure(e)
                throw e
            } finally {
                enrollment?.let(access::discardEnrollment)
            }
        }
    }
    fun changeLock(note: Note, locked: Boolean, password: String) = task {
        val saved = api().lock(note, locked, password)
        // Changing the lock revokes all device credentials on the server.
        runCatching { BiometricNoteAccess(context).forget(note.id) }
        notes = notes.map { if (it.id == saved.id) saved else it }
        widgetStore.update(saved)
        if (current?.id == saved.id) closeEditorInternal()
        notice = if (locked) "Note locked." else "Note lock removed."
    }
    private fun openInternal(note: Note?) {
        drawingSession = null
        editorGeneration++
        markdownInput.reset()
        clearDraft()
        closeGrant(note?.id)
        current = note; kind = note?.kind ?: "text"; title = note?.title.orEmpty(); body = TextFieldValue(note?.body.orEmpty())
        syncConflict = false; syncMessage = ""
        preview = false; error = ""; screen = Screen.EDIT
    }
    fun closeEditor() {
        if (busy || syncing) return
        closeEditorInternal()
    }
    private fun closeGrant(next: String? = null) {
        val old = current?.takeIf { it.locked && it.id != next } ?: return
        val connection = api()
        viewModelScope.launch {
            try { connection.relock(old.id) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
    }
    private fun closeEditorInternal() {
        drawingSession = null
        clearDraft()
        closeGrant()
        current = null; title = ""; body = TextFieldValue(""); error = ""; syncConflict = false; syncMessage = ""; screen = Screen.NOTES
    }
    fun save() = task {
        if (syncConflict) return@task
        saveCurrent()
    }
    fun saveAndOpen(note: Note) = task {
        if(syncConflict) return@task
        if(dirty) saveCurrent()
        val fresh=notes.find{it.id==note.id} ?: error("Linked note no longer exists.")
        if(fresh.locked) unlockTarget=fresh else openInternal(fresh)
    }
    private suspend fun saveCurrent() {
        val saved = api().save(current, title, body.text, kind)
        notes = listOf(if (saved.locked) saved.copy(body = "") else saved) + notes.filterNot { it.id == saved.id }
        current = saved; title = saved.title
        if (body.text != saved.body) body = TextFieldValue(saved.body, remapSelection(body.text,saved.body,body.selection))
        clearDraft()
        widgetStore.update(saved)
    }
    fun delete() = task {
        val note = current ?: return@task
        api().delete(note); notes = notes.filterNot { it.id == note.id }
        widgetStore.deleted(note.id)
        closeEditorInternal()
    }
    fun signOut() = task {
        if (isLocal) {
            clearSession();releaseFolder();store.disconnect()
            user=null;notes=emptyList();current=null;title="";body=TextFieldValue("");status=null
            pendingShortcut=null;shortcutConfirmation=false;address="";addressInput="";screen=Screen.CONNECT
            return@task
        }
        var revoked = true
        if (token != null) {
            try { api().logout() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { revoked = e is ApiException && e.status == 401 }
        }
        // Always remove locally displayed account data, even if the server is offline.
        clearSession()
        user = null; notes = emptyList(); pendingShortcut = null; shortcutConfirmation = false
        current = null; unlockTarget = null; title = ""; body = TextFieldValue("")
        authMode = "login"
        screen = Screen.AUTH
        if (!revoked) {
            error = "Signed out on this device. The server could not revoke the old session."
            return@task
        }
        status = Api(address).status()
        authMode = if (status?.setupRequired == true) "setup" else "login"
    }
    fun editBody(value: TextFieldValue) {
        if (value.text.length <= 250_000) {
            val updated=markdownInput.edit(body,value)
            if(updated.text.length<=250_000) body=updated else markdownInput.reset()
        }
    }
    fun insertMarkdown(value: String) {
        val start = body.selection.min
        val end = body.selection.max
        val text = body.text.replaceRange(start, end, value)
        if (text.length <= 250_000) body = TextFieldValue(text, TextRange(start + value.length))
    }
    fun format(before: String, after: String = "") {
        if (preview || busy) return
        markdownInput.reset()
        val start = body.selection.min; val end = body.selection.max
        val prefix = if (after.isEmpty() && start > 0 && body.text[start - 1] != '\n') "\n$before" else before
        val replacement = prefix + body.text.substring(start, end) + after
        body = TextFieldValue(body.text.replaceRange(start, end, replacement),
            TextRange(start + prefix.length, end + prefix.length))
    }
}
