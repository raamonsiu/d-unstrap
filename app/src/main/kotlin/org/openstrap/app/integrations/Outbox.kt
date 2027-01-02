package org.openstrap.app.integrations

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.openstrap.app.data.catching
import java.io.File

private const val TAG = "WorkoutOutbox"

/** Where sending a workout to a platform has got to. */
sealed interface Sending {
    /** Queued, or on its way: because the person sent it, or by itself as one of [auto]'s. */
    data class Waiting(val auto: WorkoutSource? = null) : Sending

    /** There, at [page]. */
    data class Sent(val page: String) : Sending

    data class Failed(val problem: SendProblem) : Sending
}

/** Why a workout didn't go. */
enum class SendProblem {
    /** The app isn't signed in to the platform, or no longer is. */
    SignedOut,

    /** The platform read the workout and didn't want it. */
    Rejected,

    /** It couldn't be reached, or had a problem of its own, for as long as the app kept trying. */
    Unavailable,
}

/** A [workout]'s way to one platform ([to] is its [Integration.id]). */
data class Parcel(val to: String, val workout: Long)

/**
 * The workouts on their way to a platform, for every platform alike, sent by the person or by [AutoSend]. Each is
 * written down before it goes, so one sent without internet, or as Android closes the app, still goes later. It lives in
 * a [file] of its own rather than in the health database, whose version belongs to the strap's data. Were it lost, one
 * sent again would be a duplicate the platform knows, and comes back as sent.
 */
class Outbox(
    file: File,
    private val integrations: Integrations,
    /** A workout as it is saved now, so one trimmed while it waited goes trimmed; null when it was deleted. */
    private val read: suspend (workout: Long) -> FinishedWorkout?,
    /**
     * Has [deliver] called once there's internet, and again while it asks for it. Nothing when it's queued already,
     * unless it has to start [anew].
     */
    private val queue: (Parcel, anew: Boolean) -> Unit,
    private val scope: CoroutineScope,
    io: CoroutineDispatcher,
) {
    private val kept = KeptMap(file, io, ::entry, ::row)

    /** Every workout sent or being sent; null until it's read from the phone. */
    val sending: StateFlow<Map<Parcel, Sending>?> = kept.all

    /** Queues again what was still waiting. Signing out of a platform stops what waits for it, whoever signs in next. */
    fun start() {
        scope.launch { kept.now().filterValues { it is Sending.Waiting }.keys.forEach { enqueue(it, anew = false) } }
        integrations.onSignedOut(scope) { platform ->
            kept.change { all ->
                all.mapValues { (parcel, sending) ->
                    if (parcel.to == platform.id && sending is Sending.Waiting) Sending.Failed(SendProblem.SignedOut) else sending
                }
            }
        }
    }

    /** Sends [parcel], which the person asked for. */
    fun send(parcel: Parcel) {
        scope.launch {
            kept.change { it + (parcel to Sending.Waiting()) }
            // An earlier try may be just ending, or wait for hours: this one takes its place.
            enqueue(parcel, anew = true)
        }
    }

    /** Every workout sent or being sent, read from the phone if it wasn't yet. */
    suspend fun all(): Map<Parcel, Sending> = kept.now()

    /** Sends those of [parcels], [source]'s, that never were. One that failed or was sent stays as it is. */
    suspend fun sendNew(parcels: List<Parcel>, source: WorkoutSource) {
        var new = emptyList<Parcel>()
        kept.change { known ->
            new = parcels.filter { it !in known }
            known + new.associateWith { Sending.Waiting(source) }
        }
        new.forEach { enqueue(it, anew = false) }
    }

    /** Stops what waits to go to a platform by itself because of [rule]. One already on its way may still get there. */
    suspend fun cancel(rule: AutoRule) {
        kept.change { all -> all.filterNot { (parcel, sending) -> parcel.to == rule.to && sending == Sending.Waiting(rule.source) } }
    }

    /** Takes [parcel] to its platform. True when it should be tried again later, never on the [lastTry]. */
    suspend fun deliver(parcel: Parcel, lastTry: Boolean): Boolean {
        val waiting = kept.now()[parcel] as? Sending.Waiting ?: return false
        val end = when (val result = catching { handOver(parcel) }.getOrElse { failed(it) }) {
            null -> null
            is SendResult.Sent -> Sending.Sent(result.page)
            is SendResult.No -> Sending.Failed(result.problem)
            SendResult.Later -> if (lastTry) Sending.Failed(SendProblem.Unavailable) else waiting
        }
        val after = kept.change { all ->
            when {
                // It's there, whatever was asked for meanwhile.
                end is Sending.Sent -> all + (parcel to end)
                all[parcel] !is Sending.Waiting -> all
                end == null -> all - parcel
                else -> all + (parcel to end)
            }
        }
        return end is Sending.Waiting && after[parcel] is Sending.Waiting
    }

    /** What its platform makes of [parcel]; null when the workout, or the platform, is gone. */
    private suspend fun handOver(parcel: Parcel): SendResult? {
        val platform = integrations[parcel.to] ?: return null
        return read(parcel.workout)?.let { platform.send(it) }
    }

    private fun failed(e: Throwable): SendResult {
        Log.w(TAG, "sending failed: ${e.javaClass.simpleName}")
        return SendResult.Later
    }

    private fun enqueue(parcel: Parcel, anew: Boolean) {
        runCatching { queue(parcel, anew) }.onFailure { Log.w(TAG, "not queued: ${it.javaClass.simpleName}") }
    }

    private companion object {
        fun entry(row: JSONObject): Pair<Parcel, Sending> = Parcel(row.getString("to"), row.getLong("workout")) to when {
            row.has("page") -> Sending.Sent(row.getString("page"))
            row.has("problem") -> Sending.Failed(SendProblem.valueOf(row.getString("problem")))
            row.has("auto") -> Sending.Waiting(WorkoutSource.valueOf(row.getString("auto")))
            else -> Sending.Waiting()
        }

        fun row(parcel: Parcel, sending: Sending): JSONObject {
            val row = JSONObject().put("to", parcel.to).put("workout", parcel.workout)
            return when (sending) {
                is Sending.Sent -> row.put("page", sending.page)
                is Sending.Failed -> row.put("problem", sending.problem.name)
                is Sending.Waiting -> row.putOpt("auto", sending.auto?.name)
            }
        }
    }
}
