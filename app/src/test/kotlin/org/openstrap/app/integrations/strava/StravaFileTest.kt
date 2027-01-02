package org.openstrap.app.integrations.strava

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.openstrap.app.data.Route
import org.openstrap.app.data.Strength
import org.openstrap.app.data.Workouts
import org.openstrap.app.data.db.AppWorkoutSet
import org.openstrap.app.integrations.FinishedWorkout
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.time.ZoneId
import javax.xml.parsers.DocumentBuilderFactory

private const val START = 1_790_000_000L

/** The file each kind of workout goes to Strava as. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StravaFileTest {
    private val heart = (0L..600 step 5).map { START + it to 100 + (it / 60).toInt() }
    private val zone = ZoneId.of("Europe/Madrid")

    private fun workout(
        sport: Int, sets: List<AppWorkoutSet> = emptyList(), route: List<Route.Point> = emptyList(), pauses: List<LongRange> = emptyList(),
        heartRate: List<Pair<Long, Int>> = heart, distance: Float? = null, kcal: Int? = 60, name: String = "Mine",
    ) = FinishedWorkout(START, START, START + 600, sport, name, pauses, heartRate, route, distance, kcal, sets)

    private fun set(i: Int, exercise: String?, reps: Int? = 10, kg: Float? = 62.5f) =
        AppWorkoutSet(START, i, START + i * 100, START + i * 100 + 40, null, exercise, reps, kg)

    private fun xml(text: String): Document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(text.byteInputStream())
    private fun Document.all(tag: String) = getElementsByTagName(tag).let { l -> (0 until l.length).map { l.item(it).textContent } }

    @Test fun `without a route it's a TCX with heart rate, distance and energy`() {
        val file = StravaFile.of(workout(2, distance = 1500.4f))
        assertEquals("tcx", file.type)
        assertEquals("Run", file.sport)
        val doc = xml(file.content)
        assertEquals(listOf("600"), doc.all("TotalTimeSeconds"))
        assertEquals(listOf("1500.4"), doc.all("DistanceMeters"))
        assertEquals(listOf("60"), doc.all("Calories"))
        assertEquals(heart.map { it.second.toString() }, doc.all("HeartRateBpm"))
        assertEquals("2026-09-21T14:13:20Z", doc.all("Time").first())
    }

    @Test fun `a pause splits the track and isn't counted`() {
        val doc = xml(StravaFile.of(workout(3, pauses = listOf(START + 100..START + 200))).content)
        assertEquals(listOf("500"), doc.all("TotalTimeSeconds"))
        assertEquals(2, doc.all("Track").size)
        assertFalse(doc.all("Time").contains("2026-09-21T14:15:50Z"))
    }

    @Test fun `a workout without heart rate keeps its length`() {
        val doc = xml(StravaFile.of(workout(60, heartRate = emptyList(), kcal = null)).content)
        assertEquals(listOf("2026-09-21T14:13:20Z", "2026-09-21T14:23:20Z"), doc.all("Time"))
        assertEquals(listOf("0"), doc.all("Calories"))
    }

    /** A walk north from START, a fix every second over [seconds], each [accuracy] metres good. */
    private fun walk(seconds: LongRange, accuracy: Float = 5f) =
        seconds.map { Route.Point(START + it, 41.38 + it * 1.3 / 111_320, 2.17, accuracy, altitude = 12.0) }

    private fun Document.points() = getElementsByTagName("Trackpoint").let { l -> (0 until l.length).map { l.item(it) as Element } }
    private fun Element.has(tag: String) = getElementsByTagName(tag).length > 0

    @Test fun `a route goes with its heart rate, and with the time GPS was lost`() {
        val doc = xml(StravaFile.of(workout(1, route = walk(0L..300), distance = 390f, pauses = listOf(START + 100..START + 200))).content)
        val points = doc.points()
        val placed = points.filter { it.has("Position") }
        assertEquals(41.38, doc.all("LatitudeDegrees").first().toDouble(), 0.0002)
        assertEquals("12.0", doc.all("AltitudeMeters").first())
        assertTrue("each has the nearest heart rate", placed.size > 150 && placed.all { it.has("HeartRateBpm") })
        assertEquals("2026-09-21T14:23:20Z", doc.all("Time").last())
        assertEquals("every 5 s where there is no GPS", 58, points.count { !it.has("Position") })
        assertEquals("nothing in the pause", 0, doc.all("Time").count { it > "2026-09-21T14:15:00Z" && it < "2026-09-21T14:16:40Z" })
        assertEquals(listOf("60"), doc.all("Calories"))
    }

    @Test fun `GPS too poor for a line leaves the rest whole`() {
        listOf(walk(0L..600, accuracy = 25f), List(300) { Route.Point(START + it, 41.38, 2.17, 5f) }).forEach { route ->
            val doc = xml(StravaFile.of(workout(1, route = route)).content)
            assertTrue(doc.all("Position").isEmpty())
            assertEquals(heart.size, doc.all("HeartRateBpm").size)
        }
    }

    @Test fun `strength with lifts Strava knows goes with its sets`() {
        val lifts = Strength.COMMON_LIFTS
        val file = StravaFile.of(workout(52, sets = listOf(set(1, lifts[0]), set(2, " ${lifts[5].uppercase()} ", kg = 0f))), zone)
        assertEquals("json", file.type)
        assertEquals("WeightTraining", file.sport)
        assertNull(file.description)
        val json = JSONObject(file.content)
        assertEquals("1.0", json.getString("version"))
        assertEquals("2026-09-21T14:13:20Z", json.getString("start_time"))
        assertEquals(7200, json.getInt("utc_offset"))
        assertEquals(600, json.getInt("elapsed_time"))
        val streams = json.getJSONObject("streams")
        assertEquals(heart.size, streams.getJSONArray("time").length())
        assertEquals(heart.size, streams.getJSONArray("heartrate").length())
        assertEquals(0, streams.getJSONArray("time").getInt(0))
        val first = json.getJSONArray("sets").getJSONObject(0)
        assertEquals("BENCH_PRESS_GENERIC", first.getString("exercise_type"))
        assertEquals(10, first.getInt("repetitions"))
        assertEquals(62.5, first.getDouble("weight"), 0.0)
        assertEquals(40, first.getInt("duration"))
        val second = json.getJSONArray("sets").getJSONObject(1)
        assertEquals("PULL_UP_GENERIC", second.getString("exercise_type"))
        assertFalse("no weight is not 0 kg", second.has("weight"))
    }

    @Test fun `a lift Strava doesn't know puts every set in the description instead`() {
        val file = StravaFile.of(workout(52, sets = listOf(set(1, Strength.COMMON_LIFTS[0]), set(2, "Cable woodchop", kg = null), set(3, null))))
        assertEquals("tcx", file.type)
        assertEquals("WeightTraining", file.sport)
        assertEquals("${Strength.COMMON_LIFTS[0]} 10 × 62.5 kg\nCable woodchop × 10\n10 × 62.5 kg", file.description)
        assertNull("counted sets say nothing", StravaFile.of(workout(52, sets = listOf(set(1, null, null, null)))).description)
        // HYROX has a sport of its own on Strava, which its JSON can't be.
        assertEquals("tcx", StravaFile.of(workout(222, sets = listOf(set(1, Strength.COMMON_LIFTS[0])))).type)
    }

    @Test fun `every built in lift has Strava's name, in each language`() {
        assertEquals(Strength.COMMON_LIFTS.size, StravaFile.LIFTS.size)
        Strength.COMMON_LIFTS.forEach { assertEquals(it, "json", StravaFile.of(workout(52, sets = listOf(set(1, it)))).type) }
    }

    @Test @Config(qualifiers = "es") fun `in Spanish too`() = `every built in lift has Strava's name, in each language`()

    @Test @Config(qualifiers = "zh-rCN") fun `and in Chinese`() = `every built in lift has Strava's name, in each language`()

    @Test fun `a free training is a workout, and every sport has a name`() {
        assertEquals("Workout", StravaSports.of(Workouts.GENERIC_ACTIVITY))
        assertTrue(Workouts.SPORT_IDS.all { StravaSports.of(it).isNotEmpty() })
    }
}
