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
import java.util.UUID

internal data class WidgetSnapshot(val id: String, val title: String, val excerpt: String, val missing: Boolean = false) {
    fun json() = JSONObject().put("id", id).put("title", title).put("excerpt", excerpt).put("missing", missing)
    companion object {
        fun from(note: Note) = WidgetSnapshot(note.id, note.title, note.body.take(1800))
        fun parse(value: JSONObject) = WidgetSnapshot(value.getString("id"), value.optString("title"),
            value.optString("excerpt"), value.optBoolean("missing"))
    }
}

// The launcher displays a snapshot, not a copy of the whole notes database.
// Encrypted data is bound to the current device session; a different account
// or server cannot decrypt it. Logout also explicitly clears and redraws widgets.
internal class WidgetStore(private val context: Context) {
    private val session = SessionStore(context)
    private val prefs = context.getSharedPreferences("note_widgets", Context.MODE_PRIVATE)
    fun scope(): String? = session.token()?.let { "widget:${session.address}:$it" }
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

    fun beginPin(note: Note): String? {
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
            assign(id, updated, scope)
            NoteWidgetProvider.render(context, id)
        }
    }
    fun update(note: Note) {
        val scope = scope() ?: return
        for (id in NoteWidgetProvider.ids(context)) {
            if (snapshot(id)?.id == note.id) {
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
        internal fun render(context: Context, id: Int) {
            val snapshot = WidgetStore(context).snapshot(id)
            val valid = snapshot != null && !snapshot.missing
            val title = if (valid) snapshot!!.title.ifBlank { "Untitled note" } else "LYD Notes"
            val content: CharSequence = when {
                valid -> Html.fromHtml(markdownHtml(snapshot!!.excerpt), Html.FROM_HTML_MODE_COMPACT).toString().trim().ifBlank { "Empty note" }
                snapshot?.missing == true -> "This note was deleted. Reconfigure the widget to select another note."
                SessionStore(context).token() == null -> "Sign in to LYD Notes to select a note."
                else -> "Reconfigure this widget to select a note."
            }
            val views = RemoteViews(context.packageName, R.layout.note_widget).apply {
                setTextViewText(R.id.widget_title, title)
                setTextViewText(R.id.widget_body, content)
                setTextViewText(R.id.widget_footer, if (valid) "LYD Notes · Tap to open" else "LYD Notes")
                val intent = if (valid) Intent(context, MainActivity::class.java).apply {
                    action = ACTION_OPEN_NOTE
                    data = Uri.parse("lyd-notes://widget/$id")
                    putExtra(EXTRA_NOTE_ID, snapshot!!.id)
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                } else if (SessionStore(context).token() != null) Intent(context, NoteWidgetConfigureActivity::class.java).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_CONFIGURE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    data = Uri.parse("lyd-notes://configure/$id")
                } else Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, id, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            }
            runCatching { AppWidgetManager.getInstance(context).updateAppWidget(id, views) }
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
        val token = session.token()
        val address = session.address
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
                        if (scope == null || token == null || store.scope() != scope) error = "Sign in to LYD Notes before selecting a note."
                        else notes = Api(address, token).notes()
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
                            if (token != null) Button(onClick = { attempt++ }) { Text("Retry") }
                            else Button(onClick = { startActivity(Intent(this@NoteWidgetConfigureActivity, MainActivity::class.java)); finish() }) {
                                Text("Open LYD Notes")
                            }
                        } else {
                            OutlinedTextField(search, { search = it }, label = { Text("Search notes") },
                                modifier = Modifier.fillMaxWidth(), singleLine = true)
                            val visible = notes.filter { it.title.contains(search, true) || it.body.contains(search, true) }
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
