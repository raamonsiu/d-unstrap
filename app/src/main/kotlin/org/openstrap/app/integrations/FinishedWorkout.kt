package org.openstrap.app.integrations

import org.openstrap.app.data.HeartRate
import org.openstrap.app.data.Route
import org.openstrap.app.data.Workouts
import org.openstrap.app.data.db.AppWorkout
import org.openstrap.app.data.db.AppWorkoutSet
import org.openstrap.app.data.db.HealthDao
import org.openstrap.app.data.db.Workout
import kotlin.math.roundToInt

/**
 * A finished workout, as every [Integration] is given it: what was recorded between the start and the end the app shows,
 * after any trim. Each platform makes of it the file it wants. Times are epoch seconds.
 */
@Suppress("LongParameterList") // One named field per figure, built in one place by [read].
class FinishedWorkout(
    /** The workout's key, the same after a trim. */
    val id: Long,
    val start: Long,
    val end: Long,
    /** The app's sport ([org.openstrap.app.data.SportTypes]). */
    val sportType: Int,
    /** What the app calls it: the person's own name for it, else its sport's, in the app's language. */
    val name: String,
    val pauses: List<LongRange> = emptyList(),
    /** Time and bpm, oldest first, each time once. */
    val heartRate: List<Pair<Long, Int>> = emptyList(),
    /** Empty when there was no GPS or the route wasn't kept. */
    val route: List<Route.Point> = emptyList(),
    val distanceMeters: Float? = null,
    /** All the energy used, resting included; null without a profile. */
    val kcal: Int? = null,
    /** Strength's finished sets. */
    val sets: List<AppWorkoutSet> = emptyList(),
) {
    val seconds: Long get() = end - start

    /** [seconds] less the pauses. */
    val activeSeconds: Long
        get() = (seconds - pauses.sumOf { (minOf(it.last, end) - maxOf(it.first, start)).coerceAtLeast(0) }).coerceAtLeast(0)

    companion object {
        /**
         * The workout [id] as it is saved now, recorded on the phone or else by the strap, as a workout's page finds it.
         * Null when it is gone or still recording.
         */
        suspend fun read(dao: HealthDao, id: Long): FinishedWorkout? {
            val phone = dao.appWorkoutOnce(id)
            return if (phone != null) phone(dao, phone) else dao.workoutOnce(id)?.let { strap(dao, it) }
        }

        private suspend fun phone(dao: HealthDao, w: AppWorkout): FinishedWorkout? {
            val end = w.end ?: return null
            return of(
                w, end, dao.appWorkoutHeartRateOnce(w.start).map { it.timestamp to it.bpm }, dao.routeOnce(w.start).map { it.point },
                dao.setsOnce(w.start),
            )
        }

        /** The strap records the heart rate past the end, and no pauses, distance or route. */
        private suspend fun strap(dao: HealthDao, w: Workout): FinishedWorkout {
            val readings = dao.workoutHeartRateOnce(w.start).map { it.timestamp to it.bpm }
            val effect = Workouts.effectOf(w, dao.sportEffectsOnce(w.start, w.start + Workouts.EFFECT_WINDOW_S))
            val end = Workouts.endOf(w, readings.maxOfOrNull { it.first }, effect)
            return FinishedWorkout(
                id = w.start, start = w.start, end = end, sportType = w.sportType, name = Workouts.sportName(w.sportType),
                heartRate = valid(readings, w.start..end), kcal = w.calories?.takeIf { it > 0 },
            )
        }

        private fun valid(readings: List<Pair<Long, Int>>, during: LongRange) =
            readings.filter { it.first in during && it.second in HeartRate.VALID }.distinctBy { it.first }

        private fun of(
            w: AppWorkout, end: Long, heartRate: List<Pair<Long, Int>>, route: List<Route.Point>, sets: List<AppWorkoutSet>,
        ) = FinishedWorkout(
            id = w.start, start = w.from, end = end, sportType = w.sportType,
            name = w.name ?: Workouts.sportName(w.sportType),
            pauses = w.pauseRanges,
            heartRate = valid(heartRate, w.from..end),
            route = route.filter { it.t in w.from..end },
            distanceMeters = w.distanceMeters?.takeIf { it > 0 },
            kcal = (w.totalKcal ?: w.activeKcal)?.roundToInt(),
            sets = sets.filter { it.end != null && it.start in w.from..end },
        )
    }
}
