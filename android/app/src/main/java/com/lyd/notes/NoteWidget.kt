package com.lyd.notes

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Html
import android.view.View
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.json.JSONArray
import java.util.UUID

internal data class WidgetSnapshot(
    val id: String, val title: String, val excerpt: String, val missing: Boolean = false,
    val version: Int = 0, val structure: String = "", val tasks: List<ChecklistTask> = emptyList(),
    val taskCount: Int = tasks.size
) {
    fun json() = JSONObject().put("id", id).put("title", title).put("excerpt", excerpt)
        .put("missing", missing).put("version", version).put("structure", structure).put("taskCount", taskCount)
        .put("tasks", JSONArray().apply {
            tasks.forEach { task ->
                put(JSONObject().put("line", task.line).put("label", task.label).put("checked", task.checked))
            }
        })
    companion object {
        private const val MAX_TASKS = 100
        private const val MAX_LABEL = 200
        fun from(note: Note): WidgetSnapshot {
            if (note.locked) return WidgetSnapshot(note.id, note.title, "Locked note · Open in LYD Notes", version = note.version)
            if (note.kind == "canvas") return WidgetSnapshot(note.id, note.title, "Canvas drawing · Open in LYD Notes", version = note.version)
            val parsed = Checklist.parse(note.body)
            return WidgetSnapshot(note.id, note.title, drawingSummary(note.body).take(1800), false, note.version,
                parsed.structure, parsed.tasks.take(MAX_TASKS).map { it.copy(label = it.label.take(MAX_LABEL)) }, parsed.tasks.size)
        }
        fun parse(value: JSONObject): WidgetSnapshot {
            val tasks = value.optJSONArray("tasks") ?: JSONArray()
            return WidgetSnapshot(value.getString("id"), value.optString("title"), value.optString("excerpt"),
                value.optBoolean("missing"), value.optInt("version"), value.optString("structure"),
                List(tasks.length()) { i -> tasks.getJSONObject(i).let {
                    ChecklistTask(it.getInt("line"), it.getString("label"), it.getBoolean("checked"))
                } }, value.optInt("taskCount", tasks.length()))
        }
    }
}

internal data class PendingCheck(
    val id: String, val noteId: String, val structure: String, val line: Int,
    val checked: Boolean, val order: Long
) {
    fun json() = JSONObject().put("id", id).put("noteId", noteId).put("structure", structure)
        .put("line", line).put("checked", checked).put("order", order)
    companion object {
        fun parse(value: JSONObject) = PendingCheck(value.getString("id"), value.getString("noteId"),
            value.getString("structure"), value.getInt("line"), value.getBoolean("checked"), value.getLong("order"))
    }
}

// The launcher displays a snapshot, not a copy of the whole notes database.
// Encrypted data is bound to the current device session; a different account
// or server cannot decrypt it. Logout also explicitly clears and redraws widgets.
internal class WidgetStore(private val context: Context) {
    private val session = SessionStore(context)
    private val prefs = context.getSharedPreferences("note_widgets", Context.MODE_PRIVATE)
    fun scope(): String? = session.storageScope()?.let { "widget:$it" }
    fun scopeSignature(): String? = scope()?.let(::sha256)
    private fun write(key: String, value: JSONObject, expectedScope: String): Boolean = runCatching {
        if (scope() != expectedScope) return@runCatching false
        prefs.edit().putString(key, session.seal(value.toString(), "$expectedScope:$key")).commit()
    }.getOrDefault(false)
    private fun read(key: String, scope: String): JSONObject? = runCatching {
        val value = prefs.getString(key, null) ?: return@runCatching null
        JSONObject(session.open(value, "$scope:$key"))
    }.getOrNull()
    fun snapshot(id: Int): WidgetSnapshot? {
        val scope = scope() ?: return null
        return read("widget:$id", scope)?.let { runCatching { WidgetSnapshot.parse(it) }.getOrNull() }
    }
    fun assign(id: Int, note: WidgetSnapshot, scope: String): Boolean =
        write("widget:$id", note.json(), scope)
    fun remove(id: Int) { prefs.edit().remove("widget:$id").apply() }
    fun clear() { prefs.edit().clear().apply(); NoteWidgetProvider.renderAll(context) }

    companion object { private val pendingLock = Any() }

    fun pending(noteId: String): List<PendingCheck> = synchronized(pendingLock) {
        val scope = scope() ?: return@synchronized emptyList()
        prefs.all.keys.filter { it.startsWith("check:") }.mapNotNull { key ->
            read(key, scope)?.let { runCatching { PendingCheck.parse(it) }.getOrNull() }
        }.filter { it.noteId == noteId }.sortedBy { it.order }
    }
    fun pendingAction(id: String, signature: String): PendingCheck? = synchronized(pendingLock) {
        val scope = scope() ?: return@synchronized null
        if (sha256(scope) != signature) return@synchronized null
        read("check:$id", scope)?.let { runCatching { PendingCheck.parse(it) }.getOrNull() }
    }
    fun queue(snapshot: WidgetSnapshot, line: Int): Pair<PendingCheck, String>? = synchronized(pendingLock) {
        val scope = scope() ?: return@synchronized null
        val task = snapshot.tasks.find { it.line == line } ?: return@synchronized null
        val current = pending(snapshot.id).lastOrNull { it.structure == snapshot.structure && it.line == line }?.checked
            ?: task.checked
        val order = prefs.getLong("check_order", 0) + 1
        val action = PendingCheck(UUID.randomUUID().toString(), snapshot.id, snapshot.structure, line, !current, order)
        if (!write("check:${action.id}", action.json(), scope)) return@synchronized null
        prefs.edit().putLong("check_order", order).remove("check_message:${snapshot.id}").apply()
        action to sha256(scope)
    }
    fun complete(action: PendingCheck, signature: String, message: String? = null): Unit = synchronized(pendingLock) {
        val scope = scope() ?: return@synchronized
        if (sha256(scope) != signature) return@synchronized
        prefs.edit().remove("check:${action.id}").apply()
        if (message != null) write("check_message:${action.noteId}", JSONObject().put("text", message), scope)
        Unit
    }
    fun message(noteId: String): String? {
        val scope = scope() ?: return null
        return read("check_message:$noteId", scope)?.optString("text")?.takeIf { it.isNotEmpty() }
    }
    fun visibleTasks(snapshot: WidgetSnapshot): List<ChecklistTask> {
        val overrides = pending(snapshot.id).filter { it.structure == snapshot.structure }.associateBy { it.line }
        return snapshot.tasks.map { item -> item.copy(checked = overrides[item.line]?.checked ?: item.checked) }
    }

    fun beginPin(note: Note): String? {
        if (note.locked) return null
        val scope = scope() ?: return null
        val nonce = UUID.randomUUID().toString()
        // Remove abandoned pin requests before storing another one.
        for (key in prefs.all.keys.filter { it.startsWith("pin:") }) {
            val pending = read(key, scope)
            if (pending == null || pending.optLong("expires") < System.currentTimeMillis()) {
                prefs.edit().remove(key).apply()
            }
        }
        val value = WidgetSnapshot.from(note).json().put("expires", System.currentTimeMillis() + 10 * 60 * 1000)
        return nonce.takeIf { write("pin:$it", value, scope) }
    }
    fun removePin(nonce: String) { prefs.edit().remove("pin:$nonce").apply() }
    fun consumePin(nonce: String, widgetId: Int): Boolean {
        val scope = scope() ?: return false
        val value = read("pin:$nonce", scope)
        removePin(nonce)
        if (value == null || value.optLong("expires") < System.currentTimeMillis()) return false
        return runCatching { assign(widgetId, WidgetSnapshot.parse(value), scope) }.getOrDefault(false)
    }

    fun sync(notes: List<Note>) {
        val scope = scope() ?: return
        val indexed = notes.associateBy { it.id }
        for (id in NoteWidgetProvider.ids(context)) {
            val existing = snapshot(id) ?: continue
            val updated = indexed[existing.id]?.let { WidgetSnapshot.from(it) }
                ?: WidgetSnapshot(existing.id, "", "", missing = true)
            if (updated.missing || session.localFolder != null || updated.version >= existing.version) assign(id, updated, scope)
            NoteWidgetProvider.render(context, id)
        }
    }
    fun update(note: Note) {
        val scope = scope() ?: return
        for (id in NoteWidgetProvider.ids(context)) {
            val existing = snapshot(id)
            if (existing?.id == note.id && (session.localFolder != null || note.version >= existing.version)) {
                assign(id, WidgetSnapshot.from(note), scope)
                NoteWidgetProvider.render(context, id)
            }
        }
    }
    fun deleted(noteId: String) {
        val scope = scope() ?: return
        for (id in NoteWidgetProvider.ids(context)) {
            if (snapshot(id)?.id == noteId) {
                assign(id, WidgetSnapshot(noteId, "", "", true), scope)
                NoteWidgetProvider.render(context, id)
            }
        }
    }
}

class NoteWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { render(context, it) }
    }
    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val store = WidgetStore(context)
        appWidgetIds.forEach(store::remove)
    }
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        render(context, appWidgetId)
    }

    companion object {
        internal fun component(context: Context) = ComponentName(context, NoteWidgetProvider::class.java)
        internal fun ids(context: Context): IntArray = AppWidgetManager.getInstance(context).getAppWidgetIds(component(context))
        internal fun owns(context: Context, widgetId: Int): Boolean =
            widgetId != AppWidgetManager.INVALID_APPWIDGET_ID &&
                AppWidgetManager.getInstance(context).getAppWidgetInfo(widgetId)?.provider == component(context)

        internal fun renderAll(context: Context) { ids(context).forEach { render(context, it) } }
        internal fun renderNote(context: Context, noteId: String) {
            val store = WidgetStore(context)
            ids(context).filter { store.snapshot(it)?.id == noteId }.forEach { render(context, it) }
        }
        internal fun render(context: Context, id: Int) {
            val snapshot = WidgetStore(context).snapshot(id)
            val valid = snapshot != null && !snapshot.missing
            val title = if (valid) snapshot!!.title.ifBlank { "Untitled note" } else "LYD Notes"
            val content: CharSequence = when {
                valid -> Html.fromHtml(markdownHtml(snapshot!!.excerpt), Html.FROM_HTML_MODE_COMPACT).toString().trim().ifBlank { "Empty note" }
                snapshot?.missing == true -> "This note was deleted. Reconfigure the widget to select another note."
                SessionStore(context).storageScope() == null -> "Sign in to LYD Notes to select a note."
                else -> "Reconfigure this widget to select a note."
            }
            val views = RemoteViews(context.packageName, R.layout.note_widget).apply {
                setTextViewText(R.id.widget_title, title)
                setTextViewText(R.id.widget_body, content)
                val store = WidgetStore(context)
                val active = snapshot?.takeUnless { it.missing }
                val checklist = active?.takeIf { it.tasks.isNotEmpty() }
                setViewVisibility(R.id.widget_body, if (checklist != null) View.GONE else View.VISIBLE)
                setViewVisibility(R.id.widget_checklist, if (checklist != null) View.VISIBLE else View.GONE)
                val pending = active?.let { store.pending(it.id).size } ?: 0
                val message = active?.let { store.message(it.id) }
                val footer = when {
                    pending > 0 -> "Pending sync · $pending"
                    message != null -> message
                    checklist != null && checklist.taskCount > checklist.tasks.size -> "${checklist.tasks.size} of ${checklist.taskCount} tasks · tap title"
                    checklist != null -> "Tap a task to check it · tap title to open"
                    active != null -> "LYD Notes · Tap to open"
                    else -> "LYD Notes"
                }
                setTextViewText(R.id.widget_footer, footer)
                if (checklist != null) ChecklistViews.bind(context, this, id, checklist, store.visibleTasks(checklist))
                val intent = if (valid) Intent(context, MainActivity::class.java).apply {
                    action = ACTION_OPEN_NOTE
                    data = Uri.parse("lyd-notes://widget/$id")
                    putExtra(EXTRA_NOTE_ID, snapshot!!.id)
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                } else if (SessionStore(context).storageScope() != null) Intent(context, NoteWidgetConfigureActivity::class.java).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_CONFIGURE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    data = Uri.parse("lyd-notes://configure/$id")
                } else Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                val open = PendingIntent.getActivity(context, id, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                setOnClickPendingIntent(R.id.widget_root, open)
                setOnClickPendingIntent(R.id.widget_title, open)
                setOnClickPendingIntent(R.id.widget_footer, open)
            }
            runCatching {
                val manager = AppWidgetManager.getInstance(context)
                manager.updateAppWidget(id, views)
                if (Build.VERSION.SDK_INT < 31) manager.notifyAppWidgetViewDataChanged(id, R.id.widget_checklist)
            }
        }

        internal fun pin(activity: Activity, note: Note): Boolean {
            val manager = AppWidgetManager.getInstance(activity)
            if (!manager.isRequestPinAppWidgetSupported) return false
            val store = WidgetStore(activity)
            val nonce = store.beginPin(note) ?: return false
            val resultIntent = Intent(activity, NoteWidgetPinReceiver::class.java).apply {
                data = Uri.parse("lyd-notes://pin/$nonce")
                putExtra("nonce", nonce)
            }
            // The launcher supplies EXTRA_APPWIDGET_ID; this explicit, one-shot
            // PendingIntent intentionally permits that system fill-in extra.
            val flags = PendingIntent.FLAG_ONE_SHOT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val callback = PendingIntent.getBroadcast(activity, 0, resultIntent, flags)
            val ok = runCatching { manager.requestPinAppWidget(component(activity), null, callback) }.getOrDefault(false)
            if (!ok) { callback.cancel(); store.removePin(nonce) }
            return ok
        }
    }
}

class NoteWidgetPinReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val nonce = intent.getStringExtra("nonce") ?: return
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (NoteWidgetProvider.owns(context, id) && WidgetStore(context).consumePin(nonce, id)) {
            NoteWidgetProvider.render(context, id)
        }
    }
}

class NoteWidgetConfigureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        if (!NoteWidgetProvider.owns(this, id)) { finish(); return }
        enableEdgeToEdge()
        val session = SessionStore(this)
        val store = WidgetStore(this)
        val scope = store.scope()
        val connected = session.storageScope() != null
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                var notes by remember { mutableStateOf<List<Note>>(emptyList()) }
                var error by remember { mutableStateOf("") }
                var loading by remember { mutableStateOf(true) }
                var search by remember { mutableStateOf("") }
                var attempt by remember { mutableIntStateOf(0) }
                LaunchedEffect(attempt) {
                    loading = true; error = ""
                    try {
                        if (scope == null || !connected || store.scope() != scope) error = "Set up LYD Notes before selecting a note."
                        else notes = sourceFor(this@NoteWidgetConfigureActivity)?.notes() ?: emptyList()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = e.message ?: "Could not load notes." }
                    finally { loading = false }
                }
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Select a note", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        Text("This note will be visible on your home screen.")
                        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else if (error.isNotBlank()) {
                            Text(error, color = MaterialTheme.colorScheme.error)
                            if (connected) Button(onClick = { attempt++ }) { Text("Retry") }
                            else Button(onClick = { startActivity(Intent(this@NoteWidgetConfigureActivity, MainActivity::class.java)); finish() }) {
                                Text("Open LYD Notes")
                            }
                        } else {
                            OutlinedTextField(search, { search = it }, label = { Text("Search notes") },
                                modifier = Modifier.fillMaxWidth(), singleLine = true)
                            val visible = notes.filter { !it.locked && it.kind == "text" && (it.title.contains(search, true) || it.body.contains(search, true)) }
                            if (visible.isEmpty()) Text("No matching saved notes.")
                            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(visible, key = { it.id }) { note ->
                                    Card(Modifier.fillMaxWidth().clickable {
                                        if (scope != null && store.assign(id, WidgetSnapshot.from(note), scope)) {
                                            NoteWidgetProvider.render(this@NoteWidgetConfigureActivity, id)
                                            setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                                            finish()
                                        } else error = "The account changed. Open LYD Notes and try again."
                                    }) {
                                        Column(Modifier.padding(14.dp)) {
                                            Text(note.title.ifBlank { "Untitled note" }, fontWeight = FontWeight.SemiBold)
                                            Text(note.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                        TextButton(onClick = { finish() }) { Text("Cancel") }
                    }
                }
            }
        }
    }
}
