package com.naeun.picklemirror

import com.naeun.picklemirror.sender.MirrorWsServer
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
        wakeCount: IntArray? = null
    ): MirrorWsServer {
        val server = MirrorWsServer(
            port = port,
            onCountChanged = {},
            onConnected = {},
            onText = {},
            onWake = { wakeCount?.set(0, (wakeCount[0]) + 1) },
            statusProvider = statusProvider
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
}
