package com.lyd.notes

import android.os.Bundle
import android.text.Html
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import java.text.DateFormat
import java.util.Date

private val light = lightColorScheme(primary = Color(0xFF006E59), secondary = Color(0xFF4B6358),
    background = Color(0xFFF5F7F3), surface = Color(0xFFFDFDF9), primaryContainer = Color(0xFFBEECDD))
private val dark = darkColorScheme(primary = Color(0xFF8BD7BA), secondary = Color(0xFFB0CCBE),
    background = Color(0xFF161E1C), surface = Color(0xFF202A27), primaryContainer = Color(0xFF245344))

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light) {
                NotesApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesApp(model: NotesModel = viewModel()) {
    var discard by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var logout by remember { mutableStateOf(false) }
    fun goBack() {
        if (model.busy) return
        if (model.dirty) discard = true else model.closeEditor()
    }
    BackHandler(enabled = model.screen == Screen.EDIT) { goBack() }
    BackHandler(enabled = model.screen == Screen.AUTH) { model.changeServer() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(if (model.screen == Screen.EDIT) "Note" else "LYD Notes", fontWeight = FontWeight.SemiBold)
                },
                navigationIcon = {
                    if (model.screen == Screen.EDIT) TextButton(onClick = { goBack() }, enabled = !model.busy) { Text("Back") }
                    else if (model.screen == Screen.AUTH) TextButton(onClick = model::changeServer, enabled = !model.busy) { Text("Back") }
                },
                actions = {
                    if (model.screen == Screen.NOTES) TextButton(onClick = { logout = true }, enabled = !model.busy) { Text("Sign out") }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (model.error.isNotBlank()) {
                Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                    Text(model.error, Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
            when (model.screen) {
                Screen.CONNECT -> Connection(model)
                Screen.AUTH -> Account(model)
                Screen.NOTES -> NotesList(model)
                Screen.EDIT -> Editor(model, onDelete = { deleting = true })
            }
        }
    }
    if (discard) Confirm("Discard changes?", "Changes that have not been saved will be lost.",
        onDismiss = { discard = false }, onConfirm = { discard = false; model.closeEditor() })
    if (deleting) Confirm("Delete note?", "This permanently removes the note from your server.",
        onDismiss = { deleting = false }, onConfirm = { deleting = false; model.delete() })
    if (logout) Confirm("Sign out?", "You can sign back in to access your notes on this server.",
        onDismiss = { logout = false }, onConfirm = { logout = false; model.signOut() })
}

@Composable
private fun Confirm(title: String, message: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(message) },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Confirm") } })
}

@Composable
private fun AccountLayout(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().padding(top = 44.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
    }
}

@Composable
private fun Connection(model: NotesModel) {
    AccountLayout {
        Text("Connect to your server", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("Enter the address of your self-hosted LYD Notes server.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(value = model.addressInput, onValueChange = { model.addressInput = it },
            enabled = !model.busy, label = { Text("Server address") }, placeholder = { Text("192.168.1.10:8080") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Text("HTTP connections are not encrypted. Use HTTPS for remote access and HTTP only on a trusted private network.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = model::connect, enabled = !model.busy && model.addressInput.isNotBlank(),
            modifier = Modifier.fillMaxWidth()) { Text(if (model.busy) "Checking connection…" else "Check connection & continue") }
    }
}

@Composable
private fun Account(model: NotesModel) {
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val mode = model.authMode
    val create = mode != "login"
    val label = when (mode) { "setup" -> "Create administrator"; "register" -> "Create account"; else -> "Sign in" }
    AccountLayout {
        Text("Connected", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
        Text(model.address, style = MaterialTheme.typography.bodySmall)
        Text(label, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(when (mode) {
            "setup" -> "No accounts exist yet. Set up the administrator for your server."
            "register" -> "Create your own notes workspace."
            else -> "Use your existing LYD Notes account."
        }, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(username, { username = it }, enabled = !model.busy, label = { Text("Username") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(password, { password = it }, enabled = !model.busy, label = { Text("Password") },
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = if (create) ({ Text("At least 10 characters") }) else null)
        Button(onClick = { model.authenticate(username, password); password = "" },
            enabled = !model.busy && username.isNotBlank() && if (create) password.length >= 10 else password.isNotBlank(),
            modifier = Modifier.fillMaxWidth()) { Text(label) }
        if (mode != "setup" && model.status?.registrationEnabled == true) {
            TextButton(onClick = { password = ""; model.switchAuth() }, enabled = !model.busy,
                modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(if (create) "Already have an account? Sign in" else "Create an account")
            }
        }
    }
}

@Composable
private fun NotesList(model: NotesModel) {
    var search by rememberSaveable { mutableStateOf("") }
    val visible = model.notes.filter { it.title.contains(search, ignoreCase = true) || it.body.contains(search, ignoreCase = true) }
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Your notes", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(model.user?.let { it.username + if (it.role == "admin") " · Admin" else "" }.orEmpty(),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = { model.open(null) }, enabled = !model.busy) { Text("+ New") }
        }
        OutlinedTextField(search, { search = it }, label = { Text("Search notes") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        TextButton(onClick = model::refresh, enabled = !model.busy) { Text("Refresh from server") }
        if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (search.isBlank()) "No notes yet. Create your first note." else "No matching notes.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(visible, key = { it.id }) { note ->
                    Card(Modifier.fillMaxWidth().clickable(enabled = !model.busy) { model.open(note) }) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(note.title.ifBlank { "Untitled" }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (note.body.isNotBlank()) Text(note.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(note.updatedAt)),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

private data class Format(val label: String, val before: String, val after: String = "")
private val formats = listOf(
    Format("Bold", "**", "**"), Format("Italic", "_", "_"), Format("Strike", "~~", "~~"),
    Format("H1", "# "), Format("H2", "## "), Format("• List", "- "), Format("1. List", "1. "),
    Format("Task", "- [ ] "), Format("Quote", "> "), Format("Code", "`", "`"),
    Format("Link", "[", "](https://)")
)

@Composable
private fun Editor(model: NotesModel, onDelete: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(model.title, { if (it.length <= 250) model.title = it }, enabled = !model.busy,
            label = { Text("Title") }, placeholder = { Text("Untitled note") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (model.dirty) "Unsaved changes" else if (model.current == null) "New draft" else "Synced",
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = { model.preview = !model.preview }, enabled = !model.busy) {
                Text(if (model.preview) "Edit" else "Preview")
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            formats.forEach { format ->
                OutlinedButton(onClick = { model.format(format.before, format.after) }, enabled = !model.preview && !model.busy,
                    contentPadding = PaddingValues(horizontal = 12.dp)) { Text(format.label) }
            }
        }
        if (model.preview) {
            val color = MaterialTheme.colorScheme.onSurface.toArgb()
            val document = remember(model.body.text) { markdownHtml(model.body.text) }
            Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                AndroidView(factory = { context -> TextView(context).apply {
                    textSize = 16f
                    setTextIsSelectable(true)
                    setPadding(12, 10, 12, 10)
                } }, update = { view ->
                    view.setTextColor(color)
                    view.text = Html.fromHtml(document, Html.FROM_HTML_MODE_COMPACT)
                }, modifier = Modifier.fillMaxWidth())
            }
        } else {
            OutlinedTextField(model.body, { if (it.text.length <= 250_000) model.body = it },
                enabled = !model.busy, placeholder = { Text("Start writing in Markdown…") },
                modifier = Modifier.fillMaxWidth().weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (model.current != null) TextButton(onClick = onDelete, enabled = !model.busy) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.weight(1f))
            Button(onClick = model::save, enabled = !model.busy) { Text("Save & sync") }
        }
    }
}

private fun markdownHtml(markdown: String): String {
    val extensions = listOf(StrikethroughExtension.create())
    val parser = Parser.builder().extensions(extensions).build()
    val renderer = HtmlRenderer.builder().extensions(extensions).escapeHtml(true).sanitizeUrls(true).build()
    val tasks = markdown.replace(Regex("(?m)^- \\[ \\] "), "- ☐ ").replace(Regex("(?mi)^- \\[x\\] "), "- ☑ ")
    return renderer.render(parser.parse(tasks))
}
