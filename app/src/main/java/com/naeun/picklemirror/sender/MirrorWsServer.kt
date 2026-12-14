package com.naeun.picklemirror.sender

import android.util.Base64
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 외부 라이브러리 없이 구현한 최소 WebSocket 서버.
 *
 * - 접속하면 서버 → 클라이언트로 JPEG 프레임(바이너리)을 보낸다.
 * - 클라이언트 → 서버 텍스트(JSON) 명령을 그대로 onText 로 넘긴다.
 * - 핑/퐁과 닫기 프레임만 처리하면 되므로 프래그먼트·확장은 다루지 않는다.
 *
 * WebSocket 업그레이드가 아닌 일반 HTTP 요청도 받는다 (외부 에이전트가 curl 로 부르는 용도):
 *  - `GET /wake`   → onWake("http") 로 화면 켜기·잠금 해제 → {"ok":true,"msg":"woken"}
 *  - `GET /health` → 상태 확인 {"ok":true,...}
 *  - `GET /`       → {"ok":true}
 */
class MirrorWsServer(
    private val port: Int,
    private val onCountChanged: (Int) -> Unit,
    private val onConnected: () -> Unit,
    private val onText: (String) -> Unit,
    private val onWake: (String) -> Unit = {}
) {

    companion object {
        private const val TAG = "PickleMirrorWs"
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    }

    private inner class Client(val socket: Socket, private val out: OutputStream) {
        private val lock = Any()

        @Synchronized
        fun send(opcode: Int, payload: ByteArray) {
            try {
                val header: ByteArray
                val len = payload.size
                when {
                    len < 126 -> header = byteArrayOf(
                        (0x80 or opcode).toByte(),
                        len.toByte()
                    )
                    len < 65536 -> header = byteArrayOf(
                        (0x80 or opcode).toByte(),
                        126.toByte(),
                        (len shr 8).toByte(),
                        (len and 0xFF).toByte()
                    )
                    else -> {
                        header = ByteArray(10)
                        header[0] = (0x80 or opcode).toByte()
                        header[1] = 127.toByte()
                        val l = len.toLong()
                        for (i in 0 until 8) {
                            header[2 + i] = ((l shr (56 - 8 * i)) and 0xFF).toByte()
                        }
                    }
                }
                synchronized(lock) {
                    out.write(header)
                    out.write(payload)
                    out.flush()
                }
            } catch (e: Exception) {
                close()
            }
        }

        fun sendText(text: String) = send(0x1, text.toByteArray(Charsets.UTF_8))

        fun close() {
            try {
                socket.close()
            } catch (e: Exception) {
                // 이미 닫힘
            }
        }
    }

    private class Frame(val opcode: Int, val payload: ByteArray)

    private val clients = CopyOnWriteArrayList<Client>()

    @Volatile
    private var lastReportedCount = -1

    /** 클라이언트 수가 '바뀔 때만' 콜백한다 (프레임마다 알림을 갱신하지 않도록). */
    private fun reportCount() {
        val n = clients.size
        if (n != lastReportedCount) {
            lastReportedCount = n
            onCountChanged(n)
        }
    }

    @Volatile
    private var running = false

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    val clientCount: Int
        get() = clients.size

    fun start() {
        if (running) return
        running = true
        acceptThread = Thread {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(port))
                serverSocket = ss
                Log.i(TAG, "listening on $port")
                while (running) {
                    val socket = try {
                        ss.accept()
                    } catch (e: Exception) {
                        break
                    }
                    Thread { handle(socket) }.apply {
                        isDaemon = true
                        name = "ws-client"
                        start()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "server start failed on port $port", e)
            }
        }.apply {
            isDaemon = true
            name = "ws-accept"
            start()
        }
    }

    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (e: Exception) {
            // 무시
        }
        serverSocket = null
        for (c in clients) c.close()
        clients.clear()
        reportCount()
    }

    fun broadcastJpeg(jpeg: ByteArray) {
        if (clients.isEmpty()) return
        for (c in clients) {
            if (!c.socket.isConnected || c.socket.isClosed) {
                clients.remove(c)
                continue
            }
            c.send(0x2, jpeg)
        }
        reportCount()
    }

    fun sendTextToAll(text: String) {
        for (c in clients) c.sendText(text)
    }

    // ------------------------------------------------------------ 내부

    private fun handle(socket: Socket) {
        var client: Client? = null
        try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())

            val request = readHandshake(input)
            if (request == null) {
                socket.close()
                return
            }
            // 업그레이드 요청이 아니면 단발 HTTP 로 응답하고 소켓을 닫는다.
            if (!isWebSocketUpgrade(request)) {
                handleHttp(output, request.lineSequence().firstOrNull().orEmpty())
                socket.close()
                return
            }
            val key = request.lineSequence()
                .firstOrNull { it.lowercase().startsWith("sec-websocket-key:") }
                ?.substringAfter(":")?.trim()
            if (key.isNullOrBlank()) {
                socket.close()
                return
            }
            val digest = MessageDigest.getInstance("SHA-1")
                .digest((key + WS_GUID).toByteArray(Charsets.UTF_8))
            val accept = Base64.encodeToString(digest, Base64.NO_WRAP)
            val response = "HTTP/1.1 101 Switching Protocols\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Accept: $accept\r\n\r\n"
            output.write(response.toByteArray(Charsets.UTF_8))
            output.flush()

            val c = Client(socket, output)
            client = c
            clients.add(c)
            reportCount()
            onConnected()

            loop@ while (running) {
                val frame = readFrame(input) ?: break@loop
                when (frame.opcode) {
                    0x1 -> onText(String(frame.payload, Charsets.UTF_8))
                    0x9 -> c.send(0xA, frame.payload)   // ping -> pong
                    0x8 -> break@loop                    // close
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "client ended: ${e.message}")
        } finally {
            client?.let { clients.remove(it) }
            reportCount()
            try {
                socket.close()
            } catch (e: Exception) {
                // 무시
            }
        }
    }

    // ------------------------------------------------------------ HTTP (일반 요청)

    /** 요청 헤더에 WebSocket 업그레이드가 들어 있는지. */
    private fun isWebSocketUpgrade(request: String): Boolean {
        var upgrade = false
        var key = false
        for (line in request.lineSequence()) {
            val l = line.lowercase()
            if (l.startsWith("upgrade:") && l.contains("websocket")) upgrade = true
            if (l.startsWith("sec-websocket-key:")) key = true
        }
        return upgrade && key
    }

    /**
     * 단발 HTTP 요청 처리. `GET /wake` 는 화면 깨우기·잠금 해제를 실행한 뒤 결과를 돌려준다.
     * 응답이 끝나면 호출한 쪽이 소켓을 닫는다.
     */
    private fun handleHttp(output: OutputStream, requestLine: String) {
        val parts = requestLine.trim().split(" ")
        val method = parts.getOrNull(0)?.uppercase().orEmpty()
        val rawPath = parts.getOrNull(1).orEmpty()
        val path = rawPath.substringBefore('?').substringBefore('#').ifBlank { "/" }

        val (code, reason, body) = when {
            method != "GET" && method != "HEAD" ->
                Triple(405, "Method Not Allowed", "{\"ok\":false,\"error\":\"use GET\"}")
            path == "/wake" -> {
                try {
                    onWake("http")
                } catch (e: Exception) {
                    Log.w(TAG, "http wake failed", e)
                }
                Triple(200, "OK", "{\"ok\":true,\"msg\":\"woken\"}")
            }
            path == "/health" ->
                Triple(200, "OK", "{\"ok\":true,\"listening\":true,\"clients\":${clients.size}}")
            path == "/" ->
                Triple(200, "OK", "{\"ok\":true,\"service\":\"pickle-mirror\"}")
            else ->
                Triple(404, "Not Found", "{\"ok\":false,\"error\":\"not found\"}")
        }

        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Connection: close\r\n\r\n"
        try {
            output.write(head.toByteArray(Charsets.UTF_8))
            if (method != "HEAD") output.write(bytes)
            output.flush()
        } catch (e: Exception) {
            Log.d(TAG, "http response failed: ${e.message}")
        }
        Log.i(TAG, "http $method $path -> $code")
    }

    private fun readHandshake(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var state = 0
        while (buf.size() < 16384) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            state = when {
                state == 0 && b == 13 -> 1
                state == 1 && b == 10 -> 2
                state == 2 && b == 13 -> 3
                state == 3 && b == 10 -> return String(buf.toByteArray(), Charsets.UTF_8)
                b == 13 -> 1
                else -> 0
            }
        }
        return null
    }

    private fun readFrame(input: InputStream): Frame? {
        val b0 = input.read()
        if (b0 < 0) return null
        val b1 = input.read()
        if (b1 < 0) return null

        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        var len = (b1 and 0x7F).toLong()

        if (len == 126L) {
            val hi = input.read()
            val lo = input.read()
            if (hi < 0 || lo < 0) return null
            len = ((hi shl 8) or lo).toLong()
        } else if (len == 127L) {
            var l = 0L
            for (i in 0 until 8) {
                val b = input.read()
                if (b < 0) return null
                l = (l shl 8) or b.toLong()
            }
            len = l
        }
        if (len < 0 || len > 4L * 1024 * 1024) return null

        val mask = if (masked) ByteArray(4).also { if (!readFully(input, it)) return null } else null
        val payload = ByteArray(len.toInt())
        if (!readFully(input, payload)) return null
        if (mask != null) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            }
        }
        return Frame(opcode, payload)
    }

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var read = 0
        while (read < buf.size) {
            val n = input.read(buf, read, buf.size - read)
            if (n <= 0) return false
            read += n
        }
        return true
    }
}
