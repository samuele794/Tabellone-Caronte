package com.takaotech.departureboard.sleep

import com.takaotech.departureboard.rfi.LatLng
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class SleepSessionTest {

    private val target = LatLng(45.0, 10.0)
    private val scheduled = 1_000_000_000L

    private val session = SleepSession(
        id = "2026-11-02/a",
        trainKey = "a",
        label = "R 1",
        targetName = "MILANO",
        target = target,
        radiusKm = 15.0,
        scheduledAt = scheduled,
        locationAt = scheduled - 10.minutes.inWholeMilliseconds,
        endAt = scheduled + 8.hours.inWholeMilliseconds,
    )

    /** Una posizione a [km] a nord della stazione. */
    private fun fix(km: Double, accuracyKm: Double? = 0.05, at: Long = scheduled) =
        SleepFix(GeoMath.destination(target, 0.0, km), accuracyKm, at)

    @Test
    fun `Given a fix outside then inside When tracking Then the alarm fires at the border`() {
        val outside = session.onFix(fix(100.0))
        assertFalse(outside.ringing)
        assertTrue(outside.armed)
        assertTrue(outside.onFix(fix(14.0, at = scheduled + 1)).ringing)
    }

    @Test
    fun `Given the first fix already inside When tracking Then the alarm does not fire`() {
        val inside = session.onFix(fix(5.0)).onFix(fix(4.0)).onFix(fix(3.0))
        assertFalse(inside.armed)
        assertFalse(inside.ringing)
    }

    @Test
    fun `Given starting inside When leaving and coming back Then the alarm fires`() {
        val back = session.onFix(fix(5.0)).onFix(fix(40.0)).onFix(fix(10.0))
        assertTrue(back.ringing)
    }

    @Test
    fun `Given a coarse fix inside When only one arrives Then a second one is needed`() {
        val one = session.onFix(fix(100.0)).onFix(fix(14.0, accuracyKm = 9.0))
        assertFalse(one.ringing)
        assertTrue(one.onFix(fix(13.0, accuracyKm = 9.0)).ringing)
    }

    @Test
    fun `Given a fix without accuracy inside When only one arrives Then a second one is needed`() {
        val one = session.onFix(fix(100.0)).onFix(fix(14.0, accuracyKm = null))
        assertFalse(one.ringing)
        assertTrue(one.onFix(fix(14.0, accuracyKm = null)).ringing)
    }

    @Test
    fun `Given a coarse fix inside followed by one outside When tracking Then the count restarts`() {
        val next = session.onFix(fix(100.0))
            .onFix(fix(14.0, accuracyKm = 9.0))
            .onFix(fix(20.0, accuracyKm = 9.0))
            .onFix(fix(14.0, accuracyKm = 9.0))
        assertFalse(next.ringing)
    }

    @Test
    fun `Given the alarm rang When more fixes arrive Then its time does not change`() {
        val rang = session.onFix(fix(100.0)).onFix(fix(10.0, at = scheduled + 5))
        assertEquals(scheduled + 5, rang.onFix(fix(5.0, at = scheduled + 9)).ringingAt)
    }

    @Test
    fun `Given the journey goes on When reading the progress Then the point marks the alarm`() {
        val start = session.onFix(fix(100.0))
        assertEquals(SleepProgress(total = 1000, current = 0, alarmPoint = 850), start.progress())
        val half = start.onFix(fix(50.0))
        assertEquals(500, half.progress()?.current)
        assertEquals(35.0, half.kmToAlarm()!!, 0.01)
    }

    @Test
    fun `Given the route moves away When reading the progress Then the bar does not go back`() {
        val moved = session.onFix(fix(100.0)).onFix(fix(50.0)).onFix(fix(70.0))
        assertEquals(500, moved.progress()?.current)
        assertEquals(70.0, moved.lastKm!!, 0.01)
    }

    @Test
    fun `Given no fix yet When reading the progress Then there is none`() {
        assertNull(session.progress())
        assertNull(session.kmToAlarm())
    }

    @Test
    fun `Given a known departure When the first fix is closer Then the bar starts from the departure`() {
        val withDeparture = session.copy(departure = GeoMath.destination(target, 0.0, 200.0))
        assertEquals(200.0, withDeparture.onFix(fix(100.0)).totalKm!!, 0.01)
    }

    @Test
    fun `Given the area is far When asking the interval Then it is capped at 5 minutes`() {
        val far = session.onFix(fix(315.0))
        assertEquals(5.minutes.inWholeMilliseconds, far.locationIntervalMillis(30_000))
    }

    @Test
    fun `Given the area is 10 km away at most speed When asking the interval Then it is 2 minutes`() {
        val near = session.onFix(fix(25.0))
        assertEquals(2.minutes.inWholeMilliseconds.toDouble(), near.locationIntervalMillis(30_000).toDouble(), 1_000.0)
    }

    @Test
    fun `Given the area is close When asking the interval Then the device minimum wins`() {
        val near = session.onFix(fix(16.0))
        assertEquals(30_000, near.locationIntervalMillis(30_000))
        assertEquals(60_000, near.locationIntervalMillis(60_000))
    }

    @Test
    fun `Given the distance from the area When asking accuracy Then it is high only within 10 km`() {
        assertFalse(session.onFix(fix(50.0)).wantsHighAccuracy())
        assertTrue(session.onFix(fix(20.0)).wantsHighAccuracy())
    }

    @Test
    fun `Given 60 minutes after departure and no movement When checking Then the monitor comes first`() {
        val still = session.trackingStarted(session.locationAt).onFix(fix(100.0))
        val at = scheduled + 60.minutes.inWholeMilliseconds
        assertTrue(still.needsDelayCheck(at))
        assertNull(still.closeReason(at))
        assertEquals(SleepClose.NotBoarded, still.delayChecked(0).closeReason(at))
    }

    @Test
    fun `Given a delayed train When checking Then the not boarded rule moves with the delay`() {
        val still = session.trackingStarted(session.locationAt).onFix(fix(100.0)).delayChecked(45)
        assertNull(still.closeReason(scheduled + 90.minutes.inWholeMilliseconds))
        assertEquals(SleepClose.NotBoarded, still.closeReason(scheduled + 105.minutes.inWholeMilliseconds))
    }

    @Test
    fun `Given the monitor cannot be read When checking Then the session gets more time`() {
        val still = session.trackingStarted(session.locationAt).onFix(fix(100.0)).delayChecked(null)
        assertNull(still.closeReason(scheduled + 60.minutes.inWholeMilliseconds))
    }

    @Test
    fun `Given the user moved When checking after departure Then the session stays open`() {
        val moving = session.trackingStarted(session.locationAt).onFix(fix(100.0)).onFix(fix(90.0))
        val at = scheduled + 90.minutes.inWholeMilliseconds
        assertFalse(moving.needsDelayCheck(at))
        assertNull(moving.closeReason(at))
    }

    @Test
    fun `Given a session opened late When checking Then it is followed for at least 30 minutes`() {
        val lateStart = scheduled + 55.minutes.inWholeMilliseconds
        val late = session.trackingStarted(lateStart).onFix(fix(100.0)).delayChecked(0)
        assertNull(late.closeReason(scheduled + 60.minutes.inWholeMilliseconds))
        assertEquals(SleepClose.NotBoarded, late.closeReason(lateStart + 30.minutes.inWholeMilliseconds))
    }

    @Test
    fun `Given the maximum duration passed When checking Then the session times out`() {
        val moving = session.onFix(fix(100.0)).onFix(fix(90.0))
        assertEquals(SleepClose.TimedOut, moving.closeReason(session.endAt))
    }

    @Test
    fun `Given the alarm is ringing When 30 minutes pass Then it expires`() {
        val ringing = session.onFix(fix(100.0)).onFix(fix(10.0, at = scheduled))
        assertNull(ringing.closeReason(scheduled + 29.minutes.inWholeMilliseconds))
        assertEquals(SleepClose.AlarmExpired, ringing.closeReason(scheduled + 30.minutes.inWholeMilliseconds))
    }

    @Test
    fun `Given the location time When asking Then it starts 10 minutes before and stops ringing`() {
        assertFalse(session.wantsLocation(session.locationAt - 1))
        assertTrue(session.wantsLocation(session.locationAt))
        assertFalse(session.onFix(fix(100.0)).onFix(fix(10.0)).wantsLocation(session.locationAt))
    }

    @Test
    fun `Given no fix for 5 minutes When asking Then the location is missing`() {
        val tracking = session.trackingStarted(session.locationAt)
        assertFalse(tracking.locationMissing(session.locationAt + 4.minutes.inWholeMilliseconds))
        assertTrue(tracking.locationMissing(session.locationAt + 5.minutes.inWholeMilliseconds))
        val fixed = tracking.onFix(fix(100.0, at = session.locationAt + 5.minutes.inWholeMilliseconds))
        assertFalse(fixed.locationMissing(session.locationAt + 6.minutes.inWholeMilliseconds))
    }

    @Test
    fun `Given waiting for the location When asking the deadline Then it is the location start`() {
        assertEquals(session.locationAt, session.nextDeadline(session.locationAt - 1))
    }

    @Test
    fun `Given a session When saving and reading it Then the watch state carries the progress`() {
        val tracked = session.onFix(fix(100.0)).onFix(fix(50.0))
        val state = assertNotNull(SleepWatchState.decode(tracked.watchState(80, scheduled).encode()))
        val mirrored = session.withWatchState(state)
        assertEquals(tracked.progress(), mirrored.progress())
        assertEquals(80, state.batteryPercent)
    }

    @Test
    fun `Given the watch is silent for 5 minutes When checking Then the phone takes over`() {
        val now = 10.minutes.inWholeMilliseconds
        assertTrue(SleepHandover.shouldTakeOver(null, now - 5.minutes.inWholeMilliseconds, now))
        assertFalse(SleepHandover.shouldTakeOver(null, now - 4.minutes.inWholeMilliseconds, now))
    }

    @Test
    fun `Given the watch battery is low When checking Then the phone takes over at 10 percent`() {
        val now = 10.minutes.inWholeMilliseconds
        fun state(battery: Int?) = SleepWatchState("a", batteryPercent = battery)
        assertFalse(SleepHandover.shouldTakeOver(state(11), now, now))
        assertTrue(SleepHandover.shouldTakeOver(state(10), now, now))
        assertFalse(SleepHandover.shouldTakeOver(state(null), now, now))
    }

    @Test
    fun `Given the watch has no location When checking Then the phone takes over`() {
        val now = 10.minutes.inWholeMilliseconds
        assertTrue(SleepHandover.shouldTakeOver(SleepWatchState("a", locationMissing = true), now, now))
    }

    @Test
    fun `Given two known cities When measuring Then the distance is right within a kilometre`() {
        val bologna = LatLng(44.5059, 11.3426)
        val milano = LatLng(45.4869, 9.2041)
        assertEquals(200.0, GeoMath.distanceKm(bologna, milano), 5.0)
    }

    @Test
    fun `Given a circle When drawing it Then every point is at the radius and the ring closes`() {
        val ring = GeoMath.circle(target, 25.0)
        assertEquals(ring.first(), ring.last())
        ring.forEach { assertEquals(25.0, GeoMath.distanceKm(target, it), 0.01) }
    }
}
