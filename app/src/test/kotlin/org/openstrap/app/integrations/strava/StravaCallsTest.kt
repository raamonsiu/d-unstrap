package org.openstrap.app.integrations.strava

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress

/** The calls as they really go out, to a server on this computer. */
class StravaCallsTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val asked = mutableListOf<String>()
    private val web = StravaCalls.http("unstrap/test")
    private val at get() = "http://127.0.0.1:${server.address.port}"

    @Before fun start() {
        server.createContext("/") { x ->
            val body = x.requestBody.readBytes().toString(Charsets.UTF_8)
            asked += "${x.requestMethod} ${x.requestURI} ${x.requestHeaders.getFirst("Authorization")} $body"
            val moved = x.requestURI.path == "/moved"
            if (moved) x.responseHeaders.add("Location", "$at/elsewhere")
            val reply = "até ya".toByteArray()
            x.sendResponseHeaders(if (moved) 302 else if (x.requestURI.path == "/no") 401 else 201, reply.size.toLong())
            x.responseBody.use { it.write(reply) }
        }
        server.start()
    }

    @After fun stop() = server.stop(0)

    @Test fun `a body is posted whole, and none is a question`() {
        val reply = web.call(HttpCall("$at/a", mapOf("Authorization" to "Bearer x"), "Mañana × 10".toByteArray()))
        assertEquals(201, reply.code)
        assertEquals("até ya", reply.text)
        web.call(HttpCall("$at/b", emptyMap()))
        assertEquals(listOf("POST /a Bearer x Mañana × 10", "GET /b null "), asked)
    }

    @Test fun `a refusal is read, and a redirect doesn't take the keys along`() {
        val refused = web.call(HttpCall("$at/no", emptyMap(), ByteArray(0)))
        assertEquals(401, refused.code)
        assertEquals("até ya", refused.text)
        assertEquals(302, web.call(HttpCall("$at/moved", mapOf("Authorization" to "Bearer x"), ByteArray(3))).code)
        assertEquals(2, asked.size)
    }
}
