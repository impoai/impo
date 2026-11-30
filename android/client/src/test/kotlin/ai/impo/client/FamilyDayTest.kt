package ai.impo.client

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The Home tab's day (contracts/family-everyday.md, Locations, In the iOS app): stays from the trails and how they
 * read. The same cases as iOS FamilyDayPlacesTests (NativeTests) and FamilyEverydayTests (InstantClient).
 */
class FamilyDayTest {
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val locale: Locale = Locale.US
    private val now: Instant = Instant.ofEpochSecond(1_763_600_000).atZone(zone).withHour(15).withMinute(0).withSecond(0).toInstant()
    private val home = 39.99 to 116.39
    private val gym = 40.0 to 116.39
    private val school = 39.99 to 116.41
    /** About 140 m north per step. */
    private val north = 0.00126
    private val lin = FamilyPerson("u1", "Lin Chen", self = true)
    private val leo = FamilyPerson("u2", "Leo Chen")

    private fun ago(minutes: Double): Instant = now.minusMillis((minutes * 60_000).toLong())
    private fun point(minutesAgo: Double, place: String?, at: Pair<Double, Double>) =
        FamilyLocation(at.first, at.second, 10.0, FamilyDates.string(ago(minutesAgo)), place)
    private fun trail(person: FamilyPerson, points: List<FamilyLocation>, sharing: Boolean = true) =
        FamilyTrail(person, sharing, FamilyDates.string(now.minusSeconds(86_400)), FamilyDates.string(now), points)
    private fun time(at: Instant) = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).withZone(zone).format(at)

    @Test fun staysJoinNearbyPointsAndKeepOnlyThoseReachingToday() {
        val sinceMidnight = (now.epochSecond - now.atZone(zone).toLocalDate().atStartOfDay(zone).toEpochSecond()) / 60.0
        val lins = trail(lin, listOf(point(sinceMidnight + 120, "Home", home), point(sinceMidnight + 60, null, home), point(sinceMidnight + 30, "Gym", gym),
            point(sinceMidnight - 30, "Home", home), point(300.0, null, home), point(200.0, "School", school), point(5.0, null, school)))
        val stops = FamilyDayPlaces.stops(lins, now, zone)
        assertEquals("the gym was yesterday; unnamed points join the stay where they are", listOf("Home", "School"), stops.map { it.place })
        assertEquals(ago(300.0), stops.first().end)
        assertEquals(ago(5.0), stops.last().end)
        assertEquals("nothing while sharing is off", emptyList<FamilyDayPlace.Stop>(), FamilyDayPlaces.stops(trail(lin, lins.points, sharing = false), now, zone))
        assertEquals("a stay is named by its first named point", listOf("Park"),
            FamilyDayPlaces.stops(trail(lin, listOf(point(90.0, null, home), point(60.0, "Park", home))), now, zone).map { it.place })
        assertEquals("a stay nobody named is left out", listOf("Park"),
            FamilyDayPlaces.stops(trail(lin, listOf(point(90.0, null, gym), point(60.0, "Park", home))), now, zone).map { it.place })
        assertEquals("a lone point minutes from the points around it is on the way", listOf("Home", "School"),
            FamilyDayPlaces.stops(trail(lin, listOf(point(30.0, "Home", home), point(28.0, "Bridge", gym), point(26.0, "School", school))), now, zone).map { it.place })

        val places = FamilyDayPlaces.today(listOf(lins, trail(leo, listOf(point(400.0, "School", school), point(380.0, null, school)))), now, zone)
        assertEquals("the most recent first", listOf("School", "Home"), places.map { it.place })
        assertEquals(listOf("Lin Chen", "Leo Chen"), places.first().visits.map { it.person.name })
        val visits = FamilyMapText.visits(places.first().visits, now, zone, locale)
        assertTrue(visits, visits.startsWith("You since "))
        assertTrue(visits, visits.contains(" · Leo "))
    }

    @Test fun roughPointsAreSkippedAndNeighboursWithOneNameMerge() {
        // A cell-tower fix in the middle neither ends the stay nor starts one.
        val rough = FamilyLocation(gym.first, gym.second, 900.0, FamilyDates.string(ago(70.0)))
        val stops = FamilyDayPlaces.stops(trail(lin, listOf(point(90.0, "Home", home), rough, point(50.0, null, home))), now, zone)
        assertEquals(listOf("Home"), stops.map { it.place })
        assertEquals(ago(90.0), stops.single().start)
        assertEquals(ago(50.0), stops.single().end)
        // Two runs apart, both named Home (an unnamed run between them is left out): one stay.
        val merged = FamilyDayPlaces.stops(trail(lin, listOf(point(120.0, "Home", home), point(100.0, null, gym), point(60.0, "Home", (home.first + 0.0014) to home.second))), now, zone)
        assertEquals(listOf("Home"), merged.map { it.place })
        assertEquals(ago(120.0), merged.single().start)
        assertEquals(ago(60.0), merged.single().end)
    }

    @Test fun theRowsSinceIsTheStartOfTheLatestStay() {
        val base = home; val step1 = (home.first + north) to home.second; val step2 = (home.first + 2 * north) to home.second
        // 140 m apart each: the first two are one stay, and the latest point is near the second.
        val points = listOf(point(120.0, "Alamo Square", base), point(60.0, "Alamo Square", step1), point(10.0, "Fillmore St", step2))
        val stops = FamilyDayPlaces.stops(trail(leo, points), now, zone)
        assertEquals(listOf("Alamo Square", "Fillmore St"), stops.map { it.place })
        assertEquals("the latest stay takes the near point from the one before", ago(60.0), stops.last().start)
        assertEquals(ago(60.0), stops.first().end)
        assertEquals(stops.last().start, FamilyDayPlaces.since(trail(leo, points), points[2]))
        assertEquals("a latest point newer than the trail joins it", stops.last().start,
            FamilyDayPlaces.since(trail(leo, points), point(1.0, "Fillmore St", step2)))
        assertEquals("the whole stay", ago(120.0),
            FamilyDayPlaces.since(trail(leo, listOf(point(120.0, "Alamo Square", base), point(60.0, "Alamo Square", base))), point(1.0, null, base)))
        assertEquals("no name yet: the distance rule alone", ago(60.0),
            FamilyDayPlaces.since(trail(leo, listOf(point(60.0, null, base))), point(1.0, null, base)))
        assertEquals("no trail read yet: since the latest point", ago(1.0), FamilyDayPlaces.since(null, point(1.0, null, base)))
    }

    @Test fun aStayStartsAtTheFirstPointOfTheLatestRunAtThePlace() {
        val now = Instant.ofEpochSecond(1_763_000_000)
        fun point(minutesAgo: Double, metres: Double, accuracy: Double = 10.0) =
            FamilyLocation(39.99 + metres / 111_195, 116.39, accuracy, FamilyDates.string(now.minusMillis((minutesAgo * 60_000).toLong())))
        val latest = point(1.0, 0.0)
        val trail = listOf(point(300.0, 0.0), point(200.0, 3_000.0), point(120.0, 60.0), point(90.0, 2_000.0, accuracy = 3_000.0), point(60.0, -40.0), point(1.0, 0.0))
        assertEquals("from the first point back at the place; the earlier visit and a rough fix in between do not count",
            now.minusSeconds(120 * 60), FamilyStays.since(trail, latest))
        assertEquals("two rough points that overlap are the same place", now.minusSeconds(30 * 60),
            FamilyStays.since(listOf(point(30.0, 280.0, accuracy = 300.0), latest), latest))
        assertEquals("no trail: since the latest point", latest.instant, FamilyStays.since(emptyList(), latest))
        assertEquals("a point after the latest is ignored", latest.instant, FamilyStays.since(listOf(point(-10.0, 0.0), latest), latest))

        assertEquals("1 min", FamilyStays.duration(20))
        assertEquals("4 min", FamilyStays.duration(4 * 60 + 5))
        assertEquals("2 h 5 min", FamilyStays.duration(2 * 3600 + 5 * 60))
        assertEquals("minutes stop counting from 10 h", "17 h", FamilyStays.duration(17 * 3600 + 60))
        assertEquals("3 h", FamilyStays.duration(3 * 3600))
        assertEquals("3 days", FamilyStays.duration(3 * 86_400))
    }

    @Test fun timesSayTheDayWhenItIsNotToday() {
        val morning = now.minusSeconds(6 * 3600); val yesterday = now.minusSeconds(20 * 3600)
        assertEquals("since ${time(morning)}", FamilyMapText.span(morning, now.minusSeconds(10 * 60), now, zone, locale))
        assertEquals("${time(morning)}–${time(now.minusSeconds(2 * 3600))}", FamilyMapText.span(morning, now.minusSeconds(2 * 3600), now, zone, locale))
        assertEquals("yesterday ${time(yesterday)}–${time(morning)}", FamilyMapText.span(yesterday, morning, now, zone, locale))
        assertEquals("one point is one time", time(morning), FamilyMapText.span(morning, morning, now, zone, locale))
        assertEquals("Since ${time(morning)}", FamilyMapText.since(morning, now, zone, locale))
        val weekday = DateTimeFormatter.ofPattern("EEE", locale).withZone(zone).format(yesterday)
        assertTrue(FamilyMapText.since(yesterday, now, zone, locale).startsWith("Since $weekday "))
        val long = now.minusSeconds(9 * 86_400)
        assertEquals("Since ${DateTimeFormatter.ofPattern("MMM d", locale).withZone(zone).format(long)}, ${time(long)}", FamilyMapText.since(long, now, zone, locale))
    }

    @Test fun pinCalloutRowLineAndQuestions() {
        assertEquals("Here for 2 h 5 min", FamilyMapText.callout(now.minusSeconds(60), now.minusSeconds(2 * 3600 + 5 * 60), now))
        assertEquals("a stay shorter than 10 minutes says how old the point is", "1 min ago", FamilyMapText.callout(now.minusSeconds(60), now.minusSeconds(5 * 60), now))
        assertEquals("a point older than 30 minutes says how old it is", "2 h ago", FamilyMapText.callout(now.minusSeconds(2 * 3600), now.minusSeconds(5 * 3600), now))
        assertEquals("Now", FamilyMapText.callout(now, null, now))

        val here = FamilyLocation(39.99, 116.39, 10.0, FamilyDates.string(now))
        assertEquals("Near School", FamilyMapText.placeLine(FamilyMemberLocation(leo, location = here.copy(place = "School")), "Home"))
        assertEquals("Near Home", FamilyMapText.placeLine(FamilyMemberLocation(leo, location = here), "Home"))
        assertEquals("Finding the place…", FamilyMapText.placeLine(FamilyMemberLocation(leo, location = here), null))
        assertEquals("Not sharing location", FamilyMapText.placeLine(FamilyMemberLocation(leo, sharing = false), "Home"))
        assertEquals("No location yet", FamilyMapText.placeLine(FamilyMemberLocation(leo), null))

        assertEquals("Where is everyone now?", FamilyMapText.askEveryone)
        assertEquals("Where has Leo Chen been today?", FamilyMapText.askAbout(leo.displayName))
        assertEquals("Leo", FamilyMapText.firstName(leo))
        assertEquals("Impo user", FamilyMapText.firstName(FamilyPerson("u3", " ")))
    }

    @Test fun theRouteIsTodayOrTheLastDay() {
        val sinceMidnight = (now.epochSecond - now.atZone(zone).toLocalDate().atStartOfDay(zone).toEpochSecond()) / 60.0
        val yesterday = listOf(point(sinceMidnight + 120, "Home", home), point(sinceMidnight + 60, null, gym))
        assertEquals("fewer than two points today: the last day", 3, FamilyDayPlaces.route(trail(lin, yesterday + point(10.0, null, school)), now, zone).size)
        assertEquals(2, FamilyDayPlaces.route(trail(lin, yesterday + point(30.0, null, home) + point(10.0, null, school)), now, zone).size)
        assertEquals(emptyList<FamilyLocation>(), FamilyDayPlaces.route(null, now, zone))
    }

    @Test fun theTrailRangeIsSentAsUtc() {
        val link = familyTrailRange("6F9619FF-8B86-D011-B42D-00C04FC964FF", Instant.parse("2026-11-20T01:00:00Z"), Instant.parse("2026-11-21T01:05:00Z"))
        assertEquals("6f9619ff-8b86-d011-b42d-00c04fc964ff", link.member)
        assertEquals("2026-11-20T01:00:00.000Z", link.from)
        assertEquals("2026-11-21T01:05:00.000Z", link.to)
    }
}
