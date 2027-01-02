package org.openstrap.app.integrations.strava

import org.json.JSONObject
import org.openstrap.app.integrations.LinkProblem
import org.openstrap.app.net.Http
import java.io.IOException
import java.net.HttpURLConnection

internal const val STRAVA = "https://www.strava.com"

/** One request: a POST when it has a [body], else a GET. */
class HttpCall(val url: String, val headers: Map<String, String>, val body: ByteArray? = null)

/** A reply's status [code] and [text]. */
class HttpReply(val code: Int, val text: String)

/** Makes an [HttpCall]. Blocks, and throws [IOException] without a connection. */
fun interface Web {
    fun call(call: HttpCall): HttpReply
}

/** Strava said no to who is asking, or couldn't be reached: [problem] for the person. The message never holds a key. */
class StravaException(val problem: LinkProblem, message: String, cause: Throwable? = null) : Exception(message, cause)

/** Calls to Strava over [web], and what its replies mean. Every one blocks. */
class StravaCalls(private val web: Web) {
    /** The reply to [call], whatever it says. [what] names it for the log. */
    fun send(what: String, call: HttpCall): HttpReply = try {
        web.call(call)
    } catch (e: IOException) {
        throw StravaException(LinkProblem.Offline, "$what: ${e.javaClass.simpleName}", e)
    }

    /** As [send], for a reply that has to have worked. */
    fun ok(what: String, call: HttpCall): HttpReply = checked(what, send(what, call))

    /** The JSON of such a reply. */
    fun json(what: String, call: HttpCall): JSONObject = ok(what, call).let { read(what) { JSONObject(it.text) } }

    /** [reply], or why it didn't work. */
    fun checked(what: String, reply: HttpReply): HttpReply =
        if (reply.code in OK) reply else throw StravaException(problem(reply.code), "$what: HTTP ${reply.code}")

    /** What [take] finds in a reply, which says so when it isn't there. */
    fun <T> read(what: String, take: () -> T): T =
        runCatching(take).getOrElse { throw StravaException(LinkProblem.Failed, "$what: unexpected reply", it) }

    private fun problem(code: Int) = when (code) {
        HttpURLConnection.HTTP_BAD_REQUEST, HttpURLConnection.HTTP_UNAUTHORIZED -> LinkProblem.WrongKeys
        HttpURLConnection.HTTP_FORBIDDEN -> LinkProblem.Refused
        else -> LinkProblem.Failed
    }

    companion object {
        private const val READ_MS = 30_000
        private val OK = 200..299

        /** [Web] over the app's HTTP. */
        fun http(userAgent: String) = Web { call ->
            val conn = Http.open(call.url, READ_MS, call.headers + ("User-Agent" to userAgent))
            try {
                // A redirect would send the keys on to another address.
                conn.instanceFollowRedirects = false
                call.body?.let { body ->
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.outputStream.use { it.write(body) }
                }
                val code = conn.responseCode
                HttpReply(code, Http.replyText(conn, code))
            } finally {
                conn.disconnect()
            }
        }
    }
}
