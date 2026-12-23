package com.mai.wol.data

internal object Hex {
    fun encode(bytes: ByteArray): String =
        bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    fun decode(hex: String): ByteArray? {
        if (hex.isBlank() || hex.length % 2 != 0) return null
        return runCatching { hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray() }.getOrNull()
    }
}
