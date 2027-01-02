package org.openstrap.app.integrations.strava

import android.util.Log
import org.json.JSONObject
import org.openstrap.app.integrations.Vault

private const val TAG = "StravaKeys"

/**
 * The keys of the person's own Strava app and what Strava gave for them, in the [vault]. Every call blocks, and throws
 * when the vault fails, [renew] aside.
 */
class StravaKeys(private val vault: Vault) {
    /** The keys as the vault has them: with a [state] while Strava's page is open, with [tokens] once signed in. */
    class Kept(val clientId: String, val secret: String, val state: String?, val tokens: StravaTokens?)

    /** New tokens the vault didn't take. The ones it has are void. */
    private var unsaved: Kept? = null

    fun read(): Kept? = unsaved ?: vault.read()?.let { text ->
        runCatching {
            val json = JSONObject(text)
            Kept(
                json.getString("client_id"), json.getString("client_secret"), json.optString("state").ifEmpty { null },
                json.optJSONObject("tokens")?.let {
                    StravaTokens(it.getString("access"), it.getString("refresh"), it.getLong("expires_at"))
                },
            )
        }.getOrNull()
    }

    fun write(saved: Kept) {
        val json = JSONObject().put("client_id", saved.clientId).put("client_secret", saved.secret)
        saved.state?.let { json.put("state", it) }
        saved.tokens?.let {
            json.put("tokens", JSONObject().put("access", it.access).put("refresh", it.refresh).put("expires_at", it.expiresAt))
        }
        vault.write(json.toString())
        unsaved = null
    }

    /** Writes [saved], with new tokens in it. When that fails it is still what [read] gives, until the app closes. */
    fun renew(saved: Kept) {
        runCatching { write(saved) }.onFailure {
            Log.w(TAG, "tokens not saved: ${it.javaClass.simpleName}")
            unsaved = saved
        }
    }

    /** Saves new tokens the vault didn't take before. */
    fun saveAgain() {
        unsaved?.let(::renew)
    }

    fun clear() {
        unsaved = null
        vault.clear()
    }
}
