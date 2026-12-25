package com.lyd.notes

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

internal const val ACTION_NEW_NOTE = "com.lyd.notes.NEW_NOTE"
internal const val ACTION_OPEN_NOTE = "com.lyd.notes.OPEN_NOTE"
internal const val EXTRA_NOTE_ID = "note_id"

internal object QuickNote {
    private const val CHANNEL = "quick_note"
    private const val ID = 101
    private const val PREF = "quick_note_enabled"
    private fun prefs(context: Context) = context.getSharedPreferences("device_settings", Context.MODE_PRIVATE)
    fun enabled(context: Context) = prefs(context).getBoolean(PREF, false)
    fun permissionGranted(context: Context) =
        Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun canPost(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return permissionGranted(context) && manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(PREF, enabled).apply()
        if (enabled) restore(context) else cancel(context)
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(ID)
    }

    fun restore(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!enabled(context) || SessionStore(context).storageScope() == null || !permissionGranted(context)) {
            cancel(context)
            return
        }
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Quick note", NotificationManager.IMPORTANCE_LOW).apply {
            description = "A shortcut to create a note from the notification shade."
            setShowBadge(false)
        })
        if (!canPost(context)) return
        val intent = Intent(context, MainActivity::class.java).apply {
            action = ACTION_NEW_NOTE
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val shortcut = PendingIntent.getActivity(context, ID, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_quick_note)
            .setContentTitle("LYD Notes")
            .setContentText("Tap to write a new note")
            .setContentIntent(shortcut)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()
        // Permission can change between the check and notify.
        try { manager.notify(ID, notification) } catch (_: SecurityException) {}
    }
}

class QuickNoteBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            QuickNote.restore(context)
            ReminderStore(context).restore()
            NoteWidgetProvider.renderAll(context)
        }
    }
}
