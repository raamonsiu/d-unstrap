package org.openstrap.app.integrations.strava

import org.json.JSONArray
import org.json.JSONObject
import org.openstrap.app.R
import org.openstrap.app.data.Route
import org.openstrap.app.data.db.AppWorkoutSet
import org.openstrap.app.i18n.Strings
import org.openstrap.app.integrations.FinishedWorkout
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.TreeMap
import kotlin.math.abs

/**
 * A workout as Strava takes it: a file of [type] with its [sport], [name] and [description]. Strength whose
 * every set is a lift Strava knows goes in Strava's own JSON, with the sets in it. All else goes as TCX, which carries
 * heart rate, distance and energy with or without a route, and where GPS was lost for part of it.
 */
class StravaFile private constructor(
    val type: String,
    val sport: String,
    val name: String,
    val description: String?,
    /** The same each time a workout is sent. */
    val externalId: String,
    val content: String,
) {
    companion object {
        /** [lifts] are Strava's names for the app's lifts, by the app's name in lower case. */
        fun of(w: FinishedWorkout, zone: ZoneId = ZoneId.systemDefault(), lifts: Map<String, String> = knownLifts()): StravaFile {
            val sport = StravaSports.of(w.sportType)
            val sets = w.sets.map { it to lifts[it.exercise?.trim()?.lowercase()] }
            val known = sets.isNotEmpty() && sport in StravaSports.WITH_SETS && sets.all { it.second != null }
            val (type, content) = when {
                known -> "json" to json(w, sets.map { (set, lift) -> set to lift.orEmpty() }, zone)
                else -> "tcx" to tcx(w)
            }
            return StravaFile(type, sport, w.name, if (known) null else said(w.sets), "unstrap-${w.id}", content)
        }

        /** The sets in words, a line each, for a file that can't hold them; null when none was logged. */
        private fun said(sets: List<AppWorkoutSet>): String? = sets.mapNotNull { set ->
            val reps = set.reps ?: return@mapNotNull set.exercise
            val load = set.weightKg?.takeIf { it > 0 }?.let { Strings.app.format(R.string.strava_set_weight, reps, number(it)) }
                ?: Strings.app.format(R.string.strava_set_reps, reps)
            listOfNotNull(set.exercise, load).joinToString(" ")
        }.ifEmpty { null }?.joinToString("\n")

        private fun number(kg: Float) = String.format(Locale.ROOT, "%.2f", kg).trimEnd('0').trimEnd('.')

        /** One lap with a track for each stretch between pauses. Strava takes the distance from the lap. */
        private fun tcx(w: FinishedWorkout): String = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<TrainingCenterDatabase xmlns=\"http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2\"><Activities>\n")
            append("<Activity Sport=\"Other\"><Id>").append(iso(w.start)).append("</Id>\n")
            append("<Lap StartTime=\"").append(iso(w.start)).append("\">")
            append("<TotalTimeSeconds>").append(w.activeSeconds).append("</TotalTimeSeconds>")
            append("<DistanceMeters>").append(String.format(Locale.ROOT, "%.1f", w.distanceMeters ?: 0f)).append("</DistanceMeters>")
            append("<Calories>").append(w.kcal ?: 0).append("</Calories>")
            append("<Intensity>Active</Intensity><TriggerMethod>Manual</TriggerMethod>\n")
            val readings = TreeMap(w.heartRate.toMap())
            // The line the map draws. Too little of one is none.
            val route = TreeMap(Route.track(w.route).takeIf(Route::mappable).orEmpty().associateBy { it.t })
            stretches(w).forEach { stretch ->
                append("<Track>\n")
                // Where there's a route its points carry the heart rate, and where there's none the readings stand alone.
                // The first and last second are always there, so a workout without either keeps its length.
                val alone = readings.keys.filter { near(route, it, ROUTE_GAP_S) == null }
                (route.keys + alone + stretch.first + stretch.last).filter { it in stretch }.toSortedSet().forEach { t ->
                    append("<Trackpoint><Time>").append(iso(t)).append("</Time>")
                    route[t]?.let { append(position(it)) }
                    near(readings, t, if (t in route) Route.MAX_HR_GAP_S else 0)
                        ?.let { append("<HeartRateBpm><Value>").append(it).append("</Value></HeartRateBpm>") }
                    append("</Trackpoint>\n")
                }
                append("</Track>\n")
            }
            append("</Lap></Activity></Activities></TrainingCenterDatabase>\n")
        }

        private fun position(p: Route.Point): String {
            val lat = String.format(Locale.ROOT, "<LatitudeDegrees>%.7f</LatitudeDegrees>", p.lat)
            val lon = String.format(Locale.ROOT, "<LongitudeDegrees>%.7f</LongitudeDegrees>", p.lon)
            val height = p.altitude?.let { String.format(Locale.ROOT, "<AltitudeMeters>%.1f</AltitudeMeters>", it) }
            return "<Position>$lat$lon</Position>${height.orEmpty()}"
        }

        /** What [of] has nearest to [t], no further than [most] seconds away. */
        private fun <T> near(of: TreeMap<Long, T>, t: Long, most: Long): T? =
            listOfNotNull(of.floorEntry(t), of.ceilingEntry(t)).minByOrNull { abs(it.key - t) }?.takeIf { abs(it.key - t) <= most }?.value

        /** Heart rate this far from any point of the route is from where there was no GPS, or the person stood still. */
        private const val ROUTE_GAP_S = 10L

        /** The workout cut at its pauses. */
        private fun stretches(w: FinishedWorkout): List<LongRange> {
            val out = mutableListOf<LongRange>()
            var from = w.start
            w.pauses.sortedBy { it.first }.forEach { pause ->
                if (pause.last <= from || pause.first >= w.end) return@forEach
                if (pause.first > from) out += from..pause.first
                from = pause.last
            }
            if (from < w.end || out.isEmpty()) out += from..maxOf(from, w.end)
            return out
        }

        private fun json(w: FinishedWorkout, sets: List<Pair<AppWorkoutSet, String>>, zone: ZoneId): String {
            val json = JSONObject()
                .put("version", "1.0")
                .put("start_time", iso(w.start))
                .put("utc_offset", zone.rules.getOffset(Instant.ofEpochSecond(w.start)).totalSeconds)
                .put("elapsed_time", w.seconds)
                .put("active_time", w.activeSeconds)
                .put("creator", JSONObject().put("name", "unstrap"))
            w.kcal?.let { json.put("total_calories", it) }
            if (w.heartRate.isNotEmpty()) {
                json.put(
                    "streams",
                    JSONObject().put("time", JSONArray(w.heartRate.map { it.first - w.start }))
                        .put("heartrate", JSONArray(w.heartRate.map { it.second })),
                )
            }
            val rows = sets.map { (set, lift) ->
                val row = JSONObject().put("exercise_type", lift).put("start_time", iso(set.start))
                set.end?.let { row.put("duration", it - set.start) }
                set.reps?.let { row.put("repetitions", it) }
                set.weightKg?.takeIf { it > 0 }?.let { row.put("weight", it.toDouble()) }
                row
            }
            return json.put("sets", JSONArray(rows)).toString()
        }

        private fun iso(t: Long) = Instant.ofEpochSecond(t).toString()

        /** The app's built in lifts under Strava's names, which are the general ones where the app doesn't say with what. */
        private fun knownLifts(): Map<String, String> =
            LIFTS.entries.associate { (id, lift) -> Strings.app.get(id).lowercase() to lift }

        internal val LIFTS = mapOf(
            R.string.core_strength_bench_press to "BENCH_PRESS_GENERIC",
            R.string.core_strength_squat to "SQUAT_GENERIC",
            R.string.core_strength_deadlift to "DEADLIFT_GENERIC",
            R.string.core_strength_overhead_press to "SHOULDER_PRESS_GENERIC",
            R.string.core_strength_barbell_row to "BENT_OVER_BARBELL_ROW",
            R.string.core_strength_pull_up to "PULL_UP_GENERIC",
            R.string.core_strength_lat_pulldown to "LAT_PULLDOWN",
            R.string.core_strength_romanian_deadlift to "ROMANIAN_DEADLIFTS",
            R.string.core_strength_hip_thrust to "HIP_THRUST",
            R.string.core_strength_leg_press to "LEG_PRESS",
            R.string.core_strength_lunge to "LUNGE_GENERIC",
            R.string.core_strength_dumbbell_curl to "CURL_GENERIC",
            R.string.core_strength_triceps_extension to "TRICEPS_EXTENSION_GENERIC",
            R.string.core_strength_push_up to "PUSH_UP_GENERIC",
            R.string.core_strength_dips to "CHEST_DIP",
            R.string.core_strength_plank to "PLANK_GENERIC",
        )
    }
}
