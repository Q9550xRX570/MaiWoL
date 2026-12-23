package com.mai.wol.network

import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.UserInfo
import com.mai.wol.data.Hex

/**
 * Kayıtlı anahtar yoksa ilk görülen anahtarı kabul edip [learnedKey] olarak sunar.
 * Kayıtlı anahtar varsa yalnızca onu kabul eder; kontrol, kimlik bilgisi gönderilmeden önce yapılır.
 */
internal class SshHostKeyVerifier(private val savedKey: String) : HostKeyRepository {

    var learnedKey: String? = null
        private set

    var rejected = false
        private set

    override fun check(host: String, key: ByteArray): Int {
        val presented = Hex.encode(key)
        if (savedKey.isBlank()) {
            learnedKey = presented
            return HostKeyRepository.OK
        }
        if (savedKey.equals(presented, ignoreCase = true)) return HostKeyRepository.OK
        rejected = true
        return HostKeyRepository.CHANGED
    }

    // JSch buradaki türü öne alır; birden çok anahtarı olan sunucu böylece kayıtlı olanı sunar
    override fun getHostKey(host: String?, type: String?): Array<HostKey> {
        val bytes = Hex.decode(savedKey) ?: return emptyArray()
        val hostKey = runCatching { HostKey(host ?: "host", bytes) }.getOrNull() ?: return emptyArray()
        return if (type == null || type == hostKey.type) arrayOf(hostKey) else emptyArray()
    }

    override fun getHostKey(): Array<HostKey> = getHostKey(null, null)
    override fun getKnownHostsRepositoryID(): String = "maiwol"
    override fun add(hostkey: HostKey?, ui: UserInfo?) {}
    override fun remove(host: String?, type: String?) {}
    override fun remove(host: String?, type: String?, key: ByteArray?) {}
}
