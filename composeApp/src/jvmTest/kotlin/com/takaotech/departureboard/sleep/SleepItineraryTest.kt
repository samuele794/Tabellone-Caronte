package com.takaotech.departureboard.sleep

import com.takaotech.departureboard.cache.StationSource
import com.takaotech.departureboard.live.BoardSettings
import com.takaotech.departureboard.rfi.LatLng
import com.takaotech.departureboard.rfi.Station
import com.takaotech.departureboard.watch.WatchPlan
import com.takaotech.departureboard.watch.WatchSelection
import com.takaotech.departureboard.watch.WatchedTrain
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class SleepItineraryTest {

    private val bologna = Station("1", "BOLOGNA CENTRALE", LatLng(44.5059, 11.3426))
    private val modena = Station("2", "MODENA", LatLng(44.6502, 10.9317))
    private val milano = Station("3", "MILANO CENTRALE", LatLng(45.4869, 9.2041))
    private val unknown = Station("4", "SENZA POSIZIONE")

    private fun train(station: Station, number: String, time: String? = "08:00", radius: Int? = null) =
        WatchSelection(StationSource.Rfi, station, number, "R $number", time = time, wakeRadiusKm = radius)

    private fun settings(final: Station?, radius: Int? = null, default: Int = 15) = SleepSettings(
        enabled = true,
        defaultRadiusKm = default,
        finalStop = final?.let { SleepStop(StationSource.Rfi, it, radius) },
    )

    private fun rome(y: Int, m: Int, d: Int, h: Int, min: Int): Instant =
        LocalDateTime(y, m, d, h, min).toInstant(WatchPlan.ZONE)

    @Test
    fun `Given a direct trip When building legs Then the only target is the final station`() {
        val legs = SleepItinerary.legs(listOf(train(bologna, "1")), settings(milano))
        assertEquals(listOf("MILANO CENTRALE"), legs.map { it.target.name })
    }

    @Test
    fun `Given a change of train When building legs Then no leg targets the departure station`() {
        val legs = SleepItinerary.legs(
            listOf(train(bologna, "1"), train(modena, "2", "09:00")),
            settings(milano),
        )
        assertEquals(listOf("MODENA", "MILANO CENTRALE"), legs.map { it.target.name })
        assertFalse(legs.any { it.target.name == "BOLOGNA CENTRALE" })
    }

    @Test
    fun `Given a round trip When building legs Then the way back ends at the first station`() {
        val legs = SleepItinerary.legs(
            listOf(train(bologna, "1"), train(milano, "2", "18:00")),
            settings(bologna),
        )
        assertEquals(listOf("MILANO CENTRALE", "BOLOGNA CENTRALE"), legs.map { it.target.name })
    }

    @Test
    fun `Given two entries on the same station When building legs Then that leg is skipped`() {
        val legs = SleepItinerary.legs(
            listOf(train(bologna, "1"), train(bologna, "2", "09:00")),
            settings(milano),
        )
        assertEquals(listOf("MILANO CENTRALE"), legs.map { it.target.name })
        assertEquals("2", legs.single().train.trainNumber)
    }

    @Test
    fun `Given no final station When building legs Then nothing is planned and an issue is reported`() {
        val trains = listOf(train(bologna, "1"), train(modena, "2", "09:00"))
        assertTrue(SleepItinerary.legs(trains, settings(null)).isEmpty())
        assertTrue(SleepItinerary.issues(trains, settings(null)).any { "finale" in it })
        assertFalse(settings(null).active)
    }

    @Test
    fun `Given only one entry When checking the warning Then it starts from two entries`() {
        assertFalse(SleepItinerary.needsDepartureWarning(listOf(train(bologna, "1"))))
        assertTrue(
            SleepItinerary.needsDepartureWarning(
                listOf(train(bologna, "1"), train(modena, "2", "09:00")),
            ),
        )
    }

    @Test
    fun `Given a radius on the next entry When building legs Then it is used for that target only`() {
        val legs = SleepItinerary.legs(
            listOf(train(bologna, "1", radius = 40), train(milano, "2", "09:00", radius = 7)),
            settings(modena, radius = 9, default = 20),
        )
        assertEquals(listOf(7, 9), legs.map { it.radiusKm })
    }

    @Test
    fun `Given a radius out of range When building legs Then it stays between 5 and 50 km`() {
        val low = SleepItinerary.legs(listOf(train(bologna, "1")), settings(milano, radius = 1))
        val high = SleepItinerary.legs(listOf(train(bologna, "1")), settings(milano, radius = 500))
        assertEquals(5, low.single().radiusKm)
        assertEquals(50, high.single().radiusKm)
    }

    @Test
    fun `Given a station closer than the radius When building legs Then the radius is halved`() {
        val leg = SleepItinerary.legs(listOf(train(bologna, "1")), settings(modena, radius = 50)).single()
        val distance = GeoMath.distanceKm(bologna.position!!, modena.position!!)
        assertEquals(distance / 2, leg.effectiveRadiusKm, 0.001)
        assertTrue(leg.radiusReduced)
    }

    @Test
    fun `Given a target without coordinates When building legs Then it is skipped and reported`() {
        val trains = listOf(train(bologna, "1"), train(unknown, "2", "09:00"))
        assertEquals(listOf("MILANO CENTRALE"), SleepItinerary.legs(trains, settings(milano)).map { it.target.name })
        assertEquals(listOf("SENZA POSIZIONE"), SleepItinerary.missingPositions(trains, settings(milano)))
    }

    @Test
    fun `Given a departure without coordinates When checking Then it does not block the trip`() {
        val trains = listOf(train(unknown, "1"))
        assertTrue(SleepItinerary.issues(trains, settings(milano)).isEmpty())
    }

    @Test
    fun `Given one train and a final equal to its station When checking Then an issue is reported`() {
        val issues = SleepItinerary.issues(listOf(train(bologna, "1")), settings(bologna))
        assertTrue(issues.any { "uguale" in it })
    }

    @Test
    fun `Given a train at 8 When planning at 7 Then the session opens 90 minutes before`() {
        val legs = SleepItinerary.legs(listOf(train(bologna, "1")), settings(milano))
        val next = assertNotNull(SleepPlanner.next(legs, emptySet(), rome(2026, 11, 2, 7, 0)))
        assertEquals(rome(2026, 11, 2, 6, 30), next.openAt)
        assertEquals(rome(2026, 11, 2, 7, 50), next.locationAt)
        assertEquals("2026-11-02/${legs.single().train.key}", next.id)
    }

    @Test
    fun `Given a leg already done When planning Then the same train tomorrow is next`() {
        val legs = SleepItinerary.legs(listOf(train(bologna, "1")), settings(milano))
        val now = rome(2026, 11, 2, 7, 0)
        val done = setOf(SleepPlanner.sessionId(WatchPlan.serviceDay(now), legs.single().train))
        assertEquals(rome(2026, 11, 3, 8, 0), SleepPlanner.next(legs, done, now)?.scheduled)
    }

    @Test
    fun `Given Sleep Mode turned on long after the departure When planning Then it waits for tomorrow`() {
        val legs = SleepItinerary.legs(listOf(train(bologna, "1")), settings(milano))
        assertEquals(rome(2026, 11, 3, 8, 0), SleepPlanner.next(legs, emptySet(), rome(2026, 11, 2, 15, 0))?.scheduled)
    }

    @Test
    fun `Given a train with unknown time When planning Then that leg is not planned`() {
        val legs = SleepItinerary.legs(listOf(train(bologna, "1", time = null)), settings(milano))
        assertEquals(1, legs.size)
        assertNull(SleepPlanner.next(legs, emptySet(), rome(2026, 11, 2, 7, 0)))
    }

    @Test
    fun `Given two overlapping windows When planning Then the first one comes first`() {
        val legs = SleepItinerary.legs(
            listOf(train(bologna, "1", "08:00"), train(modena, "2", "08:45")),
            settings(milano),
        )
        val now = rome(2026, 11, 2, 7, 30)
        val first = assertNotNull(SleepPlanner.next(legs, emptySet(), now))
        assertEquals("1", first.leg.train.trainNumber)
        val second = assertNotNull(SleepPlanner.next(legs, setOf(first.id), now))
        assertEquals("2", second.leg.train.trainNumber)
        assertTrue(second.openAt <= now + 0.minutes)
    }

    @Test
    fun `Given a train after midnight When planning Then its day starts at 3 am`() {
        val legs = SleepItinerary.legs(listOf(train(bologna, "1", "00:20")), settings(milano))
        val next = assertNotNull(SleepPlanner.next(legs, emptySet(), rome(2026, 11, 2, 23, 30)))
        assertEquals(rome(2026, 11, 3, 0, 20), next.scheduled)
    }

    @Test
    fun `Given done sessions of many days When pruning Then only today and yesterday stay`() {
        val kept = SleepPlanner.pruned(
            listOf("2026-11-02/a", "2026-11-01/b", "2026-10-31/c"),
            rome(2026, 11, 2, 7, 0),
        )
        assertEquals(listOf("2026-11-02/a", "2026-11-01/b"), kept)
    }

    @Test
    fun `Given a radius on a train picked by number When it shows up Then the radius survives`() {
        val chosen = WatchSelection.byNumber(StationSource.Rfi, modena, "91831").copy(wakeRadiusKm = 22)
        val seen = WatchedTrain(carrier = "T", category = "R", number = "91831", destination = "X", time = "19:18")
        assertEquals(22, chosen.completedWith(seen).wakeRadiusKm)
        assertEquals("19:18", chosen.completedWith(seen).time)
    }

    @Test
    fun `Given a known train without radius When merging details Then the chosen radius survives`() {
        val chosen = WatchSelection.byNumber(StationSource.Rfi, modena, "91831").copy(wakeRadiusKm = 22)
        val known = train(modena, "91831", "19:18")
        val merged = chosen.orDetailsOf(known)
        assertEquals("19:18", merged.time)
        assertEquals(22, merged.wakeRadiusKm)
    }

    @Test
    fun `Given settings saved before Sleep Mode When reading them Then it is off`() {
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString(BoardSettings.serializer(), """{"autoScroll":false}""")
        assertFalse(old.sleep.enabled)
        assertEquals(15, old.sleep.defaultRadiusKm)
        assertEquals(SleepLocationSource.Phone, old.sleep.locationSource)
    }

    @Test
    fun `Given anything typed in the radius field When filtering Then only a number stays`() {
        assertEquals("25", SleepSettings.radiusDigits("25"))
        assertEquals("12", SleepSettings.radiusDigits("1a2"))
        assertEquals("12", SleepSettings.radiusDigits("-1.2 km"))
        assertEquals("", SleepSettings.radiusDigits("abc"))
        assertEquals("5", SleepSettings.radiusDigits("05"))
        assertEquals("", SleepSettings.radiusDigits("0"))
        assertEquals("12", SleepSettings.radiusDigits("123"))
        // Altri alfabeti di cifre: toIntOrNull li leggerebbe, ma nel campo non devono entrare.
        assertEquals("", SleepSettings.radiusDigits("٣٠"))
    }

    @Test
    fun `Given a typed radius When parsing Then only values from 5 to 50 are valid`() {
        assertEquals(5, SleepSettings.parseRadiusKm("5"))
        assertEquals(50, SleepSettings.parseRadiusKm("50"))
        assertNull(SleepSettings.parseRadiusKm("4"))
        assertNull(SleepSettings.parseRadiusKm("51"))
        assertNull(SleepSettings.parseRadiusKm(""))
    }

    @Test
    fun `Given a config When encoding Then it comes back the same`() {
        val config = SleepConfig(settings(milano, radius = 12), listOf(train(bologna, "1", radius = 30)))
        assertEquals(config, SleepConfig.decode(config.encode()))
        assertNull(SleepConfig.decode("non è json"))
    }
}
