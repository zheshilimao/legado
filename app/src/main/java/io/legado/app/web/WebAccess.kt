package io.legado.app.web

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import fi.iki.elonen.NanoHTTPD.Response.Status

internal class WebAccess(
    val address: String,
    val port: Int,
) {
    private val hosts = if (address == "127.0.0.1") setOf(address, "localhost") else setOf(address)
    @Volatile
    private var closed = false

    fun close() {
        closed = true
    }

    fun check(session: IHTTPSession, socket: Boolean = false): Response? {
        if (closed) return forbidden()
        val headers = session.headers
        val host = headers["host"]?.lowercase()
        val targetPort = if (socket) port + 1 else port
        val name = hosts.firstOrNull { host == "$it:$targetPort" } ?: return forbidden()
        val origin = headers["origin"]
        if (origin != null && origin != "http://$name:$port" && origin != "https://$name:$port") {
            return forbidden()
        }
        val isRootDocument = !socket &&
            session.uri == "/" &&
            session.parameters.isEmpty() &&
            session.method == Method.GET &&
            headers["sec-fetch-dest"] == "document"
        if (headers["sec-fetch-site"] == "cross-site" && !isRootDocument) {
            return forbidden()
        }
        if (socket) {
            val protocols = headers["sec-websocket-protocol"]
                ?.split(',')
                ?.map { it.trim() }
                .orEmpty()
            if ("legado" !in protocols) return forbidden()
        }
        return null
    }

    fun forbidden() = error(Status.FORBIDDEN, "禁止访问")

    private fun error(status: Status, message: String) =
        response(status, "application/json", """{"isSuccess":false,"errorMsg":"$message"}""")

    private fun response(status: Status, mime: String, text: String) =
        NanoHTTPD.newFixedLengthResponse(status, "$mime; charset=utf-8", text).apply {
            addHeader("Cache-Control", "no-store")
            addHeader("Referrer-Policy", "same-origin")
            addHeader("X-Content-Type-Options", "nosniff")
            closeConnection(true)
        }
}
