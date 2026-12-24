package com.mai.wol.network

/** Repairs private keys that were copied as text, for example from a password manager. */
object SshKeyText {

    private val PEM = Regex("-----BEGIN ([A-Z0-9 ]+)-----(.*?)-----END \\1-----", RegexOption.DOT_MATCHES_ALL)
    private val PUBLIC_KEY = Regex("^(ssh-(rsa|ed25519|ed448|dss)|ecdsa-sha2-\\S+|sk-\\S+) AAAA")
    private const val LINE_LENGTH = 64

    /**
     * Restores line breaks that were lost or turned into spaces or a written "\\n", and drops quotes and
     * text around the key. Text without a PEM block, such as a PuTTY key, only gets clean line endings.
     */
    fun normalize(text: String): String {
        val clean = text.removePrefix("\uFEFF")
            .replace("\\r\\n", "\n").replace("\\n", "\n")
            .replace("\r\n", "\n").replace('\r', '\n')
            .trim()
        val match = PEM.find(clean) ?: return if (clean.isEmpty()) "" else clean + "\n"
        val (type, body) = match.destructured
        // Old encrypted PEM keys carry header lines. Their breaks cannot be guessed, so keep them as they are.
        if (':' in body) return match.value + "\n"
        val lines = body.filterNot(Char::isWhitespace).chunked(LINE_LENGTH)
        return (listOf("-----BEGIN $type-----") + lines + "-----END $type-----").joinToString("\n", postfix = "\n")
    }

    fun isPublicKey(text: String): Boolean =
        PUBLIC_KEY.containsMatchIn(text.trim()) || text.contains("BEGIN PUBLIC KEY") || text.contains("BEGIN SSH2 PUBLIC KEY")
}
