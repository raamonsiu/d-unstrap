package org.openstrap.app.integrations.strava

/** The app's sports ([org.openstrap.app.data.SportTypes]) under Strava's names. */
object StravaSports {
    /** What Strava calls anything it has no name for. */
    const val WORKOUT = "Workout"

    /** The ones Strava's JSON, with sets in it, can be. */
    val WITH_SETS = setOf("WeightTraining", "HighIntensityIntervalTraining", "Crossfit", WORKOUT)

    private val NAMES = mapOf(
        1 to "Run", 2 to "Run", 3 to "Walk", 4 to "Ride", 6 to "Swim", 7 to "Swim", 8 to "Ride", 9 to "Elliptical",
        10 to "RockClimbing", 11 to "TrailRun", 12 to "AlpineSki", 15 to "Hike", 17 to "Tennis", 18 to "Soccer",
        23 to "Rowing", 40 to "Walk", 49 to "HighIntensityIntervalTraining", 52 to "WeightTraining", 58 to "StairStepper",
        60 to "Yoga", 61 to "Pilates", 70 to "RockClimbing", 76 to "Dance", 83 to "Golf", 85 to "Basketball",
        88 to "Volleyball", 89 to "TableTennis", 92 to "Badminton", 108 to "StairStepper", 143 to "Ride", 191 to "Soccer",
        204 to "Pickleball", 205 to "Padel", 215 to "Walk", 216 to "Padel", 222 to "HybridRacing", 224 to "Hike",
        225 to "Hike", 227 to "Pickleball",
    )

    fun of(type: Int): String = NAMES[type] ?: WORKOUT
}
