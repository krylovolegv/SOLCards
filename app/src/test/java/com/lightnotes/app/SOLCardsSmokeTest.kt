package com.lightnotes.app

import android.content.Context
import android.net.Uri
import android.view.View
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import com.lightnotes.app.backup.KeepImport
import com.lightnotes.app.data.AppDatabase
import com.lightnotes.app.ui.MainActivity
import com.lightnotes.app.ui.SettingsActivity
import com.lightnotes.app.ui.NoteEditorActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SOLCardsSmokeTest {
    @Test fun importTwicePreservesEdits() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("keep", ".zip", ctx.cacheDir)
        try {
            ZipOutputStream(file.outputStream()).use {
                it.putNextEntry(ZipEntry("Takeout/Keep/Запись.json"))
                it.write("""{"title":"Проверка","textContent":"Заметка","isPinned":true,"color":"GREEN","createdTimestampUsec":1700000000000000}""".toByteArray())
                it.closeEntry()
            }
            val uris = listOf(Uri.fromFile(file))
            runBlocking(Dispatchers.IO) {
                withTimeout(45000) {
                    val one = KeepImport.run(ctx,uris) {}
                    check(one.contains("Добавлено заметок — 1")) { one }
                    val dao = AppDatabase.getDatabase(ctx).noteDao()
                    val original = dao.getAllNotesSync().single { it.title == "Проверка" }
                    check(original.content == "Заметка" && original.isPinned)
                    check(ctx.getSharedPreferences("card_colors",0).getInt(original.id.toString(),0) == 3)
                    dao.update(original.copy(content = "Изменено вручную"))
                    val two = KeepImport.run(ctx,uris) {}
                    check(two.contains("Уже были в приложении — 1")) { two }
                    check(dao.getAllNotesSync().single { it.title == "Проверка" }.content == "Изменено вручную")
                    dao.delete(original)
                }
            }
        } finally { file.delete() }
    }

    @Test fun selectedQuantitiesAndUnits() {
        Robolectric.buildActivity(NoteEditorActivity::class.java).setup().use { page ->
            val editor = page.get().findViewById<EditText>(R.id.etNoteContent)
            val original = "Смета\n\n| Позиция | Количество | Ед. |\n| --- | --- | --- |\n| Кабель | 2,5 | м |\n| Провод | 3,7 | м |\n| Розетка | 5 | шт |\n\nКонец"
            editor.setText(original)
            page.get().findViewById<View>(R.id.btnQuantityTable).performClick()
            val table = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
            fun views(root: View): List<View> {
                val all = mutableListOf(root)
                if (root is android.view.ViewGroup) {
                    for (i in 0 until root.childCount) all.addAll(views(root.getChildAt(i)))
                }
                return all
            }
            val all = views(table.window!!.decorView)
            val rows = all.filterIsInstance<android.widget.ListView>().first { it.adapter?.count == 3 }
            fun toggle(pos: Int) {
                rows.performItemClick(rows.adapter.getView(pos,null,rows), pos, rows.adapter.getItemId(pos))
            }
            val increase = all.filterIsInstance<android.widget.Button>().single { it.text.toString() == "Прибавить" }
            toggle(0); toggle(1); toggle(2)
            increase.performClick()
            check(ShadowDialog.getLatestDialog() === table)
            toggle(2)
            check(all.filterIsInstance<android.widget.TextView>().any { it.text.toString().contains("6,2 м") })
            increase.performClick()
            val amount = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
            views(amount.window!!.decorView).filterIsInstance<EditText>().single().setText("0,1")
            amount.getButton(-1).performClick()
            table.getButton(-1).performClick()
            check(editor.text.toString() == original.replace("2,5","2,6").replace("3,7","3,8")) { editor.text.toString() }
        }
    }

    @Test fun opensGridSettingsAndTable() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { page ->
            check(page.get().findViewById<View>(R.id.rvNotes) != null)
        }
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { page ->
            check(page.get().findViewById<View>(R.id.btnImportKeep).performClick())
            check(ShadowDialog.getLatestDialog().isShowing)
            ShadowDialog.getLatestDialog().dismiss()
        }
        Robolectric.buildActivity(NoteEditorActivity::class.java).setup().use { page ->
            val editor = page.get().findViewById<EditText>(R.id.etNoteContent)
            editor.setText("| Позиция | Количество | Ед. |\n| --- | --- | --- |\n| Кабель | 2,5 | м |")
            check(page.get().findViewById<View>(R.id.btnQuantityTable).performClick())
            check(ShadowDialog.getLatestDialog().isShowing)
            ShadowDialog.getLatestDialog().dismiss()
        }
    }
}
