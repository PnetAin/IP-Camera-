package com.ipcamera.server

import android.content.Context
import android.util.Base64
import com.ipcamera.security.CredentialStore
import com.ipcamera.security.RateLimiter
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocketFactory

/**
 * HTTPS-only server. Every request must (1) come from a private/LAN address,
 * (2) not be rate-limited, and (3) carry valid HTTP Basic credentials.
 */
class CameraServer(
    port: Int,
    private val context: Context,
    private val creds: CredentialStore,
    sslFactory: SSLServerSocketFactory
) : NanoHTTPD(port) {

    private val limiter = RateLimiter()
    private val pool = Executors.newFixedThreadPool(MAX_CONNECTIONS, ThreadFactory { r ->
        Thread(r, "http-worker").apply { isDaemon = true }
    })
    private val handlers = java.util.Collections.synchronizedSet(mutableSetOf<ClientHandler>())

    init {
        val protocols = SSLContext.getDefault().supportedSSLParameters.protocols
            .filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
        makeSecure(sslFactory, protocols) // TLS 1.2+ only
        setAsyncRunner(object : AsyncRunner {
            override fun exec(code: ClientHandler) { handlers.add(code); pool.execute(code) }
            override fun closed(clientHandler: ClientHandler) { handlers.remove(clientHandler) }
            override fun closeAll() { handlers.toList().forEach { it.close() }; pool.shutdownNow() }
        })
    }

    override fun serve(session: IHTTPSession): Response {
        val ip = session.remoteIpAddress.orEmpty().substringBefore('%')

        if (!isLanAddress(ip)) return secure(text(Response.Status.FORBIDDEN, "Forbidden"))
        if (session.method != Method.GET && session.method != Method.HEAD)
            return secure(text(Response.Status.METHOD_NOT_ALLOWED, "Method not allowed"))

        val wait = limiter.retryAfterMs(ip)
        if (wait > 0) {
            return secure(text(TooManyRequests, "Too many failed attempts")
                .apply { addHeader("Retry-After", ((wait + 999) / 1000).toString()) })
        }

        val header = session.headers["authorization"]
        when (authenticate(header)) {
            Auth.OK -> limiter.recordSuccess(ip)
            Auth.MISSING -> return secure(challenge())
            Auth.BAD -> { limiter.recordFailure(ip); return secure(challenge()) }
        }

        return secure(when (session.uri) {
            "/", "/index.html" -> viewer()
            "/stream.mjpg" -> stream()
            "/snapshot.jpg" -> snapshot()
            else -> text(Response.Status.NOT_FOUND, "Not found")
        })
    }

    private enum class Auth { OK, MISSING, BAD }

    private fun authenticate(header: String?): Auth {
        if (header == null || !header.startsWith("Basic ", ignoreCase = true)) return Auth.MISSING
        val decoded = runCatching {
            String(Base64.decode(header.substring(6).trim(), Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull() ?: return Auth.BAD
        val i = decoded.indexOf(':')
        if (i < 0) return Auth.BAD
        return if (creds.verify(decoded.substring(0, i), decoded.substring(i + 1), header)) Auth.OK else Auth.BAD
    }

    private fun challenge() = text(Response.Status.UNAUTHORIZED, "Authentication required")
        .apply { addHeader("WWW-Authenticate", "Basic realm=\"IP Camera\", charset=\"UTF-8\"") }

    private fun viewer(): Response {
        val html = context.assets.open("viewer.html").use { it.readBytes() }
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", ByteArrayInputStream(html), html.size.toLong())
    }

    private fun stream(): Response {
        if (FrameHub.viewers.get() >= MAX_STREAMS) return text(Unavailable, "Too many viewers")
        return newChunkedResponse(Response.Status.OK, "multipart/x-mixed-replace; boundary=${MjpegStream.BOUNDARY}", MjpegStream())
    }

    private fun snapshot(): Response {
        FrameHub.demand()
        val frame = FrameHub.fresh(maxAgeMs = 500, timeoutMs = 4_000) ?: return text(Unavailable, "Camera not ready")
        return newFixedLengthResponse(Response.Status.OK, "image/jpeg", ByteArrayInputStream(frame.jpeg), frame.jpeg.size.toLong())
    }

    private fun text(status: Response.IStatus, body: String) =
        newFixedLengthResponse(status, "text/plain; charset=utf-8", body)

    private fun secure(r: Response): Response = r.apply {
        addHeader("Cache-Control", "no-store")
        addHeader("X-Content-Type-Options", "nosniff")
        addHeader("X-Frame-Options", "DENY")
        addHeader("Referrer-Policy", "no-referrer")
        addHeader("Cross-Origin-Resource-Policy", "same-origin")
        addHeader("Strict-Transport-Security", "max-age=31536000")
        addHeader("Content-Security-Policy", "default-src 'none'; img-src 'self'; style-src 'unsafe-inline'; frame-ancestors 'none'")
    }

    private object TooManyRequests : Response.IStatus {
        override fun getDescription() = "429 Too Many Requests"
        override fun getRequestStatus() = 429
    }
    private object Unavailable : Response.IStatus {
        override fun getDescription() = "503 Service Unavailable"
        override fun getRequestStatus() = 503
    }

    companion object {
        const val MAX_CONNECTIONS = 16
        const val MAX_STREAMS = 4

        /** Loopback, RFC1918, link-local, IPv6 ULA. Rejects anything routable from the internet. */
        fun isLanAddress(ip: String): Boolean = runCatching {
            val a = InetAddress.getByName(ip) // numeric literal only, no DNS lookup
            a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress ||
                (a.address.size == 16 && (a.address[0].toInt() and 0xfe) == 0xfc)
        }.getOrDefault(false)
    }
}
