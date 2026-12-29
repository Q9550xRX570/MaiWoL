package com.mai.wol.network

import org.bouncycastle.util.encoders.Base64
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The part of RFC 6455 a request/response client needs: text messages, ping, and close.
 * It takes a connected socket, so TLS and timeouts are the caller's choice.
 */
internal class WebSocketConnection(
    private val socket: Socket,
    private val hostHeader: String
) : Closeable {

    private val input: InputStream = BufferedInputStream(socket.getInputStream())
    private val random = SecureRandom()

    fun open() {
        val key = Base64.toBase64String(ByteArray(16).also(random::nextBytes))
        val request = "GET / HTTP/1.1\r\n" +
            "Host: $hostHeader\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $key\r\n" +
            "Sec-WebSocket-Version: 13\r\n\r\n"
        socket.getOutputStream().apply {
            write(request.toByteArray(Charsets.US_ASCII))
            flush()
        }

        val statusLine = readHeaderLine()
        if (statusLine.split(' ').getOrNull(1) != "101") throw IOException("WebSocket: $statusLine")

        var accept = ""
        var headerCount = 0
        while (true) {
            val line = readHeaderLine()
            if (line.isEmpty()) break
            if (++headerCount > MAX_HEADERS) throw IOException("WebSocket: too many headers")
            if (line.substringBefore(':').trim().equals("Sec-WebSocket-Accept", ignoreCase = true)) {
                accept = line.substringAfter(':').trim()
            }
        }
        val digest = MessageDigest.getInstance("SHA-1").digest((key + ACCEPT_GUID).toByteArray(Charsets.US_ASCII))
        if (accept != Base64.toBase64String(digest)) throw IOException("WebSocket: bad accept header")
    }

    fun sendText(text: String) = sendFrame(OP_TEXT, text.toByteArray(Charsets.UTF_8))

    /**
     * Returns the next text message. [timeoutMs] is for the whole message, pings included.
     * After a timeout the stream may be cut mid-frame, so the connection must be closed.
     */
    fun receiveText(timeoutMs: Int): String {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        val message = ByteArrayOutputStream()
        while (true) {
            val first = readByte(deadline)
            val second = readByte(deadline)
            var length = (second and 0x7F).toLong()
            if (length == 126L) {
                length = readNumber(2, deadline)
            } else if (length == 127L) {
                length = readNumber(8, deadline)
            }
            if (length < 0 || length + message.size() > MAX_MESSAGE_BYTES) {
                throw IOException("WebSocket: message too large")
            }
            // Servers do not mask what they send.
            if (second and 0x80 != 0) throw IOException("WebSocket: masked server frame")
            val payload = readBytes(length.toInt(), deadline)

            when (first and 0x0F) {
                OP_CONTINUATION, OP_TEXT -> {
                    message.write(payload)
                    if (first and FIN != 0) return message.toString("UTF-8")
                }
                OP_PING -> sendFrame(OP_PONG, payload)
                OP_PONG -> Unit
                OP_CLOSE -> throw EOFException("WebSocket: closed by the other side")
                else -> throw IOException("WebSocket: unexpected frame")
            }
        }
    }

    override fun close() {
        runCatching { sendFrame(OP_CLOSE, byteArrayOf(0x03, 0xE8.toByte())) }
        runCatching { socket.close() }
    }

    private fun sendFrame(opcode: Int, payload: ByteArray) {
        val frame = ByteArrayOutputStream(payload.size + 14)
        frame.write(FIN or opcode)
        when {
            payload.size < 126 -> frame.write(0x80 or payload.size)
            payload.size <= 0xFFFF -> {
                frame.write(0x80 or 126)
                frame.write(payload.size ushr 8)
                frame.write(payload.size)
            }
            else -> {
                frame.write(0x80 or 127)
                for (shift in 56 downTo 0 step 8) frame.write((payload.size.toLong() ushr shift).toInt())
            }
        }
        val mask = ByteArray(4).also(random::nextBytes)
        frame.write(mask)
        for (i in payload.indices) frame.write(payload[i].toInt() xor mask[i % 4].toInt())
        socket.getOutputStream().apply {
            write(frame.toByteArray())
            flush()
        }
    }

    private fun readHeaderLine(): String {
        val line = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) throw EOFException("WebSocket: connection closed")
            if (b == '\n'.code) return line.toString().trimEnd('\r')
            if (line.length >= MAX_HEADER_LINE) throw IOException("WebSocket: header too long")
            line.append(b.toChar())
        }
    }

    private fun readNumber(byteCount: Int, deadline: Long): Long {
        var value = 0L
        repeat(byteCount) { value = (value shl 8) or readByte(deadline).toLong() }
        return value
    }

    private fun readByte(deadline: Long): Int = readBytes(1, deadline)[0].toInt() and 0xFF

    private fun readBytes(count: Int, deadline: Long): ByteArray {
        val bytes = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val leftMs = (deadline - System.nanoTime()) / 1_000_000L
            // 0 would mean "wait forever" to the socket.
            socket.soTimeout = leftMs.coerceAtLeast(1L).toInt()
            val read = input.read(bytes, offset, count - offset)
            if (read == -1) throw EOFException("WebSocket: connection closed")
            offset += read
        }
        return bytes
    }

    private companion object {
        const val FIN = 0x80
        const val OP_CONTINUATION = 0x0
        const val OP_TEXT = 0x1
        const val OP_CLOSE = 0x8
        const val OP_PING = 0x9
        const val OP_PONG = 0xA
        const val ACCEPT_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        const val MAX_MESSAGE_BYTES = 1024 * 1024
        const val MAX_HEADER_LINE = 4096
        const val MAX_HEADERS = 100
    }
}
