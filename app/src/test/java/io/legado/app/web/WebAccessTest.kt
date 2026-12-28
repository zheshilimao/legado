package io.legado.app.web

import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

class WebAccessTest {
    private val host = "127.0.0.1:1122"
    private val origin = "http://$host"

    private fun request(
        path: String,
        method: Method = Method.GET,
        extra: Map<String, String> = emptyMap(),
        parameters: Map<String, List<String>> = emptyMap(),
    ): IHTTPSession {
        val headers = mapOf("host" to host) + extra
        return Mockito.mock(IHTTPSession::class.java).apply {
            Mockito.`when`(getMethod()).thenReturn(method)
            Mockito.`when`(getUri()).thenReturn(path)
            Mockito.`when`(getParameters()).thenReturn(parameters)
            Mockito.`when`(getHeaders()).thenReturn(headers)
        }
    }

    @Test
    fun `allows same host requests and localhost alias`() {
        val access = WebAccess("127.0.0.1", 1122)
        for (path in listOf("/", "/vue/index.html", "/getBookshelf", "/saveBookSource")) {
            assertNull(path, access.check(request(path)))
        }
        assertNull(access.check(request("/", extra = mapOf("host" to "localhost:1122"))))
        assertNull(access.check(request("/saveBook", Method.POST, mapOf("origin" to origin))))
        assertNull(access.check(request("/saveBook", Method.POST, mapOf("origin" to "https://$host"))))
    }

    @Test
    fun `rejects foreign hosts ports and origins`() {
        val access = WebAccess("127.0.0.1", 1122)
        val badHeaders = listOf(
            mapOf("host" to "other:1122"),
            mapOf("host" to "127.0.0.1:1123"),
            mapOf("origin" to "null"),
            mapOf("origin" to "http://$host.other"),
            mapOf("origin" to "http://other:1122"),
        )
        for (bad in badHeaders) {
            val response = access.check(request("/saveBook", Method.POST, bad))
            assertEquals(bad.toString(), Status.FORBIDDEN, response?.status)
        }
    }

    @Test
    fun `allows cross site navigation only for root document`() {
        val access = WebAccess("127.0.0.1", 1122)
        val crossSite = mapOf("sec-fetch-site" to "cross-site")
        val navigation = crossSite + ("sec-fetch-dest" to "document")

        assertNull(access.check(request("/", extra = navigation)))
        assertEquals(Status.FORBIDDEN, access.check(request("/", extra = crossSite))?.status)
        assertEquals(
            Status.FORBIDDEN,
            access.check(request("/", Method.POST, navigation))?.status
        )
        assertEquals(
            Status.FORBIDDEN,
            access.check(
                request("/", extra = navigation, parameters = mapOf("a" to listOf("1")))
            )?.status
        )
        assertEquals(
            Status.FORBIDDEN,
            access.check(request("/getBookshelf", extra = navigation))?.status
        )
        assertEquals(
            Status.FORBIDDEN,
            access.check(request("/saveBook", Method.POST, crossSite + ("origin" to origin)))?.status
        )
    }

    @Test
    fun `websocket requires legado protocol and socket port host`() {
        val access = WebAccess("127.0.0.1", 1122)
        val socketHeaders = mapOf("host" to "127.0.0.1:1123", "origin" to origin)
        fun socket(protocol: String?) = request(
            "/rssSourceDebug",
            extra = socketHeaders + (if (protocol != null) mapOf("sec-websocket-protocol" to protocol) else emptyMap())
        )

        assertNull(access.check(socket("legado"), socket = true))
        assertNull(access.check(socket("legado, other"), socket = true))
        assertEquals(Status.FORBIDDEN, access.check(socket("other"), socket = true)?.status)
        assertEquals(Status.FORBIDDEN, access.check(socket(null), socket = true)?.status)
        assertEquals(Status.FORBIDDEN, access.check(socket("legado.token.abc"), socket = true)?.status)
        assertEquals(
            Status.FORBIDDEN,
            access.check(
                request(
                    "/rssSourceDebug",
                    extra = mapOf("host" to host, "sec-websocket-protocol" to "legado")
                ),
                socket = true
            )?.status
        )
        assertEquals(
            Status.FORBIDDEN,
            access.check(
                request(
                    "/rssSourceDebug",
                    extra = socketHeaders + mapOf(
                        "sec-websocket-protocol" to "legado",
                        "origin" to "http://127.0.0.1:1123"
                    )
                ),
                socket = true
            )?.status
        )
    }

    @Test
    fun `closed access forbids every request`() {
        val access = WebAccess("127.0.0.1", 1122)
        access.close()
        val response = access.check(request("/"))
        assertEquals(Status.FORBIDDEN, response?.status)
        assertTrue(requireNotNull(response).mimeType.contains("application/json"))
        assertEquals("no-store", response!!.getHeader("Cache-Control"))
        assertEquals("same-origin", response.getHeader("Referrer-Policy"))
    }
}
