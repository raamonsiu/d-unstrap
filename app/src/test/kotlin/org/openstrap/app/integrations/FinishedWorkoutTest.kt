package org.openstrap.app.integrations

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.openstrap.app.data.Route
import org.openstrap.app.data.db.AppWorkout
import org.openstrap.app.data.db.AppWorkoutHeartRate
import org.openstrap.app.data.db.AppWorkoutRoutePoint
import org.openstrap.app.data.db.AppWorkoutSet
import org.openstrap.app.data.db.OpenStrapDatabase
import org.openstrap.app.data.db.SportEffectRow
import org.openstrap.app.data.db.Workout
import org.openstrap.app.data.db.WorkoutHeartRate
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a platform is given of a saved workout. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FinishedWorkoutTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenStrapDatabase::class.java).build()
    private val dao = db.healthDao()

    @After fun close() = db.close()

    @Test fun `a trimmed workout is given as trimmed`() = runBlocking {
        dao.upsertAppWorkout(
            AppWorkout(
                start = 1000, end = 1600, sportType = 5, pauses = "1000-1150,1200-1300", shownStart = 1100, recordedEnd = 1700,
                distanceMeters = 0f, activeKcal = 40f, totalKcal = 52.6f, name = "Climb",
            ),
        )
        dao.insertAppWorkoutHeartRate(listOf(1050L to 90, 1100L to 100, 1400L to 0, 1600L to 120, 1650L to 80).map { (t, bpm) -> AppWorkoutHeartRate(1000, t, bpm) })
        dao.insertRoutePoints(listOf(1050L, 1500L).map { AppWorkoutRoutePoint.of(1000, Route.Point(it, 41.0, 2.0, 5f)) })
        dao.upsertSets(listOf(AppWorkoutSet(1000, 1, 1010, 1040), AppWorkoutSet(1000, 2, 1310, 1350), AppWorkoutSet(1000, 3, 1400)))
        val w = FinishedWorkout.read(dao, 1000)!!
        assertEquals(listOf(1000L, 1100L, 1600L), listOf(w.id, w.start, w.end))
        assertEquals("Climb", w.name)
        assertEquals("the pauses inside it", 350L, w.activeSeconds)
        assertEquals(listOf(1100L to 100, 1600L to 120), w.heartRate)
        assertEquals(listOf(1500L), w.route.map { it.t })
        assertEquals("only finished sets inside it", listOf(2), w.sets.map { it.index })
        assertEquals(53, w.kcal)
        assertNull("no distance is not 0 m", w.distanceMeters)
    }

    @Test fun `nothing for one still recording or gone`() = runBlocking {
        dao.upsertAppWorkout(AppWorkout(start = 1000, end = null, sportType = 3))
        assertNull(FinishedWorkout.read(dao, 1000))
        assertNull(FinishedWorkout.read(dao, 2000))
    }

    private fun strap(start: Long, end: Long, calories: Int? = 90) = Workout(
        start, end, sportType = 3, exerciseSeconds = (end - start).toInt(), calories = calories, averageHeartRate = 100, maxHeartRate = 120,
        minHeartRate = 80, aerobicTrainingEffect = null, anaerobicTrainingEffect = null, trainingLoad = null, vo2max = null, steps = 900,
    )

    @Test fun `one the strap recorded ends where its page says, without the minutes recorded after it`() = runBlocking {
        dao.insertWorkouts(listOf(strap(5000, 5600), strap(9000, 9600, calories = 0)))
        val readings = listOf(5000L to 90, 5300L to 255, 5640L to 110, 5700L to 95, 5820L to 80) + listOf(9000L to 91, 9780L to 92)
        dao.insertWorkoutHeartRate(readings.map { (t, bpm) -> WorkoutHeartRate(if (t < 9000) 5000 else 9000, t, bpm) })
        dao.insertSportEffects(listOf(SportEffectRow(5650, 600, null, null, null, null, null, null, null)))
        val w = FinishedWorkout.read(dao, 5000)!!
        assertEquals(listOf(5000L, 5000L, 5650L), listOf(w.id, w.start, w.end))
        assertEquals("Walk", w.name)
        assertEquals(listOf(5000L to 90, 5640L to 110), w.heartRate)
        assertEquals(90, w.kcal)
        assertNull(w.distanceMeters)
        val noEffect = FinishedWorkout.read(dao, 9000)!!
        assertEquals("three minutes before the last reading", 9600L, noEffect.end)
        assertNull("no energy is not 0 kcal", noEffect.kcal)
    }

    @Test fun `a workout both recorded counts once, as the phone's`() = runBlocking {
        dao.upsertAppWorkout(AppWorkout(start = 200_000, end = 200_300, sportType = 3, recordedEnd = 201_200))
        dao.upsertAppWorkout(AppWorkout(start = 210_000, end = null, sportType = 3))
        dao.insertWorkouts(listOf(strap(200_060, 201_200), strap(205_000, 205_900), strap(210_060, 210_800), strap(100_000, 100_900)))
        assertEquals(
            listOf(
                EndedWorkout(200_000, 200_300, WorkoutSource.Phone, recordedEnd = 201_200, twins = listOf(200_060)),
                EndedWorkout(205_000, 205_900, WorkoutSource.Strap),
            ),
            EndedWorkout.since(dao, 200_000, 211_000),
        )
        assertEquals(
            "trimmed to end before, the strap's record of it still isn't another",
            listOf(205_000L), EndedWorkout.since(dao, 200_500, 211_000).map { it.id },
        )
    }
}
