package org.openstrap.app.integrations.strava

import android.net.Uri
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.openstrap.app.integrations.FinishedWorkout
import org.openstrap.app.integrations.Integrations
import org.openstrap.app.integrations.Link
import org.openstrap.app.integrations.LinkProblem
import org.openstrap.app.integrations.SendProblem
import org.openstrap.app.integrations.SendResult
import org.openstrap.app.integrations.Vault
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.URLDecoder

private const val RETURN = "org.openstrap.app://localhost/strava"
private const val TOKENS = """{"access_token":"ACC","refresh_token":"REF","expires_at":1800000000}"""

/** Strava's sign-in, out and back, against what its authentication page says it answers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StravaIntegrationTest {
    private class Memory : Vault {
        var text: String? = null
        var broken = false
        var unreadable = false
        override fun read() = if (unreadable) throw IOException("busy") else text
        override fun write(text: String) {
            if (broken) throw IOException("full")
            this.text = text
        }
        override fun clear() {
            text = null
        }
    }

    private class Sent(call: HttpCall) {
        val url = call.url
        val headers = call.headers
        val body = call.body?.toString(Charsets.UTF_8)

        /** A form's fields. */
        val fields: Map<String, String>
            get() = body.orEmpty().split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
    }

    private val vault = Memory()
    private val sent = mutableListOf<Sent>()
    private var now = 1_799_990_000L
    private var answer: (String) -> HttpReply = { HttpReply(200, if (it.endsWith("/token")) TOKENS else "") }

    private fun TestScope.strava() = StravaIntegration(
        vault,
        StravaApi { call ->
            sent += Sent(call)
            answer(call.url)
        },
        RETURN, backgroundScope, StandardTestDispatcher(testScheduler), now = { now },
    ).also { runCurrent() }

    private suspend fun StravaIntegration.page(id: String = "123", secret: String = "shh"): Uri = Uri.parse(begin(id, secret))

    private fun back(state: String?, rest: String = "&code=CODE&scope=read,activity:write") = Uri.parse("$RETURN?state=$state$rest")

    @Test fun `Strava's page is asked for uploads only, and comes back to this app`() = runTest {
        val page = strava().page(" 123 ", " shh ")
        assertEquals("https://www.strava.com/oauth/mobile/authorize", page.buildUpon().clearQuery().build().toString())
        assertEquals("123", page.getQueryParameter("client_id"))
        assertEquals(RETURN, page.getQueryParameter("redirect_uri"))
        assertEquals("code", page.getQueryParameter("response_type"))
        assertEquals("activity:write", page.getQueryParameter("scope"))
        assertFalse("the secret never goes in an address", page.toString().contains("shh"))
    }

    @Test fun `coming back with a code signs in, and stays signed in after a restart`() = runTest {
        val strava = strava()
        assertEquals(Link.Off(), strava.link.value)
        val page = strava.page()
        strava.returned(back(page.getQueryParameter("state")))
        runCurrent()
        assertEquals(Link.On, strava.link.value)
        val token = sent.single()
        assertEquals("https://www.strava.com/oauth/token", token.url)
        assertEquals(
            mapOf("client_id" to "123", "client_secret" to "shh", "code" to "CODE", "grant_type" to "authorization_code"), token.fields,
        )
        assertEquals(Link.On, strava().link.value)
    }

    @Test fun `Android closing the app while Strava is open loses nothing`() = runTest {
        val state = strava().page().getQueryParameter("state")
        val again = strava()
        assertEquals(Link.Off(), again.link.value)
        again.returned(back(state))
        runCurrent()
        assertEquals(Link.On, again.link.value)
    }

    @Test fun `an address the app didn't ask for changes nothing`() = runTest {
        val strava = strava()
        strava.returned(back("made-up"))
        val state = strava.page().getQueryParameter("state")
        strava.returned(back("made-up"))
        strava.returned(Uri.parse(RETURN))
        runCurrent()
        assertTrue(sent.isEmpty())
        // The sign-in that was asked for still works, and only once.
        strava.returned(back(state))
        strava.returned(back(state))
        runCurrent()
        assertEquals(1, sent.size)
        assertEquals(Link.On, strava.link.value)
    }

    @Test fun `each way it can go wrong is told apart, and keeps no keys`() = runTest {
        suspend fun ends(
            rest: String = "&code=CODE&scope=read,activity:write", reply: (String) -> HttpReply = { HttpReply(200, TOKENS) },
        ): Link {
            answer = reply
            val strava = strava()
            strava.returned(back(strava.page().getQueryParameter("state"), rest))
            runCurrent()
            assertNull(vault.text)
            return strava.link.value
        }
        assertEquals(Link.Off(LinkProblem.Denied), ends("&error=access_denied"))
        assertEquals(Link.Off(LinkProblem.NoUpload), ends("&code=CODE&scope=read"))
        assertTrue("neither asks Strava for anything", sent.isEmpty())
        assertEquals(Link.Off(LinkProblem.WrongKeys), ends { HttpReply(401, """{"message":"Authorization Error"}""") })
        assertEquals(Link.Off(LinkProblem.WrongKeys), ends { HttpReply(400, "") })
        assertEquals(Link.Off(LinkProblem.Refused), ends { HttpReply(403, "") })
        assertEquals(Link.Off(LinkProblem.Failed), ends { HttpReply(500, "") })
        assertEquals(Link.Off(LinkProblem.Failed), ends { HttpReply(200, "<html>") })
        assertEquals(Link.Off(LinkProblem.Offline), ends { throw IOException("no network") })
    }

    @Test fun `keys that can't be kept don't open Strava`() = runTest {
        vault.broken = true
        val strava = strava()
        assertNull(strava.begin("123", "shh"))
        assertEquals(Link.Off(LinkProblem.Failed), strava.link.value)
    }

    @Test fun `disconnecting forgets the keys and tells Strava`() = runTest {
        val strava = strava()
        strava.returned(back(strava.page().getQueryParameter("state")))
        runCurrent()
        sent.clear()
        strava.disconnect()
        runCurrent()
        assertEquals(Link.Off(), strava.link.value)
        assertNull(vault.text)
        val revoke = sent.single()
        assertEquals("https://www.strava.com/oauth/revoke", revoke.url)
        assertEquals("REF", revoke.fields["token"])
        assertEquals("Basic MTIzOnNoaA==", revoke.headers["Authorization"])
    }

    @Test fun `disconnecting offline still forgets the keys, and says Strava wasn't told`() = runTest {
        val strava = strava()
        strava.returned(back(strava.page().getQueryParameter("state")))
        runCurrent()
        answer = { throw IOException("no network") }
        strava.disconnect()
        runCurrent()
        assertEquals(Link.Off(LinkProblem.StillAllowed), strava.link.value)
        assertNull(vault.text)
    }

    @Test fun `a return address finds its platform by name`() = runTest {
        val strava = strava()
        val all = Integrations(listOf(strava))
        assertEquals(RETURN, Integrations.returnAddress("org.openstrap.app", strava.id))
        val state = strava.page().getQueryParameter("state")
        all.returned(Uri.parse("org.openstrap.app://localhost/other?state=$state&code=CODE&scope=activity:write"))
        runCurrent()
        assertTrue(sent.isEmpty())
        all.returned(back(state))
        runCurrent()
        assertEquals(Link.On, strava.link.value)
    }

    private val workout = FinishedWorkout(1_799_980_000, 1_799_980_000, 1_799_980_600, 3, "Walk", heartRate = listOf(1_799_980_010L to 90))

    /** Signed in, with what was asked for so far forgotten, and Strava answering [uploads] to what follows, in turn. */
    private suspend fun TestScope.sending(vararg uploads: HttpReply, token: HttpReply = HttpReply(200, TOKENS)): StravaIntegration {
        val strava = strava()
        strava.returned(back(strava.page().getQueryParameter("state")))
        runCurrent()
        sent.clear()
        val left = ArrayDeque(uploads.toList())
        answer = { url -> if (url.endsWith("/token")) token else left.removeFirst() }
        return strava
    }

    private fun done(id: Long) = HttpReply(200, """{"id":7,"error":null,"status":"Your activity is ready.","activity_id":$id}""")
    private val working = HttpReply(201, """{"id":7,"error":null,"status":"Your activity is still being processed.","activity_id":null}""")
    private fun error(text: String, code: Int = 200) = HttpReply(code, """{"id":7,"error":"$text","activity_id":null}""")

    @Test fun `a workout is handed over, and waited for`() = runTest {
        val strava = sending(working, working, done(55))
        assertEquals(SendResult.Sent("https://www.strava.com/activities/55"), strava.send(workout))
        assertEquals(
            listOf("uploads", "uploads/7", "uploads/7").map { "https://www.strava.com/api/v3/$it" }, sent.map { it.url },
        )
        assertTrue(sent.all { it.headers["Authorization"] == "Bearer ACC" })
        val body = sent.first().body.orEmpty()
        assertTrue(sent.first().headers["Content-Type"].orEmpty().startsWith("multipart/form-data; boundary="))
        assertTrue(body.contains("name=\"sport_type\"\r\n\r\nWalk\r\n"))
        assertTrue(body.contains("name=\"external_id\"\r\n\r\nunstrap-1799980000\r\n"))
        assertNull("a check sends nothing", sent.last().body)
    }

    @Test fun `a workout Strava already has counts as sent`() = runTest {
        val twice = sending(working, error("unstrap.tcx duplicate of activity 21234316"))
        assertEquals(SendResult.Sent("https://www.strava.com/activities/21234316"), twice.send(workout))
        val linked = sending(error("x duplicate of <a href='/activities/99'>Walk</a>", code = 400))
        assertEquals(SendResult.Sent("https://www.strava.com/activities/99"), linked.send(workout))
    }

    @Test fun `one it can't read isn't tried again, one it has no time for is`() = runTest {
        assertEquals(SendResult.No(SendProblem.Rejected), sending(error("The file is malformed.")).send(workout))
        assertEquals(SendResult.No(SendProblem.Rejected), sending(HttpReply(400, "")).send(workout))
        assertEquals(SendResult.Later, sending(HttpReply(429, "")).send(workout))
        assertEquals(SendResult.Later, sending(HttpReply(503, "")).send(workout))
        assertEquals(SendResult.Later, sending(*Array(20) { working }).send(workout))
        val offline = sending()
        answer = { throw IOException("no network") }
        assertEquals(SendResult.Later, offline.send(workout))
        assertEquals("none of it signs out", Link.On, offline.link.value)
    }

    @Test fun `an access that ran out is renewed first, and the new one kept`() = runTest {
        val strava = sending(done(1), done(2), token = HttpReply(200, """{"access_token":"NEW","refresh_token":"REF2","expires_at":1900000000}"""))
        now = 1_800_000_000
        strava.send(workout)
        assertEquals("REF", sent.first().fields["refresh_token"])
        assertEquals("refresh_token", sent.first().fields["grant_type"])
        assertEquals("Bearer NEW", sent.last().headers["Authorization"])
        assertTrue(vault.text.orEmpty().contains("REF2"))
        sent.clear()
        strava.send(workout)
        assertEquals("not renewed again", 1, sent.size)
    }

    @Test fun `taking the permission back on Strava signs out`() = runTest {
        val refused = sending(HttpReply(401, ""), token = HttpReply(400, ""))
        assertEquals(SendResult.No(SendProblem.SignedOut), refused.send(workout))
        runCurrent()
        assertEquals(Link.Off(LinkProblem.Denied), refused.link.value)
        assertNull(vault.text)
        assertEquals("signed out, nothing is asked", SendResult.No(SendProblem.SignedOut), refused.send(workout))
    }

    @Test fun `an access ended early is renewed once`() = runTest {
        val strava = sending(HttpReply(401, ""), done(3))
        assertEquals(SendResult.Sent("https://www.strava.com/activities/3"), strava.send(workout))
        assertEquals(listOf("uploads", "token", "uploads"), sent.map { it.url.substringAfterLast('/') })
        assertEquals(Link.On, strava.link.value)
    }

    @Test fun `new tokens the phone couldn't save still work, and are saved later`() = runTest {
        val strava = sending(done(1), done(2), token = HttpReply(200, """{"access_token":"NEW","refresh_token":"REF2","expires_at":1900000000}"""))
        now = 1_800_000_000
        vault.broken = true
        assertEquals(SendResult.Sent("https://www.strava.com/activities/1"), strava.send(workout))
        assertFalse(vault.text.orEmpty().contains("REF2"))
        vault.broken = false
        assertEquals(SendResult.Sent("https://www.strava.com/activities/2"), strava.send(workout))
        assertTrue(vault.text.orEmpty().contains("REF2"))
        assertEquals("renewed once", 1, sent.count { it.url.endsWith("/token") })
    }

    @Test fun `two at once share one renewal`() = runTest {
        val strava = sending(done(1), done(2), token = HttpReply(200, """{"access_token":"NEW","refresh_token":"REF2","expires_at":1900000000}"""))
        now = 1_800_000_000
        listOf(1, 2).map { async { strava.send(workout) } }.awaitAll()
        assertEquals(1, sent.count { it.url.endsWith("/token") })
    }

    @Test fun `a refusal doesn't sign out`() = runTest {
        val strava = sending(HttpReply(403, ""))
        assertEquals(SendResult.Later, strava.send(workout))
        assertEquals(Link.On, strava.link.value)
        assertTrue(vault.text.orEmpty().contains("REF"))
    }

    @Test fun `keys that can't be read aren't taken for none`() = runTest {
        sending()
        vault.unreadable = true
        assertEquals(Link.Off(LinkProblem.Failed), strava().link.value)
        vault.unreadable = false
        assertEquals(Link.On, strava().link.value)
    }

    @Test fun `a name with quotes, lines and other alphabets goes as it is`() = runTest {
        val name = "\"Mañana\"\r\n--训练 & <b>"
        sending(done(1)).send(FinishedWorkout(1, 1, 60, 3, name))
        assertTrue(sent.single().body.orEmpty().contains("name=\"name\"\r\n\r\n$name\r\n--unstrap-"))
    }
}
