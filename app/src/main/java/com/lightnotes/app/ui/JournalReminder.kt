package com.lightnotes.app.ui

import android.app.*
import android.content.*
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.lightnotes.app.R
import com.lightnotes.app.core.model.*
import com.lightnotes.app.storage.repository.LocalNoteRepository
import kotlinx.coroutines.*
import java.time.*

class JournalReminder : BroadcastReceiver() {
    companion object {
        private const val CHANNEL = "journal_schedule"
        private const val NOTIFY = "com.lightnotes.cards.JOURNAL_REMINDER"
        private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        private fun prefs(c: Context) = c.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE)
        fun enabled(c: Context, id: String) = prefs(c).getBoolean(id, false)
        fun enable(c: Context, id: String, on: Boolean) {
            if (on) prefs(c).edit().putBoolean(id, true).apply()
            else prefs(c).edit().remove(id).apply()
        }

        internal fun upcoming(days: JournalDays, now: Long, zone: ZoneId): Long? =
            days.asSequence().flatMap { (day, rows) ->
                rows.asSequence().filter { it.doneAt == null && it.time != null }.map {
                    day.atTime(it.time).atZone(zone).toInstant().toEpochMilli()
                }
            }.filter { it > now }.minOrNull()

        private fun alarmIntent(c: Context, id: String) = Intent(c, JournalReminder::class.java)
            .setAction(NOTIFY).setData(Uri.Builder().scheme("solcards").authority("journal").appendPath(id).build())

        fun schedule(c: Context, note: Note, days: JournalDays) {
            val id = note.globalId
            val next = if (enabled(c, id) && !note.isDeleted && !note.isArchived)
                upcoming(days, System.currentTimeMillis(), ZoneId.systemDefault()) else null
            val alarms = c.getSystemService(AlarmManager::class.java)
            val operation = PendingIntent.getBroadcast(c, 0,
                alarmIntent(c, id).putExtra("due", next ?: 0L), FLAGS)
            alarms.cancel(operation)
            if (next != null) {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, operation)
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val c = context.applicationContext
        val ids = if (intent.action == NOTIFY) listOfNotNull(intent.data?.lastPathSegment)
            else prefs(c).all.keys.toList()
        if (ids.isEmpty()) return
        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                for (id in ids) {
                    if (!enabled(c, id) || JournalKind.fromId(id) != JournalKind.MEDS) continue
                    val note = LocalNoteRepository.getInstance(c).getNoteByGlobalId(id) ?: continue
                    if (note.isDeleted || note.isArchived) continue
                    val days = runCatching { JournalFormat.decode(note.content, JournalKind.MEDS) }.getOrNull() ?: continue
                    val due = intent.getLongExtra("due", 0L)
                    val now = System.currentTimeMillis()
                    val zone = ZoneId.systemDefault()
                    if (intent.action == NOTIFY && now - due in 0L..3_600_000L &&
                        upcoming(days, due - 1, zone) == due && NotificationManagerCompat.from(c).areNotificationsEnabled()) {
                        notifyUser(c, id)
                    }
                    schedule(c, note, days)
                }
            } finally {
                result.finish()
            }
        }
    }

    private fun notifyUser(c: Context, id: String) {
        val manager = c.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Ежедневник", NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(c, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setData(alarmIntent(c, id).data)
            .putExtra(NoteEditorActivity.EXTRA_GLOBAL_ID, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val message = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.journal_bell).setContentTitle("SOLCards")
            .setContentText("Проверьте записи в ежедневнике")
            .setContentIntent(PendingIntent.getActivity(c, 0, open, FLAGS))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true).build()
        try {
            manager.notify(id, 1, message)
        } catch (_: SecurityException) {
            // Notification permission can be revoked while the alarm is being delivered.
        }
    }
}
