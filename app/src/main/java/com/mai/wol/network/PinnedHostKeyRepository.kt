package com.mai.wol.network

import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.UserInfo

/**
 * Trusts one SSH server key per device. With no saved key the first one is accepted and reported in
 * [learnedKey]. With a saved key anything else is refused, before a password or key is sent.
 */
internal class PinnedHostKeyRepository(savedKey: String) : HostKeyRepository {

    private val hasPin = savedKey.isNotBlank()

    // An unreadable saved key matches nothing, so the connection is refused rather than trusted.
    private val pinned: ByteArray? = if (hasPin) runCatching { hexToBytes(savedKey) }.getOrNull() else null

    var learnedKey: String? = null
        private set

    var mismatch = false
        private set

    override fun check(host: String, key: ByteArray): Int {
        if (!hasPin) {
            learnedKey = bytesToHex(key)
            return HostKeyRepository.OK
        }
        if (pinned != null && pinned.contentEquals(key)) return HostKeyRepository.OK
        mismatch = true
        return HostKeyRepository.CHANGED
    }

    // JSch asks for the saved key so it can request the same key type from the server.
    override fun getHostKey(host: String?, type: String?): Array<HostKey> {
        val key = pinned ?: return emptyArray()
        val hostKey = runCatching { HostKey(host ?: "maiwol", key) }.getOrNull() ?: return emptyArray()
        return if (type == null || type == hostKey.type) arrayOf(hostKey) else emptyArray()
    }

    override fun getHostKey(): Array<HostKey> = getHostKey(null, null)
    override fun getKnownHostsRepositoryID(): String = "MaiWoL"
    override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
    override fun remove(host: String?, type: String?) = Unit
    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
}

internal fun bytesToHex(bytes: ByteArray): String =
    bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

internal fun hexToBytes(hex: String): ByteArray {
    val clean = hex.trim()
    require(clean.length % 2 == 0)
    return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
