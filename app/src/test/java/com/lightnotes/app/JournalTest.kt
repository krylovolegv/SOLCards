package com.lightnotes.app

import com.lightnotes.app.core.model.*
import java.math.BigDecimal
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class JournalTest {
    private val date = LocalDate.of(2026, 12, 13)
    private val run = JournalItem("Бег", BigDecimal("3.5"), "км", BigDecimal("0.1"))
    private val med = JournalItem("Препарат А", BigDecimal("0.5"), "табл.", time = LocalTime.of(8, 0))

    @Test fun calendarAndUnits() {
        assertEquals("Воскресенье, 13 декабря", date.caption())
        assertEquals(LocalDate.of(2026,12,7), date.monday())
        assertEquals("3,6 км", run.adjusted(1)!!.summary())
        assertEquals(quantity("0,5"), quantity("0.5"))
        listOf("", "0", "-1", "1e10", "0,0", "1.2.3").forEach { assertNull(quantity(it)) }
        assertNull(med.adjusted(-1))
    }

    @Test fun schedulesNeverOverwriteTakenItems() {
        val taken = med.copy(doneAt = date.atTime(8, 11))
        val days = mapOf(date to listOf(taken)).repeatOn(date, date.plusDays(7),
            setOf(DayOfWeek.SUNDAY, DayOfWeek.MONDAY), med)
        assertEquals(3, days.size)
        assertEquals(taken, days.getValue(date).single())
        assertNull(days.getValue(date.plusDays(1)).single().doneAt)
        assertEquals(days, JournalFormat.decode(JournalFormat.encode(days), JournalKind.MEDS))
        assertEquals(listOf(med), days.catalog(JournalKind.MEDS))
    }

    @Test fun summaryKeepsUnitsSeparate() {
        val done = run.copy(doneAt = date.atTime(11, 0))
        val days = mapOf(date to listOf(done, done.copy(unit = "мин"), run),
            date.minusDays(1) to listOf(done), date.plusDays(1) to listOf(done))
        assertEquals(listOf("Бег   7 км", "Бег   3,5 мин"), days.weekTotals(date))
        assertEquals(days, JournalFormat.decode(JournalFormat.encode(days), JournalKind.SPORT))
        assertEquals(run, days.catalog(JournalKind.SPORT).first())
        assertTrue(runCatching { JournalFormat.decode("broken", JournalKind.SPORT) }.isFailure)
        assertTrue(runCatching { JournalFormat.decode(JournalFormat.encode(days), JournalKind.MEDS) }.isFailure)
        assertNull(JournalKind.fromId("normal"))
        JournalKind.values().forEach { assertEquals(it, JournalKind.fromId(it.newId())) }
    }
}
