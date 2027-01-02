package org.openstrap.app.integrations.strava

import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.openstrap.app.R
import org.openstrap.app.data.catching
import org.openstrap.app.integrations.FinishedWorkout
import org.openstrap.app.integrations.Integration
import org.openstrap.app.integrations.Link
import org.openstrap.app.integrations.LinkProblem
import org.openstrap.app.integrations.SendProblem
import org.openstrap.app.integrations.SendResult
import org.openstrap.app.integrations.Vault
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

private const val TAG = "StravaIntegration"

/**
 * Strava. It wants a secret from every app that signs in, which an open source app can't hold, and lets a new app in
 * for only one person. So each person makes an app of their own on Strava's website and types its keys here. They stay in
 * the vault.
 */
class StravaIntegration(
    vault: Vault,
    private val api: StravaApi,
    /** Where Strava's page comes back to. */
    private val returnTo: String,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    /** Epoch seconds. */
    private val now: () -> Long,
) : Integration {
    override val id = ID
    override val title = R.string.strava_title

    private val keys = StravaKeys(vault)
    private val _link = MutableStateFlow<Link>(Link.Loading)
    override val link: StateFlow<Link> = _link.asStateFlow()

    /** One sign-in, return or sign-out at a time, each reading and writing the vault whole. */
    private val lock = Mutex()

    init {
        scope.launch { step { if (keys.read()?.tokens == null) Link.Off() else Link.On } }
    }

    /**
     * Keeps the keys of the person's own Strava app and returns the page to open, where they allow it. What they choose
     * comes back to [returned], maybe after Android has closed the app, so the keys wait in the vault. Null when they
     * can't be kept.
     */
    suspend fun begin(clientId: String, secret: String): String? = lock.withLock {
        val state = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(STATE_BYTES).also(SecureRandom()::nextBytes))
        val kept = catching { withContext(io) { keys.write(StravaKeys.Kept(clientId.trim(), secret.trim(), state, tokens = null)) } }
            .onFailure { Log.w(TAG, "keys not kept: ${it.javaClass.simpleName}") }.isSuccess
        _link.value = Link.Off(if (kept) null else LinkProblem.Failed)
        if (kept) StravaApi.signInPage(clientId.trim(), returnTo, state) else null
    }

    override fun returned(uri: Uri) {
        scope.launch {
            step {
                val saved = keys.read()
                // Any app can open the return address, so one that doesn't carry the sign-in's own state changes nothing.
                val state = saved?.state ?: return@step null
                if (!same(state, uri.getQueryParameter("state").orEmpty())) return@step null
                _link.value = Link.Working
                try {
                    val tokens = api.exchange(saved.clientId, saved.secret, code(uri))
                    keys.write(StravaKeys.Kept(saved.clientId, saved.secret, state = null, tokens = tokens))
                    Link.On
                } catch (e: StravaException) {
                    Log.w(TAG, "sign-in failed: ${e.message}")
                    keys.clear()
                    Link.Off(e.problem)
                }
            }
        }
    }

    override fun disconnect() {
        scope.launch {
            step {
                _link.value = Link.Leaving
                // Signing out goes on without them: then only Strava isn't told.
                val saved = runCatching { keys.read() }.getOrNull()
                // Forgotten here first, so the phone is signed out whatever Strava answers.
                keys.clear()
                val tokens = saved?.tokens ?: return@step Link.Off()
                try {
                    api.revoke(saved.clientId, saved.secret, tokens.refresh)
                    Link.Off()
                } catch (e: StravaException) {
                    Log.w(TAG, "sign-out not confirmed: ${e.message}")
                    Link.Off(LinkProblem.StillAllowed)
                }
            }
        }
    }

    override suspend fun send(workout: FinishedWorkout): SendResult = withContext(io) {
        val file = StravaFile.of(workout)
        try {
            val tokens = tokens()
            try {
                upload(tokens, file)
            } catch (e: StravaException) {
                // Strava can end an access before its time. Its refresh token says whether the person took it back.
                if (tokens == null || e.problem != LinkProblem.WrongKeys) throw e
                upload(tokens(unlike = tokens), file)
            }
        } catch (e: StravaException) {
            Log.w(TAG, "not sent: ${e.message}")
            if (e.problem == LinkProblem.WrongKeys) {
                signedOut()
                SendResult.No(SendProblem.SignedOut)
            } else {
                // A refusal too: it may pass, and the keys still work.
                SendResult.Later
            }
        }
    }

    /** Hands [file] over and waits for what Strava makes of it. Without [tokens] the app is signed out. */
    private suspend fun upload(tokens: StravaTokens?, file: StravaFile): SendResult {
        val access = tokens?.access ?: return SendResult.No(SendProblem.SignedOut)
        var upload = api.uploads.upload(access, file)
        var end = outcome(upload)
        var checks = 0
        while (end == null && checks++ < CHECKS) {
            delay(CHECK_MS)
            upload = api.uploads.check(access, upload.id)
            end = outcome(upload)
        }
        // Still working on it: sent again later, it comes back as a duplicate of itself.
        return end ?: SendResult.Later
    }

    /** What [upload] ended in; null while Strava works on it. */
    private fun outcome(upload: StravaUpload): SendResult? {
        val error = upload.error
        return when {
            upload.activity != null -> SendResult.Sent(StravaUploads.activityPage(upload.activity))
            error == null -> null
            // It was there already: sent before without the answer getting here, or by another app.
            DUPLICATE in error ->
                SendResult.Sent(StravaUploads.activityPage(ACTIVITY.find(error)?.groupValues?.get(1)?.toLongOrNull()))
            else -> {
                Log.w(TAG, "turned down: $error")
                SendResult.No(SendProblem.Rejected)
            }
        }
    }

    /**
     * The access to send with, renewed when it has run out or is [unlike] one that Strava no longer takes; null when
     * signed out. What Strava gives for it is kept before it's used, as the old refresh token is void by then.
     */
    private suspend fun tokens(unlike: StravaTokens? = null): StravaTokens? = lock.withLock {
        val saved = keys.read() ?: return@withLock null
        val tokens = saved.tokens ?: return@withLock null
        keys.saveAgain()
        if (tokens.access != unlike?.access && tokens.expiresAt - now() > SPARE_S) return@withLock tokens
        val fresh = api.refresh(saved.clientId, saved.secret, tokens.refresh)
        keys.renew(StravaKeys.Kept(saved.clientId, saved.secret, state = null, tokens = fresh))
        fresh
    }

    /** Strava doesn't let the app in any more. */
    private suspend fun signedOut() = step {
        keys.clear()
        Link.Off(LinkProblem.Denied)
    }

    /** Runs [work] on its own, off the main thread, and shows the [Link] it ends in; null leaves it as it was. */
    private suspend fun step(work: () -> Link?) = lock.withLock {
        val end = catching { withContext(io) { work() } }
            .onFailure { Log.w(TAG, "failed: ${it.javaClass.simpleName}") }.getOrElse { Link.Off(LinkProblem.Failed) }
        if (end != null) _link.value = end
    }

    /** The code Strava's page came back with, or why there is none. */
    private fun code(uri: Uri): String {
        val code = uri.getQueryParameter("code")
        if (code.isNullOrEmpty()) throw StravaException(LinkProblem.Denied, "not allowed")
        // The page lets each permission be turned off, and says which are left.
        val allowed = uri.getQueryParameter("scope").orEmpty().split(',', ' ')
        if (StravaApi.SCOPE !in allowed) throw StravaException(LinkProblem.NoUpload, "no upload permission")
        return code
    }

    private fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    companion object {
        const val ID = "strava"
        private const val STATE_BYTES = 24

        /** An access this close to its end is renewed first, so it lasts through an upload. */
        private const val SPARE_S = 300L

        /** Strava asks for a check a second at most, and is mostly done within two. */
        private const val CHECK_MS = 2_000L
        private const val CHECKS = 15
        private const val DUPLICATE = "duplicate of"
        private val ACTIVITY = Regex("(?:activity |activities/)(\\d+)")
    }
}
