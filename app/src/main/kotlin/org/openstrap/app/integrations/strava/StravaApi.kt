package org.openstrap.app.integrations.strava

import java.net.URLEncoder
import java.util.Base64

/** What Strava gives to act for someone. It changes the [refresh] token each time it's used, and then the old one is void. */
class StravaTokens(val access: String, val refresh: String, val expiresAt: Long)

/** Strava's sign-in, as its authentication page has it. Every call blocks. */
class StravaApi(web: Web) {
    private val calls = StravaCalls(web)

    /** Giving Strava workouts. */
    val uploads = StravaUploads(calls)

    /** The tokens for the [code] Strava's page came back with. */
    fun exchange(clientId: String, secret: String, code: String): StravaTokens =
        token(mapOf("client_id" to clientId, "client_secret" to secret, "code" to code, "grant_type" to "authorization_code"))

    /** New tokens for the last ones' [refresh], which is void from then on. */
    fun refresh(clientId: String, secret: String, refresh: String): StravaTokens = token(
        mapOf("client_id" to clientId, "client_secret" to secret, "refresh_token" to refresh, "grant_type" to "refresh_token"),
    )

    private fun token(fields: Map<String, String>): StravaTokens {
        val json = calls.json("token", post("$OAUTH/token", fields))
        return calls.read("token") {
            StravaTokens(json.getString("access_token"), json.getString("refresh_token"), json.getLong("expires_at"))
        }
    }

    /** Takes back what [refresh] allows, so the app leaves the person's list on Strava. */
    fun revoke(clientId: String, secret: String, refresh: String) {
        val basic = Base64.getEncoder().encodeToString("$clientId:$secret".toByteArray())
        val fields = mapOf("token" to refresh, "token_type_hint" to "refresh_token")
        calls.ok("revoke", post("$OAUTH/revoke", fields, mapOf("Authorization" to "Basic $basic")))
    }

    private fun post(url: String, fields: Map<String, String>, headers: Map<String, String> = emptyMap()) =
        HttpCall(url, headers + FORM, form(fields).toByteArray())

    companion object {
        private const val OAUTH = "$STRAVA/oauth"
        private val FORM = "Content-Type" to "application/x-www-form-urlencoded"

        /** Uploading workouts, the one thing the app asks for. */
        const val SCOPE = "activity:write"

        /** The page where the person allows it. Strava's own app opens it where that is installed. */
        fun signInPage(clientId: String, returnTo: String, state: String): String = "$OAUTH/mobile/authorize?" + form(
            mapOf(
                "client_id" to clientId, "redirect_uri" to returnTo, "response_type" to "code",
                "approval_prompt" to "auto", "scope" to SCOPE, "state" to state,
            ),
        )

        private fun form(fields: Map<String, String>) =
            fields.entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
    }
}
