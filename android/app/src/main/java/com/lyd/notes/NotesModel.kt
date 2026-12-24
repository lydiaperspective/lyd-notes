package com.lyd.notes

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

enum class Screen { CONNECT, AUTH, NOTES, EDIT }

class NotesModel(application: Application) : AndroidViewModel(application) {
    private val store = SessionStore(application)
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
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    var current by mutableStateOf<Note?>(null)
        private set
    var title by mutableStateOf("")
    var body by mutableStateOf(TextFieldValue(""))
    var preview by mutableStateOf(false)
    val dirty get() = title != current?.title.orEmpty() || body.text != current?.body.orEmpty()
    private var token: String? = store.token()
    private fun api() = Api(address, token)

    init { if (address.isNotBlank()) connect() }

    private fun task(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        viewModelScope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "Something went wrong. Try again." }
            finally { busy = false }
        }
    }

    fun connect() = task {
        val target = normalizeAddress(addressInput)
        val result = Api(target).status()
        if (target != address) {
            token = null; store.clearToken()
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
                token = null; store.clearToken()
            }
        }
        screen = Screen.AUTH
    }

    fun authenticate(name: String, password: String) = task {
        try {
            val session = Api(address).authenticate(authMode, name, password)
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
        notes = api().notes()
    }
    fun switchAuth() {
        if (busy || status?.setupRequired != false || status?.registrationEnabled != true) return
        authMode = if (authMode == "login") "register" else "login"
        error = ""
    }
    fun changeServer() {
        if (busy) return
        store.disconnect(); token = null; user = null; notes = emptyList()
        address = ""; addressInput = ""; status = null; error = ""; screen = Screen.CONNECT
    }
    fun refresh() = task { notes = api().notes() }
    fun open(note: Note?) {
        if (busy) return
        current = note; title = note?.title.orEmpty(); body = TextFieldValue(note?.body.orEmpty())
        preview = false; error = ""; screen = Screen.EDIT
    }
    fun closeEditor() {
        if (busy) return
        current = null; title = ""; body = TextFieldValue(""); error = ""; screen = Screen.NOTES
    }
    fun save() = task {
        val saved = api().save(current, title, body.text)
        notes = listOf(saved) + notes.filterNot { it.id == saved.id }
        current = saved; title = saved.title
    }
    fun delete() = task {
        val note = current ?: return@task
        api().delete(note); notes = notes.filterNot { it.id == note.id }; current = null
        title = ""; body = TextFieldValue(""); screen = Screen.NOTES
    }
    fun signOut() = task {
        try { api().logout() } catch (e: ApiException) { if (e.status != 401) throw e }
        store.clearToken(); token = null; user = null; notes = emptyList()
        current = null; title = ""; body = TextFieldValue("")
        authMode = "login"
        screen = Screen.AUTH
        status = Api(address).status()
        authMode = if (status?.setupRequired == true) "setup" else "login"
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
