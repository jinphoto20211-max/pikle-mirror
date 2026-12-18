package com.naeun.picklemirror.sender

import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.naeun.picklemirror.proto.WireProtocol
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
 * 외부 라이브러리 없이 구현한 최소 WebSocket 서버 (포트 8765).
 *
 * 0.2.0 부터 바이너리 프레임은 [WireProtocol] 규격을 쓴다:
 *  - `0x01` + JPEG (예전 v0.1.5 뷰어는 헤더 없는 raw JPEG 만 알아본다 → 새 뷰어는 둘 다 처리)
 *  - `0x02` + SPS/PPS (H.264 설정)
 *  - `0x03` + flags + pts + 접근 단위 (H.264 IDR/P)
 *
 * - 클라이언트 → 서버 텍스트(JSON) 명령은 그대로 onText 로 넘긴다.
 * - 핑/퐁과 닫기 프레임만 처리하면 되므로 프래그먼트·확장은 다루지 않는다.
 *
 * WebSocket 업그레이드가 아닌 일반 HTTP 요청도 받는다 (외부 에이전트가 curl 로 부르는 용도):
 *  - `GET /wake`   → onWake("http") 로 화면 켜기·잠금 해제 → {"ok":true,"msg":"woken"}
 *  - `GET /health` → 상태 확인 {"ok":true,...}
 *  - `GET /status` → v0.2.2: 권한·연결·스트리밍 상태 JSON ([statusProvider] 가 만들어 준다)
 *  - `GET /`       → {"ok":true}
 *
 * v0.3.0-poc: [httpHandler] 를 주면 GET/POST 본문·쿼리·헤더를 파싱해 먼저 넘긴다(가상화면 HTTP API).
 * 처리하지 않으면(null) 위 기존 엔드포인트로 넘어간다.
 */
class MirrorWsServer(
    private val port: Int,
    private val onCountChanged: (Int) -> Unit,
    private val onConnected: (Client) -> Unit,
    private val onText: (String) -> Unit,
    private val onWake: (String) -> Unit = {},
    private val statusProvider: (() -> String)? = null,
    private val httpHandler: ((HttpRequest) -> HttpResponse?)? = null,
    private val onListenError: ((String) -> Unit)? = null
) {

    companion object {
        private const val TAG = "PickleMirrorWs"
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        /** 접속 1명이 이 시간 이상 막히면 키프레임 전까지 일반 프레임을 건너뛴다 */
        private const val SLOW_CLIENT_MS = 150L
        private const val SLOW_CLIENT_SKIP_MS = 1200L

        /** v0.3.0-poc: HTTP POST 본문 최대 크기 */
        private const val MAX_HTTP_BODY = 256 * 1024
    }

    /**
     * 연결된 뷰어 1명. 새 뷰어가 붙으면 SPS/PPS 를 그 클라이언트에게만 먼저 보내야 해서
     * 접속 콜백([onConnected])으로 이 핸들을 넘긴다.
     */
    class Client internal constructor(val id: Long, private val socket: Socket, private val out: OutputStream) {
        private val lock = Any()

        @Volatile
        private var skipUntil = 0L

        @Volatile
        var sentFrames: Long = 0
            private set

        val isOpen: Boolean
            get() = socket.isConnected && !socket.isClosed

        /** WebSocket 바이너리(opcode 0x2) 한 덩어리. 실패하면 false(호출한 쪽이 정리). */
        fun sendBinary(payload: ByteArray, keyFrame: Boolean = true): Boolean {
            val now = SystemClock.elapsedRealtime()
            // 느린 클라이언트: 일반 프레임은 버리고 키프레임에서 다시 맞춘다 (인코더가 멈추지 않게)
            if (!keyFrame && now < skipUntil) return true
            val started = SystemClock.elapsedRealtime()
            val ok = sendRaw(0x2, payload)
            if (ok) {
                sentFrames += 1
                if (SystemClock.elapsedRealtime() - started > SLOW_CLIENT_MS) {
                    skipUntil = SystemClock.elapsedRealtime() + SLOW_CLIENT_SKIP_MS
                }
            }
            return ok
        }

        fun sendText(text: String): Boolean = sendRaw(0x1, text.toByteArray(Charsets.UTF_8))

        /** ping 에 대한 pong (opcode 0xA). */
        fun sendPong(payload: ByteArray): Boolean = sendRaw(0xA, payload)

        private fun sendRaw(opcode: Int, payload: ByteArray): Boolean {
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
                return true
            } catch (e: Exception) {
                close()
                return false
            }
        }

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

    private var nextClientId = 1L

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
                try {
                    onListenError?.invoke(e.javaClass.simpleName + ": " + (e.message ?: "bind failed"))
                } catch (ignored: Exception) {
                    // 무시
                }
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

    /** 예전 이름 유지 — JPEG 를 프레이밍해서 보낸다. */
    fun broadcastJpeg(jpeg: ByteArray) {
        if (clients.isEmpty()) return
        broadcastBinary(WireProtocol.jpegFrame(jpeg), keyFrame = true)
    }

    /** H.264 접근 단위 1개를 모든 뷰어에 보낸다. [keyFrame] 이면 느린 클라이언트도 받는다. */
    fun broadcastAccessUnit(au: ByteArray, keyFrame: Boolean, ptsUs: Long) {
        if (clients.isEmpty()) return
        broadcastBinary(WireProtocol.accessUnitFrame(au, keyFrame, ptsUs), keyFrame)
    }

    /** SPS/PPS 를 모든 뷰어에 보낸다 (새로 붙은 클라이언트용). */
    fun broadcastConfig(config: ByteArray) {
        if (clients.isEmpty()) return
        broadcastBinary(WireProtocol.configFrame(config), keyFrame = true)
    }

    private fun broadcastBinary(bytes: ByteArray, keyFrame: Boolean) {
        for (c in clients) {
            if (!c.isOpen) {
                clients.remove(c)
                continue
            }
            c.sendBinary(bytes, keyFrame)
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
                val head = parseHttpHead(request)
                val contentLength = head.headers["content-length"]?.trim()?.toIntOrNull() ?: 0
                if (contentLength > MAX_HTTP_BODY) {
                    writeHttp(output, HttpResponse.json(413, "{\"ok\":false,\"error\":\"body too large\"}"))
                    socket.close()
                    return
                }
                val bodyBytes = if (contentLength > 0) readBody(input, contentLength) else ByteArray(0)
                val httpReq = HttpRequest(
                    method = head.method,
                    path = head.path,
                    query = HttpParse.parseQuery(head.query),
                    headers = head.headers,
                    body = String(bodyBytes, Charsets.UTF_8)
                )
                handleHttp(output, httpReq)
                socket.close()
                return
            }
            socket.soTimeout = 0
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

            val c = Client(nextClientId++, socket, output)
            client = c
            clients.add(c)
            reportCount()
            onConnected(c)

            loop@ while (running) {
                val frame = readFrame(input) ?: break@loop
                when (frame.opcode) {
                    0x1 -> onText(String(frame.payload, Charsets.UTF_8))
                    0x9 -> c.sendPong(frame.payload)
                    0x8 -> break@loop                                      // close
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

    // ------------------------------------------------------------ HTTP 파싱 (v0.3.0-poc 확장)

    private class HttpHead(
        val method: String,
        val path: String,
        val query: String,
        val headers: Map<String, String>
    )

    private fun parseHttpHead(request: String): HttpHead {
        val lines = request.split("\r\n")
        val first = lines.firstOrNull().orEmpty().trim().split(" ")
        val method = first.getOrNull(0)?.uppercase().orEmpty()
        val rawPath = first.getOrNull(1).orEmpty()
        val path = rawPath.substringBefore('?').substringBefore('#').ifBlank { "/" }
        val query = rawPath.substringAfter('?', "").substringBefore('#')
        val headers = LinkedHashMap<String, String>()
        for (line in lines.drop(1)) {
            if (line.isEmpty()) continue
            val i = line.indexOf(':')
            if (i > 0) {
                headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
            }
        }
        return HttpHead(method, path, query, headers)
    }

    private fun readBody(input: InputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var read = 0
        try {
            while (read < length) {
                val n = input.read(buf, read, length - read)
                if (n <= 0) break
                read += n
            }
        } catch (e: Exception) {
            Log.d(TAG, "http body read failed: ${e.message}")
        }
        return if (read == length) buf else buf.copyOf(read)
    }

    /**
     * 단발 HTTP 요청 처리. [httpHandler] 가 먼저 처리하고, null 이면 기존 엔드포인트로 넘긴다.
     * `GET /wake` 는 화면 깨우기·잠금 해제를 실행한 뒤 결과를 돌려준다.
     * 응답이 끝나면 호출한 쪽이 소켓을 닫는다.
     */
    private fun handleHttp(output: OutputStream, req: HttpRequest) {
        val custom: HttpResponse? = try {
            httpHandler?.invoke(req)
        } catch (e: Exception) {
            Log.w(TAG, "httpHandler failed", e)
            HttpResponse.json(500, "{\"ok\":false,\"error\":\"internal error\"}")
        }
        val response = custom ?: legacyHttp(req)
        writeHttp(output, response, headOnly = req.method.equals("HEAD", ignoreCase = true))
        Log.i(TAG, "http ${req.method} ${req.path} -> ${response.status}")
    }

    private fun legacyHttp(req: HttpRequest): HttpResponse {
        val method = req.method.uppercase()
        if (method != "GET" && method != "HEAD") {
            return HttpResponse.json(405, "{\"ok\":false,\"error\":\"use GET\"}")
        }
        return when (req.path) {
            "/wake" -> {
                try {
                    onWake("http")
                } catch (e: Exception) {
                    Log.w(TAG, "http wake failed", e)
                }
                HttpResponse.json(200, "{\"ok\":true,\"msg\":\"woken\"}")
            }
            "/health" ->
                HttpResponse.json(200, "{\"ok\":true,\"listening\":true,\"clients\":${clients.size}}")
            "/status" ->
                HttpResponse.json(200, buildStatusJson())
            "/" ->
                HttpResponse.json(200, "{\"ok\":true,\"service\":\"pickle-mirror\"}")
            else ->
                HttpResponse.json(404, "{\"ok\":false,\"error\":\"not found\"}")
        }
    }

    private fun writeHttp(output: OutputStream, resp: HttpResponse, headOnly: Boolean = false) {
        val bytes = resp.body
        val head = "HTTP/1.1 ${resp.status} ${resp.reason}\r\n" +
            "Content-Type: ${resp.contentType}\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
            "Access-Control-Allow-Headers: Content-Type\r\n" +
            "Connection: close\r\n\r\n"
        try {
            output.write(head.toByteArray(Charsets.UTF_8))
            if (!headOnly && bytes.isNotEmpty()) output.write(bytes)
            output.flush()
        } catch (e: Exception) {
            Log.d(TAG, "http response failed: ${e.message}")
        }
    }

    /** `/status` 본문 — [statusProvider] 가 없거나 실패하면 최소 상태만 돌려준다. */
    private fun buildStatusJson(): String {
        val provided = try {
            statusProvider?.invoke()
        } catch (e: Exception) {
            Log.w(TAG, "statusProvider failed", e)
            null
        }
        if (!provided.isNullOrBlank()) return provided
        return "{\"ok\":true,\"listening\":$running,\"clients\":${clients.size}}"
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
