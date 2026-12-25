package com.lyd.notes

import android.app.Application
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

enum class Screen { CONNECT, AUTH, NOTES, EDIT, SETTINGS }
sealed interface NoteShortcut {
    data object New : NoteShortcut
    data class Existing(val id: String) : NoteShortcut
}

class NotesModel(application: Application) : AndroidViewModel(application) {
    private val store = SessionStore(application)
    private val widgetStore = WidgetStore(application)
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
    var body by mutableStateOf(TextFieldValue(""))
    var preview by mutableStateOf(false)
    val dirty get() = title != current?.title.orEmpty() || body.text != current?.body.orEmpty()
    private var token: String? = store.token()
    private fun api() = Api(address, token)

    init {
        QuickNote.restore(context)
        NoteWidgetProvider.renderAll(context)
        if (address.isNotBlank()) connect()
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
        if (busy || user == null || token == null) return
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
        ReminderStore(context).clear()
        BiometricNoteAccess(context).clear()
        token = null
        store.clearToken()
        runCatching { widgetStore.clear() }
        QuickNote.cancel(context)
    }

    private fun task(action: suspend () -> Unit) {
        if (busy) return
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

    fun connect() = task {
        val target = normalizeAddress(addressInput)
        val result = Api(target).status()
        if (target != address) {
            clearSession()
        }
        address = target; addressInput = target; status = result; store.address = target
        authMode = if (result.setupRequired) "setup" else "login"
        if (token != null && !result.setupRequired) {
            try {
                val profile = api().me()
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
    }
    fun switchAuth() {
        if (busy || status?.setupRequired != false || status?.registrationEnabled != true) return
        authMode = if (authMode == "login") "register" else "login"
        error = ""
    }
    fun changeServer() {
        if (busy) return
        clearSession()
        store.disconnect(); user = null; notes = emptyList()
        pendingShortcut = null; shortcutConfirmation = false
        address = ""; addressInput = ""; status = null; error = ""; screen = Screen.CONNECT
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
        insertMarkdown("\n![Photo](/api/photos/$id)\n")
        notice = "Photo attached. Save the note to keep its link."
    }
    suspend fun photo(id: String) = api().photo(id)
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
        if (busy) return
        openInternal(null)
        kind = "canvas"
    }
    fun open(note: Note?) {
        if (busy) return
        if (note?.locked == true) unlockTarget = note else openInternal(note)
    }
    fun cancelUnlock() { unlockTarget = null }
    fun unlock(note: Note, password: String?, deviceKey: String?, onSuccess: () -> Unit = {}) = task {
        val opened = api().unlock(note.id, password, deviceKey)
        unlockTarget = null
        openInternal(opened)
        onSuccess()
    }
    fun changeLock(note: Note, locked: Boolean, password: String) = task {
        val saved = api().lock(note, locked, password)
        notes = notes.map { if (it.id == saved.id) saved else it }
        widgetStore.update(saved)
        if (current?.id == saved.id) closeEditorInternal()
        notice = if (locked) "Note locked." else "Note lock removed."
    }
    private fun openInternal(note: Note?) {
        closeGrant(note?.id)
        current = note; kind = note?.kind ?: "text"; title = note?.title.orEmpty(); body = TextFieldValue(note?.body.orEmpty())
        preview = false; error = ""; screen = Screen.EDIT
    }
    fun closeEditor() {
        if (busy) return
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
        closeGrant()
        current = null; title = ""; body = TextFieldValue(""); error = ""; screen = Screen.NOTES
    }
    fun save() = task {
        val saved = api().save(current, title, body.text, kind)
        notes = listOf(if (saved.locked) saved.copy(body = "") else saved) + notes.filterNot { it.id == saved.id }
        current = saved; title = saved.title
        widgetStore.update(saved)
    }
    fun delete() = task {
        val note = current ?: return@task
        api().delete(note); notes = notes.filterNot { it.id == note.id }
        widgetStore.deleted(note.id)
        closeEditorInternal()
    }
    fun signOut() = task {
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
        if (value.text.length <= 250_000) body = markdownShortcut(body, value)
    }
    fun insertMarkdown(value: String) {
        val start = body.selection.min
        val end = body.selection.max
        val text = body.text.replaceRange(start, end, value)
        if (text.length <= 250_000) body = TextFieldValue(text, TextRange(start + value.length))
    }
    fun format(before: String, after: String = "") {
        if (preview || busy) return
        val start = body.selection.min; val end = body.selection.max
        val prefix = if (after.isEmpty() && start > 0 && body.text[start - 1] != '\n') "\n$before" else before
        val replacement = prefix + body.text.substring(start, end) + after
        body = TextFieldValue(body.text.replaceRange(start, end, replacement),
            TextRange(start + prefix.length, end + prefix.length))
    }
}
