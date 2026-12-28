package io.legado.app.web.socket

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoWSD
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope

internal abstract class AuthenticatedWebSocket(
    request: NanoHTTPD.IHTTPSession,
) : NanoWSD.WebSocket(request), CoroutineScope by MainScope() {

    final override fun onOpen() {
        onConnected()
    }

    final override fun onMessage(message: NanoWSD.WebSocketFrame) {
        if (isOpen) onRequest(message)
    }

    protected abstract fun onConnected()
    protected abstract fun onRequest(message: NanoWSD.WebSocketFrame)
}
