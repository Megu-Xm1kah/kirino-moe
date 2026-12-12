package ai.antigem.data.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** The cron and time parsing, and the due/lease rules, behind automation_mcp's schedule_* tools. */
class AutomationSchedulerTest {
    private val utc = ZoneId.of("UTC")
    private val now = Instant.parse("2026-12-12T10:30:00Z").toEpochMilli()
    private fun at(s: String) = Instant.parse(s).toEpochMilli()

    private fun next(expr: String, after: Long = now): Long? =
        AutomationScheduler.Cron.parse(expr)?.next(after, utc)

    @Test
    fun cronEveryMinute() {
        assertEquals(at("2026-12-12T10:31:00Z"), next("* * * * *"))
    }

    @Test
    fun cronWeekdayMorning() {
        // 2026-12-12 is a Saturday: the next weekday 09:00 is Monday the 14th
        assertEquals(at("2026-12-14T09:00:00Z"), next("0 9 * * 1-5"))
        assertEquals(at("2026-12-14T09:00:00Z"), next("0 9 * * mon-fri"))
    }

    @Test
    fun cronStepsAndLists() {
        assertEquals(at("2026-12-12T10:35:00Z"), next("*/5 * * * *"))
        assertEquals(at("2026-12-12T12:00:00Z"), next("0 12,18 * * *"))
        assertEquals(at("2026-12-13T00:00:00Z"), next("0 0 13 * *"))
    }

    @Test
    fun cronSundayIsZeroAndSeven() {
        // Sunday 2026-12-13
        assertEquals(at("2026-12-13T00:00:00Z"), next("0 0 * * 0"))
        assertEquals(at("2026-12-13T00:00:00Z"), next("0 0 * * 7"))
    }

    @Test
    fun cronDayOfMonthOrWeekday() {
        // the 15th or any Monday, whichever comes first: Monday the 14th
        assertEquals(at("2026-12-14T08:00:00Z"), next("0 8 15 * 1"))
    }

    @Test
    fun cronInvalid() {
        assertNull(AutomationScheduler.Cron.parse("0 9 * *"))
        assertNull(AutomationScheduler.Cron.parse("60 9 * * *"))
        assertNull(AutomationScheduler.Cron.parse("0 9 * 13 *"))
        assertNull(AutomationScheduler.Cron.parse("nope"))
    }

    @Test
    fun cronMalformedStepIsRejectedNotEveryMinute() {
        // "*/foo" used to fall back to step 1, i.e. every minute
        assertNull(AutomationScheduler.Cron.parse("*/foo * * * *"))
        assertNull(AutomationScheduler.Cron.parse("*/0 * * * *"))
        assertNull(next("*/foo * * * *"))
        val why = AutomationScheduler.Cron.errorOf("*/foo * * * *")
        assertTrue(why != null && why.contains("step"))
    }

    @Test
    fun cronRespectsTheZone() {
        val cron = AutomationScheduler.Cron.parse("0 9 * * *")!!
        val shanghai = ZoneId.of("Asia/Shanghai")
        val t = ZonedDateTime.ofInstant(Instant.ofEpochMilli(cron.next(now, shanghai)!!), shanghai)
        assertEquals(9, t.hour)
        assertEquals(0, t.minute)
    }

    @Test
    fun absoluteTimes() {
        assertEquals(at("2026-12-12T11:00:00Z"), AutomationScheduler.parseAt("2026-12-12T11:00:00Z", utc, now))
        assertEquals(at("2026-12-12T11:00:00Z"), AutomationScheduler.parseAt("2026-12-12T11:00", utc, now))
        assertEquals(at("2026-12-12T00:00:00Z"), AutomationScheduler.parseAt("2026-12-12", utc, now))
        assertEquals(now + 10 * 60_000L, AutomationScheduler.parseAt("in 10 minutes", utc, now))
        assertEquals(now + 2 * 3_600_000L, AutomationScheduler.parseAt("in 2 hours", utc, now))
        assertNull(AutomationScheduler.parseAt("tomorrow", utc, now))
    }

    @Test
    fun intervals() {
        assertEquals(5 * 60_000L, AutomationScheduler.parseEvery("5 minutes"))
        assertEquals(90_000L, AutomationScheduler.parseEvery("90 seconds"))
        assertEquals(2 * 3_600_000L, AutomationScheduler.parseEvery("2h"))
        assertEquals(3_600_000L, AutomationScheduler.parseEvery("1 hour"))
        assertNull(AutomationScheduler.parseEvery("30 seconds")) // under a minute
        assertNull(AutomationScheduler.parseEvery("soon"))
    }

    @Test
    fun unitsAreExact() {
        // "month" starts with m but is not a minute; unknown units are refused, not guessed
        assertNull(AutomationScheduler.parseEvery("1 month"))
        assertNull(AutomationScheduler.parseEvery("1mo"))
        assertNull(AutomationScheduler.parseAt("in 1 month", utc, now))
        assertNull(AutomationScheduler.parseAt("in 1 year", utc, now))
        assertEquals(now + 86_400_000L, AutomationScheduler.parseAt("in 1 day", utc, now))
    }

    @Test
    fun aJobIsNeverDueEarly() {
        // the old 5 s window ran a one-shot before its time, then rescheduled it to the same time
        assertFalse(AutomationScheduler.isDue(now + 1, now))
        assertFalse(AutomationScheduler.isDue(now + 5_000, now))
        assertTrue(AutomationScheduler.isDue(now, now))
        assertTrue(AutomationScheduler.isDue(now - 1, now))
    }

    @Test
    fun aLeasedJobWakesAtTheEndOfItsLease() {
        val lease = AutomationScheduler.LEASE_MS
        assertEquals(now, AutomationScheduler.wakeAt(now, 0))
        assertEquals(now + lease, AutomationScheduler.wakeAt(now, now))
        // a stale lease is already past: the alarm fires at once and the job is taken over
        assertTrue(AutomationScheduler.wakeAt(now, now - lease - 1) <= now)
    }
}
