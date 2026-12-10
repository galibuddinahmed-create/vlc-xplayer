package com.vlcxplayer.app.data.vault

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight 127.0.0.1 loopback HTTP/1.1 Range server that decrypts AES-256-CTR Vault videos
 * on-the-fly in RAM for LibVLC. Supports instant start & instant scrubbing/seeking on 4K videos
 * with zero plaintext files ever written to disk.
 */
object VaultStreamServer {

    private data class RegisteredEntry(
        val file: File,
        val mimeType: String,
        val masterKey: ByteArray
    )

    private val running = AtomicBoolean(false)
    private val sessionToken = UUID.randomUUID().toString().replace("-", "")
    private val entries = ConcurrentHashMap<String, RegisteredEntry>()
    private var serverSocket: ServerSocket? = null
    private var acceptExecutor: ExecutorService? = null
    private var workerExecutor: ExecutorService? = null

    @Volatile
    private var port: Int = 0

    @Synchronized
    fun ensureStarted(): Int {
        if (running.get() && port > 0 && serverSocket?.isClosed == false) return port

        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        port = ss.localPort
        running.set(true)

        acceptExecutor = Executors.newSingleThreadExecutor()
        workerExecutor = Executors.newCachedThreadPool()

        acceptExecutor?.execute {
            while (running.get() && !ss.isClosed) {
                try {
                    val client = ss.accept()
                    workerExecutor?.execute { handleClient(client) }
                } catch (_: Throwable) {
                    if (!running.get()) break
                }
            }
        }
        return port
    }

    fun registerAndGetStreamUrl(id: String, encryptedFile: File, mimeType: String, masterKey: ByteArray): String {
        val listenPort = ensureStarted()
        entries[id] = RegisteredEntry(encryptedFile, mimeType.ifBlank { "video/mp4" }, masterKey.copyOf())
        return "http://127.0.0.1:$listenPort/$sessionToken/$id"
    }

    fun clearRegistrations() {
        entries.clear()
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 15_000
                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val path = parts[1].substringBefore('?')

                var rangeHeader: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = line.substringAfter(':').trim()
                    }
                }

                val pathSegments = path.trim('/').split('/')
                if (pathSegments.size != 2 || pathSegments[0] != sessionToken) {
                    writeSimpleResponse(s, "403 Forbidden")
                    return
                }

                val entry = entries[pathSegments[1]]
                if (entry == null || !entry.file.exists()) {
                    writeSimpleResponse(s, "404 Not Found")
                    return
                }

                val totalLen = (entry.file.length() - VaultCrypto.HEADER_SIZE).coerceAtLeast(0L)
                if (totalLen <= 0L) {
                    writeSimpleResponse(s, "404 Not Found")
                    return
                }

                var start = 0L
                var end = totalLen - 1L
                var isPartial = false

                if (rangeHeader != null && rangeHeader.startsWith("bytes=", ignoreCase = true)) {
                    val spec = rangeHeader.substring(6).substringBefore(',').trim()
                    val dash = spec.indexOf('-')
                    if (dash >= 0) {
                        val startStr = spec.substring(0, dash).trim()
                        val endStr = spec.substring(dash + 1).trim()
                        if (startStr.isNotEmpty()) {
                            start = startStr.toLongOrNull()?.coerceIn(0L, totalLen - 1L) ?: 0L
                            end = endStr.toLongOrNull()?.coerceIn(start, totalLen - 1L) ?: (totalLen - 1L)
                            isPartial = true
                        } else if (endStr.isNotEmpty()) {
                            val suffix = endStr.toLongOrNull()?.coerceIn(1L, totalLen) ?: totalLen
                            start = (totalLen - suffix).coerceAtLeast(0L)
                            end = totalLen - 1L
                            isPartial = true
                        }
                    }
                }

                val contentLength = (end - start + 1L).coerceAtLeast(0L)
                val out = s.getOutputStream()
                val headers = buildString {
                    if (isPartial) {
                        append("HTTP/1.1 206 Partial Content\r\n")
                        append("Content-Range: bytes $start-$end/$totalLen\r\n")
                    } else {
                        append("HTTP/1.1 200 OK\r\n")
                    }
                    append("Content-Type: ${entry.mimeType}\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    append("Content-Length: $contentLength\r\n")
                    append("Connection: close\r\n\r\n")
                }
                out.write(headers.toByteArray(Charsets.US_ASCII))
                out.flush()

                if (method != "HEAD" && contentLength > 0L) {
                    VaultCrypto.streamDecryptedRange(
                        encryptedFile = entry.file,
                        masterKey = entry.masterKey,
                        startOffset = start,
                        length = contentLength,
                        output = out
                    )
                }
            }
        }
    }

    private fun writeSimpleResponse(socket: Socket, status: String) {
        val resp = "HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
        socket.getOutputStream().flush()
    }
}
