package com.lyd.notes

import android.Manifest
import android.app.AlarmManager
import android.app.DatePickerDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.TimePickerDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.UUID

internal data class Reminder(val id: String, val title: String, val next: Long, val repeat: String,
    val lastFired: Long = 0L, val completed: Boolean = false) {
    fun json() = JSONObject().put("id", id).put("title", title).put("next", next)
        .put("repeat", repeat).put("lastFired", lastFired).put("completed", completed)
}

internal class ReminderStore(private val context: Context) {
    private val session = SessionStore(context)
    private val prefs = context.getSharedPreferences("reminders", Context.MODE_PRIVATE)
    private val alarm = context.getSystemService(AlarmManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private fun scope() = session.token()?.let { "reminders:${session.address}:$it" }
    fun all(): List<Reminder> = runCatching {
        val scope = scope() ?: return emptyList()
        val blob = prefs.getString("records", null) ?: return emptyList()
        val array = JSONArray(session.open(blob, scope))
        List(array.length()) { index ->
            val r = array.getJSONObject(index)
            Reminder(r.getString("id"),r.getString("title"),r.getLong("next"),r.getString("repeat"),
                r.optLong("lastFired"),r.optBoolean("completed"))
        }
    }.getOrDefault(emptyList())
    private fun write(values: List<Reminder>) {
        val scope = scope() ?: return
        val array = JSONArray().apply { values.forEach { put(it.json()) } }
        prefs.edit().putString("records", session.seal(array.toString(),scope)).commit()
    }
    private fun intent(id: String, action: String) = PendingIntent.getBroadcast(context, 0,
        Intent(context, ReminderReceiver::class.java).setAction(action).setData(Uri.parse("lyd-reminder://$action/$id"))
            .putExtra("id", id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    private fun schedule(value: Reminder) {
        if (value.next > 0) alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,
            value.next.coerceAtLeast(System.currentTimeMillis() + 500), intent(value.id, "fire"))
    }
    fun add(title: String, next: Long, repeat: String) {
        val value = Reminder(UUID.randomUUID().toString(), title.trim(), next, repeat)
        write(all() + value); schedule(value)
    }
    fun remove(id: String) {
        write(all().filterNot { it.id == id })
        alarm.cancel(intent(id, "fire")); notifications.cancel(id, 1)
    }
    fun complete(id: String) {
        val value = all().find { it.id == id } ?: return
        val updated = if (value.lastFired == 0L && value.repeat == "none") value.copy(next = 0, completed = true)
            else value.copy(completed = true)
        write(all().map { if (it.id == id) updated else it })
        if (updated.next == 0L) alarm.cancel(intent(id, "fire"))
        notifications.cancel(id, 1)
    }
    fun clear() {
        all().forEach { alarm.cancel(intent(it.id, "fire")); notifications.cancel(it.id, 1) }
        prefs.edit().clear().commit()
    }
    fun restore() { all().forEach(::schedule) }
    fun fire(id: String) {
        val value = all().find { it.id == id } ?: return
        if (value.next == 0L) return
        val occurrence = value.next
        val next = if (value.repeat == "none") 0L else {
            val calendar = Calendar.getInstance().apply { timeInMillis = occurrence }
            val step = if (value.repeat == "weekly") 7 else 1
            do { calendar.add(Calendar.DAY_OF_YEAR, step) } while (calendar.timeInMillis <= System.currentTimeMillis())
            calendar.timeInMillis
        }
        val updated = value.copy(next = next, lastFired = occurrence, completed = false)
        write(all().map { if (it.id == id) updated else it }); schedule(updated)
        if (!QuickNote.permissionGranted(context)) return
        notifications.createNotificationChannel(NotificationChannel("reminders", "Note reminders", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 527, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val message = Notification.Builder(context, "reminders").setSmallIcon(R.drawable.ic_quick_note)
            .setContentTitle(value.title).setContentText("LYD Notes reminder")
            .setContentIntent(open).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(Notification.Action.Builder(null, "Mark complete", intent(id, "complete")).build()).build()
        try { notifications.notify(id, 1, message) } catch (_: SecurityException) {}
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        val store = ReminderStore(context)
        when (intent.action) { "fire" -> store.fire(id); "complete" -> store.complete(id) }
    }
}

@Composable
internal fun ReminderPanel() {
    val context = LocalContext.current
    val store = remember { ReminderStore(context) }
    var reminders by remember { mutableStateOf(store.all()) }
    var adding by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    // Refresh after a completion action performed from the notification.
    LaunchedEffect(Unit) {
        while (true) { reminders = store.all(); kotlinx.coroutines.delay(1500) }
    }
    Text("Reminders", style = MaterialTheme.typography.titleLarge)
    Text("Reminders are scheduled on this device. Android may delay notifications; they are not a medical alarm.")
    if (!QuickNote.permissionGranted(context)) TextButton(onClick = { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow notifications") }
    Button(onClick = { adding = true }) { Text("+ Reminder") }
    reminders.forEach { reminder ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text(reminder.title, style = MaterialTheme.typography.titleMedium)
                Text(if (reminder.next > 0) "Next: " + DateFormat.getDateTimeInstance().format(Date(reminder.next)) else "No upcoming occurrence")
                Text(when (reminder.repeat) { "daily" -> "Daily"; "weekly" -> "Weekly"; else -> "Once" } +
                    if (reminder.completed) " · Completed" else "")
                Row {
                    TextButton(onClick = { store.complete(reminder.id); reminders = store.all() }, enabled = !reminder.completed) { Text("Mark complete") }
                    TextButton(onClick = { store.remove(reminder.id); reminders = store.all() }) { Text("Delete") }
                }
            }
        }
    }
    if (adding) {
        var title by remember { mutableStateOf("") }
        var due by remember { mutableLongStateOf(System.currentTimeMillis() + 3_600_000L) }
        var repeat by remember { mutableStateOf("none") }
        AlertDialog(onDismissRequest = { adding = false }, title = { Text("New reminder") },
            text = {
                Column {
                    OutlinedTextField(title, { if (it.length <= 150) title = it }, label = { Text("Reminder") }, singleLine = true)
                    TextButton(onClick = {
                        val cal = Calendar.getInstance().apply { timeInMillis = due }
                        DatePickerDialog(context, { _, y, m, d -> cal.set(y,m,d); due = cal.timeInMillis },
                            cal.get(Calendar.YEAR),cal.get(Calendar.MONTH),cal.get(Calendar.DAY_OF_MONTH)).show()
                    }) { Text(DateFormat.getDateInstance().format(Date(due))) }
                    TextButton(onClick = {
                        val cal = Calendar.getInstance().apply { timeInMillis = due }
                        TimePickerDialog(context, { _, h, m -> cal.set(Calendar.HOUR_OF_DAY,h);cal.set(Calendar.MINUTE,m);cal.set(Calendar.SECOND,0); due=cal.timeInMillis },
                            cal.get(Calendar.HOUR_OF_DAY),cal.get(Calendar.MINUTE),false).show()
                    }) { Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(due))) }
                    Row {
                        for ((id,label) in listOf("none" to "Once","daily" to "Daily","weekly" to "Weekly")) {
                            FilterChip(selected = repeat == id, onClick = { repeat = id }, label = { Text(label) })
                        }
                    }
                }
            }, dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } },
            confirmButton = { TextButton(onClick = { store.add(title,due,repeat); reminders=store.all(); adding=false },
                enabled = title.isNotBlank() && due > System.currentTimeMillis()) { Text("Add") } })
    }
}
