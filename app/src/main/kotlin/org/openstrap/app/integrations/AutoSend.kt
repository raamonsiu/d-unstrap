package org.openstrap.app.integrations

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.openstrap.app.data.Workouts
import org.openstrap.app.data.catching
import org.openstrap.app.data.db.HealthDao
import java.io.File

private const val TAG = "WorkoutAutoSend"

/** Who recorded a workout. */
enum class WorkoutSource {
    /** The person, in the app: as it happened, or added later. */
    Phone,

    /** The strap by itself. */
    Strap,
}

/** A workout that is over, by its key [id], with its [end] as shown. Times are epoch seconds. */
data class EndedWorkout(
    val id: Long,
    val end: Long,
    val source: WorkoutSource,
    /** When recording stopped, which is later than [end] after a trim. */
    val recordedEnd: Long = end,
    /** The strap's own records of this phone workout, by their keys. */
    val twins: List<Long> = emptyList(),
) {
    companion object {
        private const val DAY_S = 86_400L

        /** Those that ended in [from, now], as the lists show them: the strap's own record of a phone workout isn't another. */
        suspend fun since(dao: HealthDao, from: Long, now: Long): List<EndedWorkout> {
            // A day further back, as a phone workout trimmed to end before [from] still has the strap's record after it.
            val phone = dao.appWorkoutsOnce(from - DAY_S, now)
            val strap = dao.workoutsOnce(from - DAY_S, now).filter { it.end > it.start }
            return (
                phone.mapNotNull { w ->
                    val twins = Workouts.strapTwins(strap, Workouts.phoneRange(w, now)).map { it.start }
                    w.end?.let { EndedWorkout(w.start, it, WorkoutSource.Phone, w.recordedEnd ?: it, twins) }
                } + strap.filter { Workouts.phoneTwin(it, phone, now) == null }
                    .map { EndedWorkout(it.start, it.end, WorkoutSource.Strap) }
                ).filter { it.end in from..now }
        }
    }
}

/** New workouts from [source] go to one platform ([to] is its [Integration.id]) by themselves. */
data class AutoRule(val to: String, val source: WorkoutSource)

/**
 * Sends new workouts without being asked, where the person turned that on: each platform and [WorkoutSource] has a switch
 * of its own, all off at first. Only workouts that end after the switch was turned on go, never the history. Signing out
 * of a platform turns its switches off, so signing in again never sends what happened in between.
 *
 * A platform keeps a workout as it got it, so each waits [HOLD_S] from its end, and again from each change to it, to be
 * trimmed, named or deleted first. It also waits for the strap's next sync, which fills in and corrects its heart rate,
 * but no longer than [PATIENCE_S]. One the strap found has waited already when a sync brings it later than that.
 */
@Suppress("LongParameterList") // Everything it reads and wakes up by, built in one place by the app's container.
class AutoSend(
    /** Where the switches are kept, and the workouts changed just now. */
    folder: File,
    private val integrations: Integrations,
    private val outbox: Outbox,
    /** The workouts that ended since a time. */
    private val ended: suspend (from: Long) -> List<EndedWorkout>,
    /** When the strap last synced in full, null for never. */
    private val synced: () -> Long?,
    /** Has [check] called at a time, even if Android closes the app meanwhile. */
    private val wake: (at: Long) -> Unit,
    private val scope: CoroutineScope,
    io: CoroutineDispatcher,
    /** Epoch seconds. */
    private val now: () -> Long,
) {
    private val kept = KeptMap(
        File(folder, "auto"), io,
        entry = { AutoRule(it.getString("to"), WorkoutSource.valueOf(it.getString("source"))) to it.getLong("since") },
        row = { rule, since -> JSONObject().put("to", rule.to).put("source", rule.source.name).put("since", since) },
    )

    /** When each workout changed in the last [HOLD_S] was. */
    private val changed = KeptMap(
        File(folder, "changed"), io,
        entry = { it.getLong("workout") to it.getLong("at") },
        row = { workout, at -> JSONObject().put("workout", workout).put("at", at) },
    )

    /** One check or switch at a time, so a check never sends for a switch just turned off. */
    private val turn = Mutex()

    /** The switches that are on, and since when; null until they're read from the phone. */
    val rules: StateFlow<Map<AutoRule, Long>?> = kept.all

    /** Checks now and each time the strap syncs. */
    fun start(syncs: Flow<Unit>) {
        scope.launch {
            check()
            syncs.collect { check() }
        }
        integrations.onSignedOut(scope) { platform -> kept.change { all -> all.filterKeys { it.to != platform.id } } }
    }

    /** Turns [rule] on, for workouts that end from now on, or off, for those still waiting to go too. */
    fun set(rule: AutoRule, on: Boolean) {
        scope.launch {
            turn.withLock {
                kept.change { if (!on) it - rule else if (rule in it) it else it + (rule to now()) }
                if (!on) outbox.cancel(rule)
            }
        }
    }

    /** The workout [id] was saved or changed. */
    fun saved(id: Long) {
        scope.launch {
            if (kept.now().isEmpty()) return@launch
            changed.change { all -> all.filterValues { it > now() - HOLD_S } + (id to now()) }
            check()
        }
    }

    /** A backup brought workouts back, which aren't new: only those that end from now on go. */
    suspend fun restored() = turn.withLock { kept.change { all -> all.mapValues { now() } } }

    /** Sends the workouts whose time has come, and has itself woken for the next. */
    suspend fun check() {
        catching { turn.withLock { sendDue() } }.onFailure { Log.w(TAG, "not checked: ${it.javaClass.simpleName}") }
    }

    private suspend fun sendDue() {
        val on = kept.now().filterKeys { integrations[it.to]?.link?.first { link -> link != Link.Loading } == Link.On }
        if (on.isEmpty()) return
        val now = now()
        val workouts = ended(maxOf(on.values.min(), now - LOOK_BACK_S))
        val changes = changed.now()
        val later = on.flatMap { (rule, since) ->
            val known = outbox.all()
            val new = workouts.filter { it.source == rule.source && it.end >= since && !it.isIn(known, rule.to) }
            val (due, later) = new.partition { goes(it, changes[it.id]) <= now }
            outbox.sendNew(due.map { Parcel(rule.to, it.id) }, rule.source)
            later.map { goes(it, changes[it.id]) }
        }
        later.minOrNull()?.let(wake)
    }

    /** Whether it went to the platform [to] before, or the strap's record of it did. */
    private fun EndedWorkout.isIn(known: Map<Parcel, Sending>, to: String) =
        Parcel(to, id) in known || twins.any { twin -> known[Parcel(to, twin)].let { it != null && it !is Sending.Failed } }

    /** When [w], last changed [at] then, may go, as things are now. A sync can bring it forward. */
    private fun goes(w: EndedWorkout, at: Long?): Long {
        val synced = (synced() ?: 0) >= w.recordedEnd
        return maxOf(w.recordedEnd + if (synced) HOLD_S else PATIENCE_S, (at ?: 0) + HOLD_S)
    }

    companion object {
        /** The Strava page says these two as 15 minutes and 3 hours. */
        const val HOLD_S = 15 * 60L
        const val PATIENCE_S = 3 * 3600L

        /** A workout older than this that never went stays. */
        private const val LOOK_BACK_S = 30 * 86_400L
    }
}
