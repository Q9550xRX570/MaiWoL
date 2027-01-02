package com.mai.wol.network

import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.UserInfo
import com.mai.wol.data.DeviceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/** Asks the network. Answers that cost more than one connection are remembered for the current network. */
internal class NetworkProbes(phone: PhoneNetwork) : StatusProbes {

    private val network = "${phone.link}|${phone.vpn}|${phone.local?.address}"

    override suspend fun ssh(host: String, port: Int, savedKey: String): SshAnswer = withContext(Dispatchers.IO) {
        if (!DeviceStatusChecker.readSshBanner(host, port, TIMEOUT_MS)) return@withContext SshAnswer.NONE
        if (savedKey.isBlank()) return@withContext SshAnswer.UNVERIFIED
        remembered("ssh|$network|$host|$port|$savedKey", identities, KEEP_IDENTITY_MS) {
            compareHostKey(host, port, savedKey)
        }
    }

    override suspend fun tv(device: DeviceEntity, host: String): TvAnswer =
        if (!LgTvManager.isListening(host, 800)) TvAnswer.NONE
        else when (LgTvManager.isScreenOn(device, host)) {
            true -> TvAnswer.ON
            false -> TvAnswer.STANDBY
            null -> TvAnswer.LISTENING
        }

    override suspend fun tcp(host: String, ports: List<Int>): PortAnswers =
        DeviceStatusChecker.askPorts(host, ports, TIMEOUT_MS)

    override suspend fun isIntercepted(host: String): Boolean = withContext(Dispatchers.IO) {
        intercepted["$network|$host"]?.takeIf { now() - it.second < KEEP_INTERCEPTED_MS }?.let { return@withContext it.first }
        // No computer listens on two random ports. If both accept, someone in between is answering.
        val answer = List(2) { (20_000..30_000).random() }
            .all { DeviceStatusChecker.isTcpOpen(host, it, TIMEOUT_MS) }
        intercepted["$network|$host"] = answer to now()
        answer
    }

    override suspend fun udp(host: String, port: Int): Boolean = DeviceStatusChecker.isUdpReachable(host, port, 800)

    override suspend fun ping(host: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { InetAddress.getByName(host).isReachable(PING_TIMEOUT_MS) }.getOrDefault(false)
    }

    /** Starts an SSH connection, looks at the server key and hangs up. Nothing is signed in and no secret is sent. */
    private fun compareHostKey(host: String, port: Int, savedKey: String): SshAnswer {
        val pinned = PinnedHostKeyRepository(savedKey)
        var answer = SshAnswer.UNVERIFIED
        val onlyLook = object : HostKeyRepository by pinned {
            override fun check(host: String, key: ByteArray): Int {
                answer = if (pinned.check(host, key) == HostKeyRepository.OK) SshAnswer.SAME_KEY else SshAnswer.OTHER_KEY
                return HostKeyRepository.CHANGED
            }
            override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
        }
        runCatching {
            val jsch = JSch().apply { hostKeyRepository = onlyLook }
            val session = jsch.getSession("maiwol", host, port)
            session.setConfig("StrictHostKeyChecking", "yes")
            try {
                session.connect(KEY_TIMEOUT_MS)
            } finally {
                session.disconnect()
            }
        }
        return answer
    }

    private fun remembered(
        key: String,
        store: ConcurrentHashMap<String, Pair<SshAnswer, Long>>,
        keepMs: Long,
        ask: () -> SshAnswer
    ): SshAnswer {
        store[key]?.takeIf { now() - it.second < keepMs }?.let { return it.first }
        val answer = ask()
        // Without a verdict, ask again next time.
        if (answer != SshAnswer.UNVERIFIED) store[key] = answer to now()
        return answer
    }

    private fun now() = System.nanoTime() / 1_000_000

    private companion object {
        const val TIMEOUT_MS = 700
        const val PING_TIMEOUT_MS = 800
        const val KEY_TIMEOUT_MS = 4000
        const val KEEP_IDENTITY_MS = 5 * 60_000L
        const val KEEP_INTERCEPTED_MS = 5 * 60_000L
        val identities = ConcurrentHashMap<String, Pair<SshAnswer, Long>>()
        val intercepted = ConcurrentHashMap<String, Pair<Boolean, Long>>()
    }
}
