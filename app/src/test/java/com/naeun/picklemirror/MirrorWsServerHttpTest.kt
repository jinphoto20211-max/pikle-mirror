package com.naeun.picklemirror

import com.naeun.picklemirror.sender.HttpRequest
import com.naeun.picklemirror.sender.HttpResponse
import com.naeun.picklemirror.sender.MirrorWsServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * v0.2.2: 송신기 HTTP API — `GET /status` 가 statusProvider JSON 을 그대로 돌려주고,
 * 기존 `/health`·`/wake`·404·405 가 그대로 동작하는지 실제 소켓으로 확인한다.
 */
class MirrorWsServerHttpTest {

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun startServer(
        port: Int,
        statusProvider: (() -> String)? = null,
        wakeCount: IntArray? = null,
        httpHandler: ((HttpRequest) -> HttpResponse?)? = null
    ): MirrorWsServer {
        val server = MirrorWsServer(
            port = port,
            onCountChanged = {},
            onConnected = {},
            onText = {},
            onWake = { wakeCount?.set(0, (wakeCount[0]) + 1) },
            statusProvider = statusProvider,
            httpHandler = httpHandler
        )
        server.start()
        // accept 스레드가 포트를 바인딩할 때까지 잠깐 기다린다
        val deadline = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < deadline) {
            try {
                Socket().use { s -> s.connect(InetSocketAddress("127.0.0.1", port), 200) }
                break
            } catch (e: Exception) {
                Thread.sleep(30)
            }
        }
        return server
    }

    private fun request(port: Int, rawRequest: String): String {
        Socket().use { socket ->
            socket.soTimeout = 3000
            socket.connect(InetSocketAddress("127.0.0.1", port), 1500)
            socket.getOutputStream().write(rawRequest.toByteArray(Charsets.UTF_8))
            socket.getOutputStream().flush()
            val out = StringBuilder()
            val buf = ByteArray(4096)
            while (true) {
                val n = socket.getInputStream().read(buf)
                if (n <= 0) break
                out.append(String(buf, 0, n, Charsets.UTF_8))
            }
            return out.toString()
        }
    }

    private fun get(port: Int, path: String): String =
        request(port, "GET $path HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")

    @Test
    fun statusReturnsProviderJson() {
        val port = freePort()
        val body = """{"ok":true,"service":"pickle-mirror","version":"0.2.2","listening":true,"clients":0,"permissions":{"accessibility":true}}"""
        val server = startServer(port, statusProvider = { body })
        try {
            val response = get(port, "/status")
            assertTrue("200 OK 여야 한다:\n$response", response.startsWith("HTTP/1.1 200 OK"))
            assertTrue("JSON 본문이 그대로 와야 한다:\n$response", response.endsWith(body))
            assertTrue(response.contains("application/json"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun statusFallsBackWhenProviderIsMissingOrThrows() {
        val port = freePort()
        val server = startServer(port, statusProvider = { throw IllegalStateException("boom") })
        try {
            val response = get(port, "/status")
            assertTrue(response.startsWith("HTTP/1.1 200 OK"))
            assertTrue("실패 시 최소 상태 JSON:\n$response", response.contains("""{"ok":true,"listening":true,"clients":0}"""))
        } finally {
            server.stop()
        }

        val port2 = freePort()
        val server2 = startServer(port2, statusProvider = null)
        try {
            val response = get(port2, "/status")
            assertTrue(response.startsWith("HTTP/1.1 200 OK"))
            assertTrue(response.contains("""{"ok":true,"listening":true,"clients":0}"""))
        } finally {
            server2.stop()
        }
    }

    @Test
    fun existingHttpEndpointsStillWork() {
        val port = freePort()
        val wakes = intArrayOf(0)
        val server = startServer(port, wakeCount = wakes)
        try {
            val health = get(port, "/health")
            assertTrue(health.startsWith("HTTP/1.1 200 OK"))
            assertTrue(health.contains("""{"ok":true,"listening":true,"clients":0}"""))

            val wake = get(port, "/wake")
            assertTrue(wake.startsWith("HTTP/1.1 200 OK"))
            assertTrue(wake.contains("woken"))
            assertTrue("onWake 가 한 번 불려야 한다", wakes[0] == 1)

            val root = get(port, "/")
            assertTrue(root.startsWith("HTTP/1.1 200 OK"))
            assertTrue(root.contains("pickle-mirror"))

            val missing = get(port, "/nope")
            assertTrue(missing.startsWith("HTTP/1.1 404 Not Found"))

            val post = request(port, "POST /status HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
            assertTrue(post.startsWith("HTTP/1.1 405 Method Not Allowed"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun statusIgnoresQueryString() {
        val port = freePort()
        val server = startServer(port, statusProvider = { """{"ok":true,"probe":"q"}""" })
        try {
            val response = get(port, "/status?pretty=1")
            assertTrue(response.startsWith("HTTP/1.1 200 OK"))
            assertTrue(response.contains("""{"ok":true,"probe":"q"}"""))
        } finally {
            server.stop()
        }
    }

    @Test
    fun httpHandlerReceivesPostBodyQueryAndCanFallBackToLegacy() {
        val port = freePort()
        val seen = mutableListOf<HttpRequest>()
        val server = startServer(port, wakeCount = null, httpHandler = { req ->
            seen += req
            when (req.path) {
                "/displays/create" -> {
                    if (req.method != "POST") HttpResponse.json(405, "{\"ok\":false,\"error\":\"use POST\"}")
                    else HttpResponse.json(200, "{\"ok\":true,\"echo\":" + req.body + ",\"q\":\"" + req.query["x"] + "\"}")
                }
                "/displays/screenshot" ->
                    HttpResponse.raw(200, byteArrayOf(9, 8, 7), "image/jpeg")
                else -> null
            }
        })
        try {
            val body = "{\"width\":720}"
            val post = request(
                port,
                "POST /displays/create?x=1 HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\n" +
                    "Content-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n" + body
            )
            assertTrue("POST 응답:\n$post", post.startsWith("HTTP/1.1 200 OK"))
            assertTrue("본문이 그대로 전달돼야 한다:\n$post", post.contains(body))
            assertTrue("쿼리 파싱", post.contains("\"q\":\"1\""))
            assertTrue("CORS 헤더", post.contains("Access-Control-Allow-Origin: *"))
            val saved = seen.first { it.path == "/displays/create" }
            assertEquals("POST", saved.method)
            assertEquals("1", saved.query["x"])
            assertEquals("application/json", saved.header("Content-Type"))

            val shot = get(port, "/displays/screenshot?displayId=2")
            assertTrue(shot.startsWith("HTTP/1.1 200 OK"))
            assertTrue("raw 응답 Content-Type", shot.contains("Content-Type: image/jpeg"))
            assertTrue(seen.any { it.path == "/displays/screenshot" && it.query["displayId"] == "2" })

            // handler 가 null 을 준 경로는 기존 /health 처리로 넘어간다
            val health = get(port, "/health")
            assertTrue(health.startsWith("HTTP/1.1 200 OK"))
            assertTrue(health.contains("\"listening\":true"))
        } finally {
            server.stop()
        }
    }
}
