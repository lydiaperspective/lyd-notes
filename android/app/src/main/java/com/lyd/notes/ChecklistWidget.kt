package com.lyd.notes

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import java.util.concurrent.Executor

private const val ACTION_TOGGLE = "com.lyd.notes.WIDGET_TOGGLE_TASK"
private const val EXTRA_LINE = "line"
private const val EXTRA_STRUCTURE = "structure"

internal object ChecklistViews {
    fun bind(context: Context, views: RemoteViews, widgetId: Int, snapshot: WidgetSnapshot, tasks: List<ChecklistTask>) {
        if (Build.VERSION.SDK_INT >= 31) {
            val items = RemoteViews.RemoteCollectionItems.Builder()
                .setHasStableIds(true)
                .setViewTypeCount(1)
            tasks.forEach { task -> items.addItem(task.line.toLong(), row(context, snapshot, task)) }
            views.setRemoteAdapter(R.id.widget_checklist, items.build())
        } else {
            val service = Intent(context, ChecklistWidgetService::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                .setData(Uri.parse("lyd-notes://checklist/$widgetId"))
            @Suppress("DEPRECATION")
            views.setRemoteAdapter(R.id.widget_checklist, service)
        }
        // Collection rows fill in the note/line identity; the receiver validates
        // it against the encrypted current snapshot before scheduling a change.
        val target = Intent(context, ChecklistToggleReceiver::class.java).apply {
            action = ACTION_TOGGLE
            data = Uri.parse("lyd-notes://toggle/$widgetId")
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        views.setPendingIntentTemplate(R.id.widget_checklist, PendingIntent.getBroadcast(context, widgetId, target, flags))
    }

    fun row(context: Context, snapshot: WidgetSnapshot, task: ChecklistTask): RemoteViews =
        RemoteViews(context.packageName, R.layout.note_widget_task).apply {
            setTextViewText(R.id.widget_task_check, if (task.checked) "☑" else "☐")
            setTextViewText(R.id.widget_task_label, task.label)
            setContentDescription(R.id.widget_task_row, "${if (task.checked) "Checked" else "Unchecked"}: ${task.label}. Tap to toggle.")
            setOnClickFillInIntent(R.id.widget_task_row, Intent().apply {
                putExtra(EXTRA_NOTE_ID, snapshot.id)
                putExtra(EXTRA_LINE, task.line)
                putExtra(EXTRA_STRUCTURE, snapshot.structure)
            })
        }
}

// Older launchers use a RemoteViewsService for the same scrollable list.
class ChecklistWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        return object : RemoteViewsFactory {
            private var snapshot: WidgetSnapshot? = null
            private var tasks: List<ChecklistTask> = emptyList()
            override fun onCreate() {}
            override fun onDataSetChanged() {
                val store = WidgetStore(applicationContext)
                snapshot = if (NoteWidgetProvider.owns(applicationContext, id)) store.snapshot(id) else null
                tasks = snapshot?.let { store.visibleTasks(it) }.orEmpty()
            }
            override fun onDestroy() { snapshot = null; tasks = emptyList() }
            override fun getCount() = tasks.size
            override fun getViewAt(position: Int): RemoteViews =
                snapshot?.let { note -> tasks.getOrNull(position)?.let { ChecklistViews.row(applicationContext, note, it) } }
                    ?: RemoteViews(applicationContext.packageName, R.layout.note_widget_task)
            override fun getLoadingView(): RemoteViews? = null
            override fun getViewTypeCount() = 1
            override fun getItemId(position: Int) = tasks.getOrNull(position)?.line?.toLong() ?: position.toLong()
            override fun hasStableIds() = true
        }
    }
}

class ChecklistToggleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TOGGLE) return
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (!NoteWidgetProvider.owns(context, id) || intent.data?.lastPathSegment != id.toString()) return
        val store = WidgetStore(context)
        val snapshot = store.snapshot(id) ?: return
        if (snapshot.missing || snapshot.id != intent.getStringExtra(EXTRA_NOTE_ID) ||
            snapshot.structure.isBlank() || snapshot.structure != intent.getStringExtra(EXTRA_STRUCTURE)) {
            NoteWidgetProvider.render(context, id)
            return
        }
        val (action, signature) = store.queue(snapshot, intent.getIntExtra(EXTRA_LINE, -1)) ?: return
        val pendingResult = goAsync()
        val worker = OneTimeWorkRequestBuilder<ChecklistSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf("action" to action.id, "scope" to signature))
            .build()
        fun failed() {
            store.complete(action, signature, "Could not schedule change · tap to retry")
            NoteWidgetProvider.renderNote(context, action.noteId)
        }
        try {
            // Chaining by account and note keeps rapid taps in the order made.
            val operation = WorkManager.getInstance(context).enqueueUniqueWork(
                "checklist:$signature:${action.noteId}", ExistingWorkPolicy.APPEND_OR_REPLACE, worker)
            NoteWidgetProvider.renderNote(context, action.noteId)
            operation.result.addListener({
                try { operation.result.get() }
                catch (_: Exception) { failed() }
                finally { pendingResult.finish() }
            }, Executor { it.run() })
        } catch (_: Exception) {
            failed()
            pendingResult.finish()
        }
    }
}

class ChecklistSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val signature = inputData.getString("scope") ?: return Result.success()
        val actionId = inputData.getString("action") ?: return Result.success()
        val store = WidgetStore(applicationContext)
        val action = store.pendingAction(actionId, signature) ?: return Result.success()
        val session = SessionStore(applicationContext)
        val address = session.address
        val token = session.token() ?: return Result.success()
        if (sha256("widget:$address:$token") != signature || store.scopeSignature() != signature) return Result.success()
        val api = Api(address, token)
        fun finish(message: String? = null): Result {
            store.complete(action, signature, message)
            NoteWidgetProvider.renderNote(applicationContext, action.noteId)
            return Result.success() // A failed item must not cancel subsequent queued taps.
        }
        fun stillCurrent() = store.scopeSignature() == signature
        try {
            // Re-read the latest content and version. Changes to checkbox marks
            // may merge, but edits to the text or list order require a fresh tap.
            repeat(4) {
                if (!stillCurrent()) return Result.success()
                val note = api.notes().find { it.id == action.noteId }
                if (!stillCurrent()) return Result.success()
                if (note == null) {
                    store.deleted(action.noteId)
                    return finish("Note no longer available")
                }
                val body = Checklist.apply(note.body, action.structure, action.line, action.checked)
                if (body == null) {
                    store.update(note)
                    return finish("List changed · tap task again")
                }
                if (body == note.body) {
                    store.update(note)
                    return finish()
                }
                if (!stillCurrent()) return Result.success()
                try {
                    val saved = api.save(note, note.title, body)
                    if (!stillCurrent()) return Result.success()
                    store.update(saved)
                    return finish()
                } catch (e: ApiException) {
                    if (e.status != 409) throw e
                    // Retry a concurrent note edit using its newer version.
                }
            }
            if (!stillCurrent()) return Result.success()
            return if (runAttemptCount < 5) Result.retry() else finish("Too many edits · tap to retry")
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (!stillCurrent()) return Result.success()
            if (e.status == 401) {
                session.clearToken()
                store.clear()
                QuickNote.cancel(applicationContext)
                return Result.success()
            }
            if (e.status == 404) {
                // Fetch again rather than assuming a deleted note from a stale response.
                return if (runAttemptCount < 5) Result.retry() else finish("Note unavailable · tap title")
            }
            if ((e.status == 429 || e.status >= 500) && runAttemptCount < 5) return Result.retry()
            return finish("Change not saved · tap to retry")
        } catch (e: Exception) {
            if (!stillCurrent()) return Result.success()
            return if (runAttemptCount < 5) Result.retry() else finish("Sync failed · tap to retry")
        }
    }
}
