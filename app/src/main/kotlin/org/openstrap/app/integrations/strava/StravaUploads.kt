package org.openstrap.app.integrations.strava

import org.json.JSONObject
import java.net.HttpURLConnection
import java.util.UUID

/** What became of an upload: Strava works on it a moment, then it is an [activity] or an [error]. */
class StravaUpload(val id: Long, val activity: Long?, val error: String?)

/** Giving Strava workouts, as its uploads page has it. Every call blocks. */
class StravaUploads(private val calls: StravaCalls) {
    /** Hands [file] over. A file Strava turns down at once comes back as an upload with an error. */
    fun upload(access: String, file: StravaFile): StravaUpload {
        val fields = listOfNotNull(
            "data_type" to file.type, "sport_type" to file.sport, "name" to file.name, "external_id" to file.externalId,
            file.description?.let { "description" to it },
        )
        val mark = "unstrap-${UUID.randomUUID()}"
        val body = buildString {
            fields.forEach { (name, value) ->
                append("--$mark\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n").append(value).append("\r\n")
            }
            append("--$mark\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${file.externalId}.${file.type}\"\r\n")
            append("Content-Type: application/octet-stream\r\n\r\n").append(file.content).append("\r\n--$mark--\r\n")
        }
        val headers = bearer(access) + ("Content-Type" to "multipart/form-data; boundary=$mark")
        val reply = calls.send("upload", HttpCall("$API/uploads", headers, body.toByteArray()))
        if (reply.code in TURNED_DOWN) return StravaUpload(0, null, error(reply.text) ?: "HTTP ${reply.code}")
        return uploadOf("upload", reply)
    }

    /** How the upload [id] is going. */
    fun check(access: String, id: Long): StravaUpload =
        uploadOf("check", calls.send("check", HttpCall("$API/uploads/$id", bearer(access))))

    private fun uploadOf(what: String, reply: HttpReply): StravaUpload {
        val text = calls.checked(what, reply).text
        return calls.read(what) {
            val json = JSONObject(text)
            StravaUpload(json.getLong("id"), json.optLong("activity_id").takeIf { it > 0 }, error(text))
        }
    }

    private fun error(text: String): String? = runCatching {
        JSONObject(text).run { if (isNull("error")) null else optString("error").ifEmpty { null } }
    }.getOrNull()

    private fun bearer(access: String) = mapOf("Authorization" to "Bearer $access")

    companion object {
        /** Strava moves this to another address some day after 4 January 2027, and has given the old one no end yet. */
        private const val API = "$STRAVA/api/v3"

        /** The statuses for a file Strava can't use, as against one it has no time for or won't take from this account. */
        private val TURNED_DOWN = setOf(HttpURLConnection.HTTP_BAD_REQUEST, HttpURLConnection.HTTP_ENTITY_TOO_LARGE, 422)

        /** The page of an [activity], or the person's list of them when Strava didn't say which. */
        fun activityPage(activity: Long?): String = if (activity == null) "$STRAVA/athlete/training" else "$STRAVA/activities/$activity"
    }
}
