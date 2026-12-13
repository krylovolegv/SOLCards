package com.lightnotes.app

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.lightnotes.app.backup.BackupService
import com.lightnotes.app.core.model.*
import com.lightnotes.app.ui.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.time.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru-rRU-w360dp-h780dp-normal-port-xhdpi")
class JournalUiTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun all(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()

    private fun sheet() = all(ShadowDialog.getLatestDialog().window!!.decorView)
    private fun screen(a: JournalActivity) = all(a.window.decorView)
    private fun List<View>.caption(text: String) = filterIsInstance<TextView>().first { it.text.toString() == text }
    private fun List<View>.desc(text: String) = first { it.contentDescription == text }
    private fun waitFor(condition: () -> Boolean) {
        repeat(600) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(25)
        }
        error("Activity did not become ready")
    }
    private fun ready(a: JournalActivity) = waitFor { a.model.state.value == JournalViewModel.State.READY }
    private fun journal(kind: JournalKind) = Intent(context, JournalActivity::class.java)
        .putExtra(NoteEditorActivity.EXTRA_GLOBAL_ID, kind.newId()).putExtra("newTitle", kind.title)

    @Test fun createChangeAndReopenWorkout() {
        val intent = Robolectric.buildActivity(MainActivity::class.java).setup().use { page ->
            val activity = page.get()
            activity.findViewById<View>(R.id.fabAddNote).performClick()
            (sheet().caption("Тренировки").parent as View).performClick()
            Shadows.shadowOf(activity).nextStartedActivity
        }
        assertEquals(JournalActivity::class.java.name, intent.component?.className)
        Robolectric.buildActivity(JournalActivity::class.java, intent).setup().use { page ->
            val a = page.get()
            ready(a)
            screen(a).caption("＋  Добавить упражнение").performClick()
            (sheet().caption("Бег").parent as View).performClick()
            (sheet().desc("Количество") as EditText).setText("3,5")
            sheet().caption("Добавить").performClick()
            screen(a).desc("Увеличить Бег").performClick()
            screen(a).desc("Отметить Бег").performClick()
            assertEquals("3,6 км", a.rows.single().summary())
            assertNotNull(a.rows.single().doneAt)
            screen(a).desc("Следующая неделя").performClick()
            assertTrue(a.rows.isEmpty())
            screen(a).caption("Повторить прошлый день").performClick()
            val confirm = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
            confirm.getButton(-1).performClick()
            waitFor { a.rows.isNotEmpty() }
            assertNull(a.rows.single().doneAt)
            ready(a)
        }
        intent.removeExtra("newTitle")
        Robolectric.buildActivity(JournalActivity::class.java, intent).setup().use { page ->
            val a = page.get()
            ready(a)
            assertEquals("3,6 км", a.rows.single().summary())
            assertNotNull(a.rows.single().doneAt)
            assertEquals(2, a.model.days.size)
        }
    }

    @Test fun medicationProgressAndBackup() {
        val intent = journal(JournalKind.MEDS)
        Robolectric.buildActivity(JournalActivity::class.java, intent).setup().use { page ->
            val a = page.get()
            ready(a)
            screen(a).caption("＋  Добавить препарат").performClick()
            (sheet().desc("Название") as EditText).setText("Препарат А")
            (sheet().desc("Количество") as EditText).setText("0,5")
            sheet().caption("табл.").performClick()
            sheet().caption("Повторять по дням недели").performClick()
            sheet().caption("Добавить").performClick()
            assertEquals(2, a.model.days.size)
            screen(a).desc("Отметить Препарат А").performClick()
            assertNotNull(screen(a).caption("Принято 1 из 1"))
            assertEquals("0,5 табл.", a.rows.single().summary())
            val zone = ZoneId.of("Europe/Kyiv")
            val next = LocalDate.now().plusWeeks(1).atTime(8,0).atZone(zone).toInstant().toEpochMilli()
            assertEquals(next, JournalReminder.upcoming(a.model.days, 0, zone))
            val id = intent.getStringExtra(NoteEditorActivity.EXTRA_GLOBAL_ID)!!
            val note = Note(globalId = id, title = a.model.title, content = JournalFormat.encode(a.model.days))
            val restored = BackupService.parseFromJson(BackupService.exportToJson(listOf(note), emptyList())).first.single()
            assertEquals(id, restored.globalId)
            assertEquals(a.model.days, JournalFormat.decode(restored.content, JournalKind.MEDS))
            ready(a)
        }
    }

    @Test fun customItemAndCatalog() {
        Robolectric.buildActivity(JournalActivity::class.java, journal(JournalKind.CUSTOM)).setup().use { page ->
            val a = page.get()
            ready(a)
            screen(a).caption("＋  Добавить запись").performClick()
            (sheet().desc("Название") as EditText).setText("Полив")
            (sheet().desc("Свой вариант") as EditText).setText("ведра")
            sheet().caption("0,5").performClick()
            sheet().caption("Добавить").performClick()
            screen(a).desc("Увеличить Полив").performClick()
            assertEquals("1,5 ведра", a.rows.single().summary())
            screen(a).desc("Следующая неделя").performClick()
            a.chooseItem()
            assertNotNull(sheet().caption("Полив"))
            ShadowDialog.getLatestDialog().dismiss()
            ready(a)
        }
    }

    @Test fun listAndQuantityShortcuts() {
        for (option in listOf(Creation.TASKS, Creation.TABLE)) {
            val intent = Intent(context, NoteEditorActivity::class.java).putExtra("creation", option.name)
            val previous = ShadowDialog.getLatestDialog()
            Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup().use { page ->
                val body = page.get().findViewById<EditText>(R.id.etNoteContent)
                if (option == Creation.TASKS) waitFor { body.text.toString().startsWith("- [ ]") }
                else {
                    waitFor { ShadowDialog.getLatestDialog() != previous }
                    ShadowDialog.getLatestDialog().dismiss()
                }
            }
        }
    }

    @Test fun upcomingReminderCanBeDisabled() {
        val intent = journal(JournalKind.MEDS)
        Robolectric.buildActivity(JournalActivity::class.java, intent).setup().use { page ->
            val a = page.get()
            ready(a)
            val date = LocalDate.now().plusDays(1)
            val time = LocalTime.of(10, 30)
            val upcoming = date.atTime(time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            a.select(date)
            a.replace(-1, JournalItem("Пример", 1.toBigDecimal(), "шт.", time = time))
            ready(a)
            // Robolectric can recreate its Activity application between tests while the
            // AndroidViewModel factory retains its original one. Inspect the scheduling context.
            val app = a.model.getApplication<android.app.Application>()
            val alarms = Shadows.shadowOf(app.getSystemService(android.app.AlarmManager::class.java))
            val id = intent.getStringExtra(NoteEditorActivity.EXTRA_GLOBAL_ID)!!
            assertEquals(upcoming, JournalReminder.upcoming(a.model.days, System.currentTimeMillis(), ZoneId.systemDefault()))
            assertFalse(alarms.scheduledAlarms.any { it.triggerAtMs == upcoming })
            a.model.enableReminders(true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(JournalReminder.enabled(app, id))
            assertEquals(listOf(upcoming), alarms.scheduledAlarms.map { it.triggerAtMs })
            a.model.enableReminders(false)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(JournalReminder.enabled(app, id))
            assertFalse(alarms.scheduledAlarms.any { it.triggerAtMs == upcoming })
        }
    }

    @Test fun dateAndCardSurviveRotation() {
        val intent = journal(JournalKind.CUSTOM)
        Robolectric.buildActivity(JournalActivity::class.java, intent).setup().use { page ->
            val a = page.get()
            ready(a)
            val date = LocalDate.of(2028, 2, 29)
            a.select(date)
            a.replace(-1, JournalItem("Вода", quantity("2,1")!!, "л"))
            ready(a)
            page.recreate()
            val b = page.get()
            ready(b)
            assertEquals(date, b.model.date)
            assertEquals("2,1 л", b.rows.single().summary())
        }
    }
}
