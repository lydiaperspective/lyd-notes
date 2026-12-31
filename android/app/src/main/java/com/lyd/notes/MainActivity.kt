package com.lyd.notes

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.style.URLSpan
import android.text.style.ClickableSpan
import android.text.method.LinkMovementMethod
import android.graphics.drawable.BitmapDrawable
import android.view.View
import androidx.compose.foundation.Image
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.sp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.commonmark.ext.gfm.tables.TablesExtension
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import java.text.DateFormat
import java.util.Date

private val light = lightColorScheme(
    primary = Color(0xFF006E59), onPrimary = Color.White,
    primaryContainer = Color(0xFFBEECDD), onPrimaryContainer = Color(0xFF063C2E),
    secondary = Color(0xFF4B6358), onSecondary = Color.White,
    secondaryContainer = Color(0xFFD9E8DE), onSecondaryContainer = Color(0xFF253C31),
    background = Color(0xFFF5F7F3), onBackground = Color(0xFF19241F),
    surface = Color(0xFFFDFDF9), onSurface = Color(0xFF19241F),
    surfaceVariant = Color(0xFFE7EEE9), onSurfaceVariant = Color(0xFF46554D),
    surfaceContainerLow = Color(0xFFF3F6F1), surfaceContainer = Color(0xFFEDF2ED),
    surfaceContainerHigh = Color(0xFFE5ECE6), surfaceContainerHighest = Color(0xFFDCE6DF),
    outline = Color(0xFF77867D), outlineVariant = Color(0xFFD0DED5))
private val dark = darkColorScheme(
    primary = Color(0xFF8BD7BA), onPrimary = Color(0xFF00382B),
    primaryContainer = Color(0xFF245344), onPrimaryContainer = Color(0xFFC6F5E2),
    secondary = Color(0xFFB0CCBE), onSecondary = Color(0xFF23392F),
    secondaryContainer = Color(0xFF30483C), onSecondaryContainer = Color(0xFFD4E9DD),
    background = Color(0xFF121A17), onBackground = Color(0xFFE3EBE5),
    surface = Color(0xFF17211D), onSurface = Color(0xFFE3EBE5),
    surfaceVariant = Color(0xFF293B33), onSurfaceVariant = Color(0xFFB8CABF),
    surfaceContainerLow = Color(0xFF1C2722), surfaceContainer = Color(0xFF232F29),
    surfaceContainerHigh = Color(0xFF2D3B34), surfaceContainerHighest = Color(0xFF35463D),
    outline = Color(0xFF83988B), outlineVariant = Color(0xFF3B5148))

class MainActivity : ComponentActivity() {
    private val model by viewModels<NotesModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) acceptShortcut(intent)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light) {
                SideEffect {
                    if (model.current?.locked == true) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                    else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                }
                NotesApp(model, onPin = { note ->
                    val requested = NoteWidgetProvider.pin(this, note)
                    Toast.makeText(this, if (requested) "Confirm the widget on your home screen."
                        else "Add LYD Note from your launcher's widget picker.", Toast.LENGTH_LONG).show()
                })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptShortcut(intent)
    }

    override fun onResume() {
        super.onResume()
        model.resumeNotification()
        model.setForeground(true)
    }

    override fun onPause() {
        model.setForeground(false)
        super.onPause()
    }

    private fun acceptShortcut(intent: Intent?) {
        when (intent?.action) {
            ACTION_NEW_NOTE -> model.shortcutRequest(NoteShortcut.New)
            ACTION_OPEN_NOTE -> intent.getStringExtra(EXTRA_NOTE_ID)?.let {
                model.shortcutRequest(NoteShortcut.Existing(it))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesApp(model: NotesModel, onPin: (Note) -> Unit) {
    var discard by remember { mutableStateOf(false) }
    var pendingNavigation by remember { mutableStateOf<(() -> Unit)?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var logout by remember { mutableStateOf(false) }
    var switchStorage by remember { mutableStateOf(false) }
    var focusMode by rememberSaveable { mutableStateOf(false) }
    var canvasFullscreen by rememberSaveable(model.editorGeneration) { mutableStateOf(false) }
    val listState = rememberSaveableStateHolder()
    val fullCanvas = canvasFullscreen && model.screen == Screen.EDIT && model.kind == "canvas"
    val activity = LocalActivity.current
    val portraitCanvas = portraitCanvasWindow()
    DisposableEffect(activity, fullCanvas, portraitCanvas) {
        val window = activity?.window
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it,it.decorView) }
        if(fullCanvas) {
            controller?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (portraitCanvas) controller?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            else controller?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        onDispose { if(fullCanvas) controller?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
    fun navigate(action: () -> Unit) {
        if (model.busy || model.syncing) return
        if (model.screen == Screen.EDIT && model.dirty) {
            pendingNavigation = action; discard = true
        } else action()
    }
    fun goBack() = navigate(model::closeEditor)
    BackHandler(enabled = model.screen == Screen.EDIT) { if (fullCanvas) canvasFullscreen = false else goBack() }
    BackHandler(enabled = model.screen == Screen.AUTH) { model.changeServer() }
    BackHandler(enabled = model.screen == Screen.SETTINGS) { model.closeSettings() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val windowWidth = maxWidth
        val wide = windowWidth >= 700.dp
        val workspace = model.screen == Screen.NOTES || model.screen == Screen.EDIT
        val split = wide && workspace && !(focusMode && model.screen == Screen.EDIT) && !fullCanvas
        Scaffold(containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = if (fullCanvas) WindowInsets(0, 0, 0, 0) else ScaffoldDefaults.contentWindowInsets,
            topBar = {
                if (!workspace) TopAppBar(
                    title = {
                        Text(if (model.screen == Screen.SETTINGS) "Settings" else "LYD Notes",
                            fontWeight = FontWeight.SemiBold)
                    },
                    navigationIcon = {
                        if (model.screen == Screen.SETTINGS) WorkspaceIconButton("back", "Back", onClick = model::closeSettings)
                        else if (model.screen == Screen.AUTH) WorkspaceIconButton("back", "Back", enabled = !model.busy, onClick = model::changeServer)
                    }
                )
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
                .then(if (fullCanvas) Modifier.canvasSafeDrawing(portraitCanvas) else Modifier).imePadding()) {
                if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                AnimatedVisibility(model.notice.isNotBlank()) {
                    Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
                        Text(model.notice, Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (model.error.isNotBlank()) {
                    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                        Text(model.error, Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
                if (workspace) {
                    Row(Modifier.fillMaxSize()) {
                        if (split || model.screen == Screen.NOTES) {
                            Surface(modifier = if (split) Modifier.width((windowWidth * .34f).coerceIn(260.dp, 340.dp)).fillMaxHeight()
                                else Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                                listState.SaveableStateProvider(model.localFolder ?: "${model.address}:${model.user?.username.orEmpty()}") {
                                    NotesList(model, onOpen = { note ->
                                    if (note?.id == null || model.screen != Screen.EDIT || model.current?.id != note.id)
                                        navigate { focusMode = false; if (model.screen == Screen.EDIT) model.closeEditor(); model.open(note) }
                                }, onCanvas = { navigate { focusMode = false; if (model.screen == Screen.EDIT) model.closeEditor(); model.openCanvas() } },
                                    onSettings = { navigate { if(model.screen == Screen.EDIT) model.closeEditor(); model.settings() } })
                                }
                            }
                        }
                        if (split) VerticalDivider()
                        if (model.screen == Screen.EDIT) Box(Modifier.weight(1f).fillMaxHeight()) {
                            key(model.editorGeneration) {
                                if (model.kind == "canvas") CanvasNoteEditor(model, fullscreen = fullCanvas, onFullscreenChange = { canvasFullscreen = it }, onDelete = { deleting = true }, onBack = { goBack() })
                                else Editor(model, onDelete = { deleting = true }, onPin = onPin, onBack = { goBack() },
                                    onFocusToggle = if (wide) ({ focusMode = !focusMode }) else null, focused = focusMode,
                                    onSettings = { navigate { model.closeEditor(); model.settings() } })
                            }
                        } else if (split) Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                ToolGlyph("note", MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("Select a note", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                } else when (model.screen) {
                    Screen.CONNECT -> Connection(model)
                    Screen.AUTH -> Account(model)
                    Screen.SETTINGS -> NotesSettings(model, onLogout = { logout = true }, onChangeStorage = { switchStorage = true })
                    else -> Unit
                }
            }
        }
    }
    model.unlockTarget?.let { note -> key(note.id) { UnlockNoteDialog(model, note) } }
    if (model.shortcutConfirmation) Confirm("Open another note?", "Your current note has unsaved changes. Discard them and open the shortcut?",
        onDismiss = { model.shortcutDecision(false) }, onConfirm = { model.shortcutDecision(true) })
    if (discard) Confirm("Discard changes?", "Changes that have not been saved will be lost.",
        onDismiss = { discard = false; pendingNavigation = null }, onConfirm = { discard = false; val action = pendingNavigation; pendingNavigation = null; action?.invoke() })
    if (deleting) Confirm("Delete note?", if (model.isLocal) "This permanently removes the note from your folder." else "This permanently removes the note from your server.",
        onDismiss = { deleting = false }, onConfirm = { deleting = false; model.delete() })
    if (switchStorage) Confirm("Change storage?",
        "This disconnects the current storage without deleting its notes. To move notes to the new storage, export a backup before switching.",
        { switchStorage = false }) { switchStorage=false;model.changeStorage() }
    if (logout) Confirm(if(model.isLocal) "Disconnect folder?" else "Sign out?",
        if(model.isLocal) "Your files stay in the selected folder. You can reconnect it whenever you want."
        else "You can sign back in to access your notes on this server.",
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
    val folderPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(model::selectLocalFolder) }
    AccountLayout {
        Text("Choose note storage", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("Local folder", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text("Store notes as Markdown files on this device. Choose a folder that Syncthing or Syncthingy can also access. No server or account required.")
        Button(onClick = { folderPicker.launch(model.localFolder?.let(android.net.Uri::parse)) },
            enabled = !model.busy, modifier = Modifier.fillMaxWidth()) { Text("Choose local notes folder") }
        HorizontalDivider()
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
            supportingText = if (create) ({ Text("At least 8 characters") }) else null)
        Button(onClick = { model.authenticate(username, password); password = "" },
            enabled = !model.busy && username.isNotBlank() && if (create) password.length >= 8 else password.isNotBlank(),
            modifier = Modifier.fillMaxWidth()) { Text(label) }
        if (mode != "setup" && model.status?.registrationEnabled == true) {
            TextButton(onClick = { password = ""; model.switchAuth() }, enabled = !model.busy,
                modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(if (create) "Already have an account? Sign in" else "Create an account")
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun NotesList(model: NotesModel, onOpen: (Note?) -> Unit, onCanvas: () -> Unit, onSettings: () -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    var archived by rememberSaveable { mutableStateOf(false) }
    var tag by rememberSaveable { mutableStateOf("") }
    var filters by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<Note?>(null) }
    var deleting by remember { mutableStateOf<Note?>(null) }
    var tagNote by remember { mutableStateOf<Note?>(null) }
    var lockNote by remember { mutableStateOf<Note?>(null) }
    val tags = remember(model.notes) { model.notes.flatMap { it.tags }.distinct().sorted() }
    val visible = remember(model.notes, search, archived, tag) { visibleNotes(model.notes, search, archived, tag) }
    val ready = !model.busy && !model.syncing
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    fun leaveSearch() { focusManager.clearFocus(); keyboard?.hide() }
    fun open(note: Note?) { leaveSearch(); onOpen(note) }
    fun newCanvas() { leaveSearch(); onCanvas() }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(colors.surface)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp).heightIn(min = 54.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (archived) "Archive" else "Notes", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text(buildString {
                    append("${visible.size} ${if (visible.size == 1) "note" else "notes"}")
                    if (tag.isNotEmpty()) append(" · $tag")
                }, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            WorkspaceIconButton("gear", "Settings", enabled = ready) { leaveSearch(); onSettings() }
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicTextField(search, { search = it }, modifier = Modifier.weight(1f).semantics { contentDescription = "Search notes" }, singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary), decorationBox = { inner ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .background(colors.surfaceContainerHigh, RoundedCornerShape(16.dp)).padding(start = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ToolGlyph("search", colors.onSurfaceVariant)
                        Box(Modifier.weight(1f)) {
                            if (search.isEmpty()) Text("Search notes", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                            inner()
                        }
                        if (search.isNotEmpty()) WorkspaceIconButton("close", "Clear search") { search = "" }
                        else Spacer(Modifier.width(12.dp))
                    }
                })
            Box {
                WorkspaceIconButton("settings", if (tag.isNotEmpty() || archived) "Filters active" else "Filter notes",
                    active = tag.isNotEmpty() || archived) { leaveSearch(); filters = true }
                DropdownMenu(expanded = filters, onDismissRequest = { filters = false }, modifier = Modifier.heightIn(max = 440.dp)) {
                    DropdownMenuItem(text = { Text("All notes") }, leadingIcon = { ToolGlyph("note", colors.onSurfaceVariant) },
                        trailingIcon = { if (!archived) ToolGlyph("check", colors.primary) },
                        onClick = { archived = false; filters = false })
                    DropdownMenuItem(text = { Text("Archive") }, leadingIcon = { ToolGlyph("archive", colors.onSurfaceVariant) },
                        trailingIcon = { if (archived) ToolGlyph("check", colors.primary) },
                        onClick = { archived = true; filters = false })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("All tags") }, leadingIcon = { ToolGlyph("tag", colors.onSurfaceVariant) },
                        trailingIcon = { if (tag.isEmpty()) ToolGlyph("check", colors.primary) },
                        onClick = { tag = ""; filters = false })
                    tags.forEach { value ->
                        DropdownMenuItem(text = { Text(value, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = { if (tag == value) ToolGlyph("check", colors.primary) },
                            onClick = { tag = value; filters = false })
                    }
                    if (archived || tag.isNotEmpty()) {
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Clear filters") }, onClick = { archived = false; tag = ""; filters = false })
                    }
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            PullToRefreshBox(isRefreshing = model.busy, onRefresh = model::refresh, modifier = Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
                    if (visible.isEmpty()) item {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 36.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ToolGlyph(if (archived) "archive" else "note", colors.onSurfaceVariant)
                            Text(if (archived) "No archived notes" else if (search.isNotEmpty() || tag.isNotEmpty()) "No matching notes" else "No notes yet",
                                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                            if (search.isNotEmpty() || tag.isNotEmpty()) TextButton(onClick = { search = ""; tag = "" }) { Text("Clear search and tag") }
                        }
                    }
                    val groups = listOf("Pinned" to visible.filter { it.pinned }, "Recent" to visible.filterNot { it.pinned })
                    groups.forEach { (label, group) ->
                        if (group.isNotEmpty()) item(key = "group-$label") {
                            Text(label, Modifier.padding(start = 16.dp, top = 12.dp, bottom = 5.dp),
                                style = MaterialTheme.typography.labelMedium, color = colors.primary)
                        }
                        items(group, key = { it.id }) { note ->
                            val selected = model.screen == Screen.EDIT && model.current?.id == note.id
                            val excerpt = remember(note) { noteExcerpt(note) }
                            val date = remember(note.updatedAt) {
                                DateFormat.getDateInstance(DateFormat.SHORT).format(Date(note.updatedAt))
                            }
                            Surface(Modifier.fillMaxWidth().animateItem().combinedClickable(enabled = ready,
                                onClick = { open(note) }, onLongClick = { leaveSearch(); menu = note }),
                                color = if (selected) colors.primaryContainer else colors.surface) {
                                Row(Modifier.fillMaxWidth().heightIn(min = 72.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.width(3.dp).height(52.dp).background(if (selected) colors.primary else Color.Transparent, CircleShape))
                                    Column(Modifier.weight(1f).padding(start = 13.dp, top = 9.dp, bottom = 9.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                            if (note.locked || note.kind == "canvas") ToolGlyph(if (note.locked) "lock" else "pen", colors.primary)
                                            Text(note.title.ifBlank { "Untitled" }, Modifier.weight(1f),
                                                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        if (excerpt.isNotBlank()) Text(excerpt, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(date, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                                            if (note.tags.isNotEmpty()) Text(note.tags.joinToString(" · "), Modifier.weight(1f),
                                                color = colors.primary, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        if (note.localName?.contains("sync-conflict", ignoreCase = true) == true)
                                            Text("Syncthing conflict copy", color = colors.tertiary, style = MaterialTheme.typography.labelSmall)
                                    }
                                    WorkspaceIconButton("more", "Actions for ${note.title.ifBlank { "Untitled" }}", enabled = ready) { leaveSearch(); menu = note }
                                }
                            }
                            HorizontalDivider(Modifier.padding(start = 16.dp), color = colors.outlineVariant.copy(alpha = .65f))
                        }
                    }
                }
            }
            Box(Modifier.align(Alignment.BottomEnd).padding(12.dp)) {
                Button(onClick = { leaveSearch(); creating = true }, enabled = ready,
                    modifier = Modifier.heightIn(min = 52.dp), elevation = ButtonDefaults.buttonElevation(defaultElevation = 5.dp),
                    contentPadding = PaddingValues(horizontal = 18.dp)) {
                    ToolGlyph("plus", LocalContentColor.current)
                    Spacer(Modifier.width(8.dp)); Text("New")
                }
                DropdownMenu(expanded = creating, onDismissRequest = { creating = false }) {
                    DropdownMenuItem(text = { Text("Text note") }, leadingIcon = { ToolGlyph("note", colors.primary) },
                        onClick = { creating = false; open(null) })
                    DropdownMenuItem(text = { Text("Canvas note") }, leadingIcon = { ToolGlyph("pen", colors.primary) },
                        onClick = { creating = false; newCanvas() })
                }
            }
        }
    }
    menu?.let { note ->
        ModalBottomSheet(onDismissRequest = { menu = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(note.title.ifBlank { "Untitled" }, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (model.screen == Screen.EDIT && model.current?.id == note.id && model.dirty) {
                    Text("Save your edits before changing this note.")
                } else {
                    if (!model.isLocal) SheetAction(if (note.locked) "Remove lock" else "Lock note", "lock", Modifier.fillMaxWidth()) { menu = null; lockNote = note }
                    if (note.locked) SheetAction("Unlock & open", "note", Modifier.fillMaxWidth()) { menu = null; open(note) }
                    if (!note.locked) {
                        SheetAction(if (note.pinned) "Unpin" else "Pin to top", "pin", Modifier.fillMaxWidth()) {
                            menu = null; model.updateMetadata(note, pinned = !note.pinned)
                        }
                        SheetAction(if (note.archived) "Restore from archive" else "Archive", "archive", Modifier.fillMaxWidth()) {
                            menu = null; model.updateMetadata(note, archived = !note.archived)
                        }
                        SheetAction("Edit tags", "tag", Modifier.fillMaxWidth()) { menu = null; tagNote = note }
                        SheetAction("Delete", "trash", Modifier.fillMaxWidth(), destructive = true) { menu = null; deleting = note }
                    }
                }
            }
        }
    }
    deleting?.let { note ->
        Confirm("Delete note?", if (model.isLocal) "This permanently deletes the note from the folder." else "This permanently deletes the note from the server.", { deleting = null }) {
            deleting = null; model.deleteNote(note)
        }
    }
    lockNote?.let { note -> PasswordDialog(if (note.locked) "Remove note lock" else "Lock note",
        "Use your account password. The title and tags remain visible; the note body is protected by the server. Previously cached copies may still exist.",
        { lockNote = null }) { password -> lockNote = null; model.changeLock(note, !note.locked, password) } }
    tagNote?.let { note -> TagDialog(note.tags, { tagNote = null }) { values ->
        tagNote = null; model.updateMetadata(note, tags = values)
    } }
}

@Composable
private fun PasswordDialog(title: String, message: String, dismiss: () -> Unit, confirm: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = {
        Column {
            Text(message)
            OutlinedTextField(password, { password = it }, label = { Text("Account password") },
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true)
        }
    }, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = { confirm(password); password = "" }, enabled = password.isNotBlank()) { Text("Confirm") } })
}

@Composable
private fun UnlockNoteDialog(model: NotesModel, note: Note) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val access = remember(activity, context) { BiometricNoteAccess(activity ?: context) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    var enrolled by remember { mutableStateOf(access.hasEnrollment(note.id)) }
    var passwordMode by remember { mutableStateOf(!enrolled || !access.supported()) }
    var password by remember { mutableStateOf("") }
    var enableBiometrics by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var promptActive by remember { mutableStateOf(false) }
    var attempted by remember { mutableStateOf(false) }
    val alive = remember { booleanArrayOf(true) }
    val signal = remember { arrayOfNulls<android.os.CancellationSignal>(1) }

    DisposableEffect(access) {
        alive[0] = true
        onDispose {
            alive[0] = false
            signal[0]?.cancel()
            signal[0] = null
        }
    }

    fun ready() = !model.busy && !model.syncing && !promptActive
    fun hideKeyboard() { focusManager.clearFocus(); keyboard?.hide() }
    fun fallback(reason: String) {
        signal[0] = null
        if (!alive[0]) return
        promptActive = false
        enrolled = access.hasEnrollment(note.id)
        passwordMode = true
        message = reason
    }
    fun startBiometrics() {
        if (!ready()) return
        attempted = true
        if (!access.supported()) { fallback("Biometrics unavailable. Use your account password."); return }
        hideKeyboard()
        promptActive = true
        message = ""
        signal[0] = access.unlock(note.id, { credential ->
            signal[0] = null
            if (alive[0]) {
                promptActive = false
                model.unlock(note, null, deviceKey = credential, onFailure = { e ->
                    if (alive[0]) fallback(e.message ?: "Biometric unlock failed. Use your password.")
                })
            }
        }, ::fallback)
    }
    fun startPassword() {
        if (!ready() || password.isBlank()) return
        val entered = password
        message = ""
        if (enableBiometrics && !enrolled && access.supported()) {
            hideKeyboard()
            promptActive = true
            signal[0] = access.prepareEnrollment(note.id, { pending ->
                signal[0] = null
                if (!alive[0]) access.discardEnrollment(pending)
                else {
                    promptActive = false
                    password = ""
                    model.unlock(note, entered, enrollment = pending, onFailure = { e ->
                        if (alive[0]) fallback(e.message ?: "Could not enable biometric unlock.")
                    })
                }
            }, { reason ->
                if (alive[0]) enableBiometrics = false
                fallback(reason)
            })
        } else {
            password = ""
            model.unlock(note, entered)
        }
    }

    // Show the system prompt automatically for an enrolled note. Password remains
    // an explicit fallback; do not prompt again after the user cancels.
    LaunchedEffect(model.busy, model.syncing) {
        if (!attempted && enrolled && !passwordMode && !model.busy && !model.syncing) {
            kotlinx.coroutines.delay(150)
            if (!attempted && !passwordMode && ready()) startBiometrics()
        }
    }

    AlertDialog(onDismissRequest = { if (ready()) model.cancelUnlock() }, title = { Text("Unlock note") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(note.title.ifBlank { "Untitled" })
                if (enrolled && access.supported()) {
                    Button(onClick = ::startBiometrics, enabled = ready(), modifier = Modifier.fillMaxWidth()) {
                        Text(if (promptActive) "Waiting for biometrics…" else "Unlock with biometrics")
                    }
                    if (!passwordMode) TextButton(onClick = {
                        attempted = true; passwordMode = true; message = ""
                    }, enabled = ready()) { Text("Use password instead") }
                }
                if (passwordMode) {
                    OutlinedTextField(password, { password = it }, label = { Text("Account password") },
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true, enabled = ready(), modifier = Modifier.fillMaxWidth())
                    if (!enrolled && access.supported()) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(enableBiometrics, { enableBiometrics = it }, enabled = ready())
                        Text("Enable biometric unlock on this device")
                    }
                }
                if (promptActive && !enrolled) Text("Confirm your biometric to enable unlock.")
                if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else if (model.error.isNotBlank()) Text(model.error, color = MaterialTheme.colorScheme.error)
                if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }, dismissButton = { TextButton(onClick = model::cancelUnlock, enabled = ready()) { Text("Cancel") } },
        confirmButton = {
            if (passwordMode) TextButton(onClick = ::startPassword, enabled = password.isNotBlank() && ready()) { Text("Unlock") }
        })
}

@Composable
private fun TagDialog(tags: List<String>, dismiss: () -> Unit, save: (List<String>) -> Unit) {
    var input by remember(tags) { mutableStateOf(tags.joinToString(", ")) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Note tags") },
        text = { OutlinedTextField(input, { input = it }, label = { Text("Comma-separated tags") }) },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = { save(input.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()) }) { Text("Save") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Editor(model: NotesModel, onDelete: () -> Unit, onPin: (Note) -> Unit, onBack: () -> Unit,
                   onFocusToggle: (() -> Unit)?, focused: Boolean, onSettings: () -> Unit) {
    var linkPicker by remember { mutableStateOf(false) }
    var tableEditor by remember { mutableStateOf(false) }
    var tags by remember { mutableStateOf(false) }
    var targetLink by remember { mutableStateOf<Note?>(null) }
    var reloadConflict by remember { mutableStateOf(false) }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { it?.let(model::addPhoto) }
    val document = remember(model.body.text) { documentBlocks(model.body.text) }
    val photoIds = remember(document) { document.filterIsInstance<DocumentBlock.Photo>().map { it.id }.distinct() }
    val bitmaps = remember(model.editorGeneration) { mutableStateMapOf<String, android.graphics.Bitmap>() }
    val failedPhotos = remember(model.editorGeneration) { mutableStateMapOf<String, Boolean>() }
    var retryPhoto by remember { mutableIntStateOf(0) }
    var removePhoto by remember { mutableStateOf<DocumentBlock.Photo?>(null) }
    LaunchedEffect(photoIds,retryPhoto) {
        bitmaps.keys.filter { it !in photoIds }.toList().forEach { bitmaps.remove(it) }
        failedPhotos.keys.filter { it !in photoIds }.toList().forEach { failedPhotos.remove(it) }
        for (id in photoIds) if (id !in bitmaps) {
            failedPhotos.remove(id)
            try { bitmaps[id] = model.photo(id) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failedPhotos[id]=true }
        }
    }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val darkPaper = androidx.compose.foundation.isSystemInDarkTheme()
    fun startDrawing(block: DocumentBlock.Drawing? = null) {
        val data = if(block==null) writeCanvas(CanvasDocument(paper=CanvasPaper.fresh(darkPaper)))
            else drawingBlocks(model.body.text).singleOrNull { it.id==block.id && it==block }?.data(model.body.text) ?: return
        if(model.beginDrawing(data,block)) {
            focusManager.clearFocus()
            keyboard?.hide()
        }
    }
    val drawingContent: @Composable (DocumentBlock.Drawing) -> Unit = { block ->
        val data=block.data(model.body.text)
        DrawingCard(data,!model.busy && !model.preview && !model.syncConflict,
            onEdit={startDrawing(block)},onRemove={model.deleteDrawing(block,data)})
    }
    val photoContent: @Composable (DocumentBlock.Photo) -> Unit = { photo ->
        PhotoAttachment(photo,bitmaps[photo.id],failedPhotos[photo.id]==true,!model.busy,
            onRetry={retryPhoto++},onRemove={removePhoto=photo})
    }
    var sourceMode by rememberSaveable { mutableStateOf(false) }
    var blockPicker by remember { mutableStateOf(false) }
    var paragraphMenu by remember { mutableStateOf(false) }
    var noteMenu by remember { mutableStateOf(false) }
    var focusToken by remember { mutableIntStateOf(0) }
    val scroll = rememberScrollState()
    val blockSelected = remember(document,model.body.selection,sourceMode) {
        !sourceMode && document.any {
            when(it) {
                is DocumentBlock.Code -> model.body.selection.start in it.contentStart..it.contentEnd
                is DocumentBlock.Table -> model.body.selection.start in it.start+1 until it.end
                is DocumentBlock.Photo -> model.body.selection.start in it.start+1 until it.end
                is DocumentBlock.Drawing -> model.body.selection.start in it.start+1 until it.end
                is DocumentBlock.Prose -> false
            }
        }
    }
    val canFormat = !model.busy && !model.preview && !blockSelected
    val wordCount = remember(model.body.text) { Regex("\\S+").findAll(drawingSummary(model.body.text)).count() }
    fun focusBody() { focusToken++ }
    fun format(before: String, after: String = "") { model.format(before, after); focusBody() }
    fun paragraph(marker: String) {
        val next = paragraphStyle(model.body, marker)
        if (next.text.length <= 250_000) { model.body = next; focusBody() }
    }
    fun follow(note: Note) {
        if(note.id==model.current?.id) return
        if(model.busy || model.syncing || model.dirty) targetLink=note else model.open(note)
    }
    // If autosave is already underway, navigate only after those edits are safely saved.
    LaunchedEffect(targetLink,model.busy,model.syncing,model.dirty) {
        val target=targetLink
        if(target!=null && !model.busy && !model.syncing && !model.dirty) {
            targetLink=null
            model.open(model.notes.find { it.id==target.id } ?: target)
        }
    }
    val saveStatus = when {
        model.busy -> "Saving…"
        model.syncMessage.isNotBlank() -> model.syncMessage
        model.dirty -> "Unsaved changes"
        model.current == null -> "New draft"
        model.isLocal -> "Saved to folder"
        else -> "Synced"
    }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(colors.surface)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            WorkspaceIconButton("back", "Back to notes", enabled = !model.busy && !model.syncing, onClick = onBack)
            Column(Modifier.weight(1f)) {
                Text(saveStatus, style = MaterialTheme.typography.labelMedium,
                    color = if (model.syncConflict) colors.error else colors.onSurface,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("$wordCount words", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
            TextButton(onClick = { focusManager.clearFocus(); keyboard?.hide(); model.preview = !model.preview },
                enabled = !model.busy, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (model.preview) "Edit" else "Read")
            }
            if (onFocusToggle != null) WorkspaceIconButton(if (focused) "exit" else "expand",
                if (focused) "Show notes" else "Focus editor", active = focused, onClick = onFocusToggle)
            Box {
                WorkspaceIconButton("more", "Note actions", enabled = !model.busy) { noteMenu = true }
                DropdownMenu(expanded = noteMenu, onDismissRequest = { noteMenu = false }) {
                    DropdownMenuItem(text = { Text(if (sourceMode) "Rich editor" else "Markdown source") }, onClick = {
                        noteMenu = false; model.preview = false; sourceMode = !sourceMode
                    })
                    model.current?.let { note ->
                        DropdownMenuItem(text = { Text("Edit tags") }, enabled = !model.dirty && !model.syncing,
                            onClick = { noteMenu = false; tags = true })
                        DropdownMenuItem(text = { Text("Pin to home screen") }, enabled = !note.locked && !model.dirty && !model.syncing,
                            onClick = { noteMenu = false; onPin(note) })
                        DropdownMenuItem(text = { Text("Delete note", color = colors.error) },
                            onClick = { noteMenu = false; onDelete() })
                    }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("Settings") }, enabled = !model.syncing,
                        onClick = { noteMenu = false; onSettings() })
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            BasicTextField(model.title, { if (it.length <= 250) model.title = it }, enabled = !model.busy,
                textStyle = MaterialTheme.typography.headlineSmall.copy(color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold, lineHeight = 32.sp), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth(), decorationBox = { inner ->
                    Box(Modifier.padding(vertical = 3.dp)) {
                        if (model.title.isBlank()) Text("Untitled note", style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        inner()
                    }
                })
            model.current?.takeIf { it.tags.isNotEmpty() }?.let { note ->
                Surface(onClick = { tags = true }, enabled = !model.dirty && !model.busy && !model.syncing,
                    shape = RoundedCornerShape(10.dp), color = colors.surfaceContainerHigh) {
                    Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ToolGlyph("tag", colors.primary)
                        Text(note.tags.joinToString(" · "), style = MaterialTheme.typography.labelMedium,
                            color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (model.syncConflict) {
                Text(model.syncMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = model::saveConflictCopy, enabled = !model.busy) { Text("Save draft as copy") }
                    TextButton(onClick = { reloadConflict = true }, enabled = !model.busy) { Text("Reload note") }
                }
            }
            if (model.preview) {
                val color = MaterialTheme.colorScheme.onSurface.toArgb()
                for (block in document) {
                    if(block is DocumentBlock.Photo) { photoContent(block);continue }
                    if(block is DocumentBlock.Drawing) { drawingContent(block);continue }
                    if(block is DocumentBlock.Table) { TablePreview(PreviewPart.Table(block.data.cells,block.data.widths));continue }
                    if (block is DocumentBlock.Code) {
                        CodePreview(model.body.text.substring(block.contentStart, block.contentEnd), block.language)
                        continue
                    }
                    val markdown = model.body.text.substring(block.start, block.end)
                    if (markdown.isBlank()) continue
                    for (part in remember(markdown) { previewParts(markdown) }) {
                        if (part is PreviewPart.Table) { TablePreview(part); continue }
                        val document = remember(part) { markdownHtml((part as PreviewPart.Markdown).value) }
                        AndroidView(factory = { context -> TextView(context).apply {
                            textSize = 16f
                            setTextIsSelectable(true)
                            setPadding(0, 8, 0, 8)
                        } }, update = { view ->
                            view.setTextColor(color)
                            val rendered = Html.fromHtml(document, Html.FROM_HTML_MODE_COMPACT, { source ->
                                val bitmap = bitmaps[source.removePrefix("/api/photos/").removePrefix("photos/").removeSuffix(".jpg")]
                                bitmap?.let {
                                    BitmapDrawable(view.resources, it).apply {
                                        val width = minOf(view.width.takeIf { w -> w > 0 } ?: (view.resources.displayMetrics.widthPixels / 2), it.width).coerceAtLeast(1)
                                        setBounds(0, 0, width, (width.toLong() * it.height / it.width).toInt())
                                    }
                                }
                            }, null)
                            val styled = SpannableStringBuilder(rendered)
                            for (span in styled.getSpans(0, styled.length, URLSpan::class.java)) {
                                val linked = model.linkedNote(span.url)
                                val start = styled.getSpanStart(span); val end = styled.getSpanEnd(span)
                                styled.removeSpan(span)
                                if (linked != null) styled.setSpan(object : ClickableSpan() {
                                    override fun onClick(widget: View) { follow(linked) }
                                }, start, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                            view.movementMethod = LinkMovementMethod.getInstance()
                            view.text = styled
                        }, modifier = Modifier.fillMaxWidth())
                    }
                }
            } else {
                NoteDocument(model,focusToken,::focusBody,sourceMode,photoContent,drawingContent) { destination ->
                    model.linkedNote(destination)?.let(::follow)
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        Surface(color = colors.surfaceContainer, tonalElevation = 2.dp) {
            Column {
                HorizontalDivider(color = colors.outlineVariant)
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!model.preview) {
                        // The insert and save buttons never scroll away. Only the formatting
                        // strip scrolls in unusually narrow multi-window layouts.
                        WorkspaceIconButton("plus", "Insert into note", enabled = canFormat, active = true) {
                            keyboard?.hide(); blockPicker = true
                        }
                        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { format("**", "**") }, enabled = canFormat,
                                modifier = Modifier.size(48.dp).semantics { contentDescription = "Bold" }) {
                                Text("B", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                            }
                            IconButton(onClick = { format("_", "_") }, enabled = canFormat,
                                modifier = Modifier.size(48.dp).semantics { contentDescription = "Italic" }) {
                                Text("I", fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, style = MaterialTheme.typography.titleMedium)
                            }
                            IconButton(onClick = { format("~~", "~~") }, enabled = canFormat,
                                modifier = Modifier.size(48.dp).semantics { contentDescription = "Strikethrough" }) {
                                Text("S", textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough, style = MaterialTheme.typography.titleMedium)
                            }
                            Box {
                                IconButton(onClick = { paragraphMenu = true }, enabled = canFormat,
                                    modifier = Modifier.size(48.dp).semantics { contentDescription = "Paragraph style" }) {
                                    Text("Aa", style = MaterialTheme.typography.titleMedium)
                                }
                                DropdownMenu(expanded = paragraphMenu, onDismissRequest = { paragraphMenu = false }) {
                                    DropdownMenuItem(text = { Text("Paragraph") }, onClick = { paragraphMenu = false; paragraph("") })
                                    (1..6).forEach { level ->
                                        DropdownMenuItem(text = { Text("Heading $level") }, onClick = {
                                            paragraphMenu = false; paragraph("#".repeat(level) + " ")
                                        })
                                    }
                                    DropdownMenuItem(text = { Text("Bullet list") }, onClick = { paragraphMenu = false; paragraph("- ") })
                                    DropdownMenuItem(text = { Text("Numbered list") }, onClick = { paragraphMenu = false; paragraph("1. ") })
                                    DropdownMenuItem(text = { Text("Quote") }, onClick = { paragraphMenu = false; paragraph("> ") })
                                }
                            }
                        }
                    } else Spacer(Modifier.weight(1f))
                    Button(onClick = model::save, enabled = !model.busy && !model.syncing && !model.syncConflict,
                        modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 16.dp)) { Text("Save") }
                }
            }
        }
    }
    if(model.drawingSession!=null) InlineDrawingDialog(model)
    if (blockPicker) ModalBottomSheet(onDismissRequest = { blockPicker = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Insert into note", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 4.dp))
            fun insert(value: String) { blockPicker = false; model.insertMarkdown(value); focusBody() }
            val actions: List<Triple<String, String, () -> Unit>> = listOf(
                Triple("Task list", "task", { blockPicker = false; format("- [ ] ") }),
                Triple("Table", "grid", { blockPicker = false; tableEditor = true }),
                Triple("Photo", "photo", { blockPicker = false; photoPicker.launch("image/*") }),
                Triple("Handwriting & drawing", "pen", { blockPicker = false; sourceMode = false; startDrawing() }),
                Triple("Bullet list", "list", { blockPicker = false; format("- ") }),
                Triple("Numbered list", "number", { blockPicker = false; format("1. ") }),
                Triple("Code block", "code", { blockPicker = false; val next = insertCodeBlock(model.body); if (next.text.length <= 250_000) { model.body = next; sourceMode = false; focusBody() } }),
                Triple("Inline code", "code", { blockPicker = false; format("`", "`") }),
                Triple("Quote", "quote", { blockPicker = false; format("> ") }),
                Triple("Divider", "divider", { insert("\n\n---\n\n") }),
                Triple("Link to note", "link", { blockPicker = false; linkPicker = true }),
                Triple("Web link", "link", { blockPicker = false; format("[", "](https://)") })
            )
            BoxWithConstraints {
                val columns = if (maxWidth >= 320.dp) 2 else 1
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    actions.chunked(columns).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { (label, icon, action) -> SheetAction(label, icon, Modifier.weight(1f), onClick = action) }
                        }
                    }
                }
            }
        }
    }
    if (linkPicker) AlertDialog(onDismissRequest = { linkPicker = false }, title = { Text("Link to a note") },
        text = {
            LazyColumn(Modifier.heightIn(max = 340.dp)) {
                items(model.notes.filter { it.id != model.current?.id }, key = { it.id }) { note ->
                    TextButton(onClick = {
                        val label = note.title.ifBlank { "Untitled" }.replace(Regex("[\\[\\]\\r\\n]"), " ")
                        model.insertMarkdown("[$label](${model.noteLink(note)})"); linkPicker = false; focusBody()
                    }) { Text(note.title.ifBlank { "Untitled" }) }
                }
            }
        }, confirmButton = { TextButton(onClick = { linkPicker = false }) { Text("Cancel") } })
    if (tableEditor) MarkdownTableDialog(model.body, { tableEditor = false }) { model.body = it; tableEditor = false; focusBody() }
    if (tags) model.current?.let { note -> TagDialog(note.tags, { tags = false }) {
        tags = false; model.updateMetadata(note, tags = it)
    } }
    if (reloadConflict) Confirm("Reload server note?", "This discards the unsynced local draft.", { reloadConflict = false }) {
        reloadConflict = false; model.discardConflict()
    }
    removePhoto?.let { photo ->
        Confirm("Remove photo?", "Remove this photo from the note?", {removePhoto=null}) {
            removePhoto=null
            if(model.removePhoto(photo)) focusBody()
        }
    }
    targetLink?.let { note ->
        if(model.dirty && !model.busy && !model.syncing) {
            AlertDialog(onDismissRequest={targetLink=null}, title={Text("Open linked note?")},
                text={Text(if(model.syncConflict) "Resolve the current sync conflict before opening another note."
                    else "Save your changes before opening ${note.title.ifBlank { "Untitled" }}.")},
                dismissButton={TextButton(onClick={targetLink=null}) { Text("Cancel") }},
                confirmButton={TextButton(onClick={targetLink=null;model.saveAndOpen(note)},enabled=!model.syncConflict) {Text("Save & open")}})
        }
    }
}

@Composable
private fun NotesSettings(model: NotesModel, onLogout: () -> Unit, onChangeStorage: () -> Unit) {
    val context = LocalContext.current
    var backupPassword by remember { mutableStateOf<String?>(null) }
    var confirmBackup by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let { model.exportBackup(it, backupPassword) }; backupPassword = null
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(model::restoreBackup) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        // Retain the user's preference; the system permission can be enabled later.
        model.updateQuickNotePreference(true)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Quick access", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Quick note notification", style = MaterialTheme.typography.titleMedium)
                Text("Keep a notification in the shade. Tap it to start a new note.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = model.quickNoteEnabled, onCheckedChange = { enabled ->
                if (enabled && Build.VERSION.SDK_INT >= 33 && !QuickNote.permissionGranted(context)) {
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else model.updateQuickNotePreference(enabled)
            })
        }
        if (model.quickNoteEnabled && !model.notificationAllowed) {
            Text("Notifications are blocked by Android. Allow LYD Notes notifications in system settings.",
                color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }) { Text("Open notification settings") }
        }
        HorizontalDivider()
        Text("Home-screen widgets", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("Open a saved note and choose Pin to home screen, or add LYD Note from your launcher's widget picker.")
        Text("Widgets show note text on your home screen. Avoid pinning sensitive information.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        ReminderPanel()
        HorizontalDivider()
        Text("Backup & restore", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("Export all notes, including archived notes. Backups contain private note text. Restore adds missing notes and never overwrites existing notes.")
        OutlinedButton(onClick = {
            if (model.notes.any { it.locked }) confirmBackup = true else export.launch("lyd-notes-backup.json")
        }, enabled = !model.busy) { Text("Export backup") }
        OutlinedButton(onClick = { restore.launch(arrayOf("application/json", "text/plain")) }, enabled = !model.busy) { Text("Restore backup") }
        HorizontalDivider()
        Text(if (model.isLocal) "Local folder" else "Account", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        if (model.isLocal) {
            Text(model.localFolder?.let { android.net.Uri.parse(it).lastPathSegment }.orEmpty())
            Text("Files are saved directly as plaintext Markdown. Your folder sync app handles transfer. A fresh backup can be restored in server mode to switch storage; protected notes require server mode.")
        } else {
            Text(model.user?.username.orEmpty(), style = MaterialTheme.typography.titleMedium)
            Text(model.address, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("To move your notes to a local folder, export a backup, change storage, and restore the backup.")
        }
        OutlinedButton(onClick = onChangeStorage, enabled = !model.busy) { Text("Change storage") }
        if (!model.isLocal) OutlinedButton(onClick = onLogout, enabled = !model.busy) { Text("Sign out") }
    }
    if (confirmBackup) PasswordDialog("Export locked notes?", "The resulting JSON includes private notes in plaintext. Store it securely.",
        { confirmBackup = false }) { password ->
        backupPassword = password; confirmBackup = false; export.launch("lyd-notes-backup.json")
    }
}

internal fun markdownHtml(markdown: String): String {
    val extensions = listOf(StrikethroughExtension.create(), TablesExtension.create())
    val parser = Parser.builder().extensions(extensions).build()
    val renderer = HtmlRenderer.builder().extensions(extensions).escapeHtml(true).sanitizeUrls(true).build()
    val tasks = markdown.replace(Regex("(?m)^- \\[ \\] "), "- ☐ ").replace(Regex("(?mi)^- \\[x\\] "), "- ☑ ")
    return renderer.render(parser.parse(tasks))
}
