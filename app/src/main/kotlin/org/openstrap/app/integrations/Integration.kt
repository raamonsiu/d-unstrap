package org.openstrap.app.integrations

import android.net.Uri
import androidx.annotation.StringRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Whether the app is signed in to a platform. */
sealed interface Link {
    /** Not read from the phone yet. */
    data object Loading : Link

    /** Signed out, and the [problem] that ended the last try or sign-out, if there was one. */
    data class Off(val problem: LinkProblem? = null) : Link

    /** Signing in. */
    data object Working : Link

    /** Signing out. */
    data object Leaving : Link

    data object On : Link
}

/** Why signing in or out didn't work. */
enum class LinkProblem {
    /** The person said no on the platform's page. */
    Denied,

    /** They said yes, but turned off the permission to upload. */
    NoUpload,

    /** The platform doesn't know the keys, or the code it gave has run out. */
    WrongKeys,

    /** The platform knows the keys but won't let this account in. */
    Refused,
    Offline,

    /** Anything else. On start, the keys may be there but couldn't be read, so this alone doesn't mean signed out. */
    Failed,

    /** Signed out on this phone, but the platform couldn't be told. */
    StillAllowed,
}

/** What a platform made of a workout. */
sealed interface SendResult {
    /** It has it, now or from before, at [page]. */
    data class Sent(val page: String) : SendResult

    /** It didn't take it, and trying again by itself won't help. */
    data class No(val problem: SendProblem) : SendResult

    /** It couldn't be reached or was too busy. */
    data object Later : SendResult
}

/**
 * A platform finished workouts can go to. Each has a package of its own here with all it needs, its sign-in included,
 * and one line in [Integrations]. The queue, the trying again and the button on a workout's page are the same for all
 * ([Outbox]).
 */
interface Integration {
    /** Names it in the address its sign-in page comes back to, and in its [Vault]. Never shown. */
    val id: String

    /** Its name, for the buttons that send to it. */
    @get:StringRes
    val title: Int
    val link: StateFlow<Link>

    /** Its sign-in page came back to the app at [uri]. */
    fun returned(uri: Uri)

    /** Signs out, and forgets the keys on this phone. */
    fun disconnect()

    /** Gives it [workout], in the form it wants. Sending the same one twice must leave one there. */
    suspend fun send(workout: FinishedWorkout): SendResult
}

/** Every platform the app can send to. */
class Integrations(val all: List<Integration>) {
    /** The ones signed in to. */
    val connected: Flow<List<Integration>> =
        combine(all.map { it.link }) { links -> all.filterIndexed { i, _ -> links[i] == Link.On } }

    /** Runs [then] in [scope] each time a platform turns out to be signed out, the start included. */
    fun onSignedOut(scope: CoroutineScope, then: suspend (Integration) -> Unit) = all.forEach { platform ->
        scope.launch {
            platform.link.collect { if (it is Link.Off && it.problem != LinkProblem.Failed) then(platform) }
        }
    }

    operator fun get(id: String): Integration? = all.firstOrNull { it.id == id }

    /** Hands the address a sign-in page came back to ([returnAddress]) to its platform; any other is ignored. */
    fun returned(uri: Uri) {
        all.firstOrNull { it.id == uri.lastPathSegment }?.returned(uri)
    }

    companion object {
        /**
         * Where [id]'s sign-in page comes back to, which [SignInReturnActivity] answers. The scheme is the app's own id,
         * so the real app and a test app beside it never get each other's.
         */
        fun returnAddress(appId: String, id: String) = "$appId://localhost/$id"
    }
}
