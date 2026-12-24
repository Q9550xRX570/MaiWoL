package com.mai.wol.network

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import com.mai.wol.data.DeviceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PortUnreachableException
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.coroutines.cancellation.CancellationException

data class ScannedDevice(
    val name: String,
    val ip: String,
    val mac: String = ""
)

enum class DeviceStatus {
    CHECKING,
    ONLINE,
    /** UDP check only: something answered, which says nothing about the state of the computer. */
    REACHABLE,
    STANDBY,
    UNREACHABLE;

    val answered: Boolean get() = this == ONLINE || this == REACHABLE
}

enum class StatusReason {
    NOT_CHECKED,
    SSH_BANNER,
    TCP_PORT,
    SERVICE_PORT,
    PING_REPLY,
    WAN_PORT,
    UDP_RESPONSE,
    SAME_SUBNET_SILENT,
    NO_ROUTE
}

data class StatusResult(
    val status: DeviceStatus,
    val reason: StatusReason = StatusReason.NOT_CHECKED,
    val detail: String = ""
) {
    companion object {
        val CHECKING = StatusResult(DeviceStatus.CHECKING)
        const val MISSES_BEFORE_STATUS_CHANGE = 2

        /**
         * One missed reply must not flip the badge. A real change sticks after
         * two matching polls. An online reply is shown on the first success.
         */
        fun settle(previous: StatusResult?, next: StatusResult, pendingMisses: Int): SettledStatus {
            if (previous == null || previous.status == DeviceStatus.CHECKING) {
                return SettledStatus(next, 0)
            }
            if (next.status.answered) {
                return SettledStatus(next, 0)
            }
            if (previous.status == next.status && previous.reason == next.reason && previous.detail == next.detail) {
                return SettledStatus(next, 0)
            }
            val misses = pendingMisses + 1
            if (misses < MISSES_BEFORE_STATUS_CHANGE) {
                return SettledStatus(previous, misses)
            }
            return SettledStatus(next, 0)
        }
    }
}

data class SettledStatus(
    val result: StatusResult,
    val pendingMisses: Int
)

data class LocalIpv4(
    val address: String,
    val prefixLength: Int
)

internal fun ipv4ToInt(ip: String): Int? {
    val parts = ip.trim().split('.')
    if (parts.size != 4) return null
    var value = 0
    for (part in parts) {
        val octet = part.toIntOrNull() ?: return null
        if (octet !in 0..255) return null
        value = (value shl 8) or octet
    }
    return value
}

internal fun prefixForLanCompare(prefixLength: Int): Int {
    return if (prefixLength in 8..30) prefixLength else 24
}

internal fun sameIpv4Subnet(localIp: String, otherIp: String, prefixLength: Int): Boolean {
    if (prefixLength !in 0..32) return false
    val local = ipv4ToInt(localIp) ?: return false
    val other = ipv4ToInt(otherIp) ?: return false
    if (prefixLength == 0) return true
    val mask = -1 shl (32 - prefixLength)
    return (local and mask) == (other and mask)
}

internal fun ipv4HostsInPrefix(address: String, prefixLength: Int): List<String> {
    if (prefixLength !in 24..32) return emptyList()
    val base = ipv4ToInt(address) ?: return emptyList()
    val hostBits = 32 - prefixLength
    val mask = -1 shl hostBits
    val network = base and mask
    val count = 1 shl hostBits
    if (count <= 2) return emptyList()
    return (1 until count - 1).map { host ->
        val value = network or host
        listOf(
            (value ushr 24) and 0xFF,
            (value ushr 16) and 0xFF,
            (value ushr 8) and 0xFF,
            value and 0xFF
        ).joinToString(".")
    }
}

object NetworkScanner {

    suspend fun scanLocalSubnet(context: Context, useShizuku: Boolean = false): List<ScannedDevice> = withContext(Dispatchers.IO) {
        val local = getLocalIpv4(context) ?: return@withContext emptyList()
        val hosts = ipv4HostsInPrefix(local.address, local.prefixLength.coerceAtLeast(24))

        val commonPorts = listOf(80, 445, 139, 22, 8080, 9)
        val concurrencyLimit = Semaphore(30)

        val jobs = hosts.map { targetIp ->
            async {
                concurrencyLimit.withPermit {
                    if (isHostReachable(targetIp, commonPorts)) {
                        val hostName = resolveHostName(targetIp)
                        val displayName = if (hostName != targetIp && hostName.isNotBlank()) {
                            hostName
                        } else {
                            "Cihaz ($targetIp)"
                        }
                        ScannedDevice(name = displayName, ip = targetIp)
                    } else {
                        null
                    }
                }
            }
        }

        val foundDevices = jobs.awaitAll().filterNotNull()

        if (useShizuku) {
            val arpMap = getArpTableWithShizuku()
            return@withContext foundDevices.map { dev ->
                val mac = arpMap[dev.ip] ?: ""
                dev.copy(mac = mac)
            }
        }

        return@withContext foundDevices
    }

    private fun getArpTableWithShizuku(): Map<String, String> {
        val arpMap = mutableMapOf<String, String>()
        try {
            if (!Shizuku.pingBinder()) return emptyMap()
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return emptyMap()

            val cmd = arrayOf("ip", "neigh")

            val process = try {
                val method = Shizuku::class.java.getDeclaredMethod(
                    "newProcess",
                    Array<String>::class.java,
                    Array<String>::class.java,
                    String::class.java
                )
                method.isAccessible = true
                method.invoke(null, cmd, null, null) as? Process
            } catch (e: Exception) {
                null
            } ?: return emptyMap()

            val reader = java.io.BufferedReader(java.io.InputStreamReader(process.inputStream))
            var line: String?
            val regex = Regex("""^(\d+\.\d+\.\d+\.\d+)\s+.*lladdr\s+([0-9a-fA-F:]+)""")
            while (reader.readLine().also { line = it } != null) {
                line?.let {
                    val match = regex.find(it)
                    if (match != null) {
                        val ip = match.groupValues[1]
                        val mac = match.groupValues[2].uppercase()
                        arpMap[ip] = mac
                    }
                }
            }
            process.waitFor()
        } catch (_: Exception) {}
        return arpMap
    }

    private fun isHostReachable(ip: String, ports: List<Int>): Boolean {
        for (port in ports) {
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(ip, port), 70)
                    return true
                }
            } catch (_: Exception) {}
        }

        return try {
            InetAddress.getByName(ip).isReachable(100)
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveHostName(ip: String): String {
        return try {
            val inetAddress = InetAddress.getByName(ip)
            val canonical = inetAddress.canonicalHostName
            if (canonical != ip) canonical else inetAddress.hostName
        } catch (_: Exception) {
            ip
        }
    }

    fun getLocalIpAddress(context: Context): String? = getLocalIpv4(context)?.address

    fun getLocalIpv4(context: Context): LocalIpv4? {
        try {
            val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val activeNetwork = connectivityManager.activeNetwork ?: return null
            val linkProperties = connectivityManager.getLinkProperties(activeNetwork) ?: return null

            for (linkAddress in linkProperties.linkAddresses) {
                val address = linkAddress.address
                if (!address.isLoopbackAddress && address is java.net.Inet4Address) {
                    val host = address.hostAddress ?: continue
                    return LocalIpv4(host, linkAddress.prefixLength.coerceIn(0, 32))
                }
            }
        } catch (_: Exception) {}
        return null
    }
}

object DeviceStatusChecker {

    /** What can be asked of an address. Tests replace it. */
    internal interface Probes {
        /** An operating system accepted or, where [refusalCounts], refused a connection. */
        suspend fun systemAnswers(host: String, ports: List<Int>, refusalCounts: Boolean): Boolean
        suspend fun udpAnswers(host: String, port: Int): Boolean
        suspend fun pingAnswers(host: String): Boolean
    }

    private data class Target(val host: String, val ports: List<Int>, val refusalCounts: Boolean)

    private val COMMON_PORTS = listOf(445, 22, 3389, 135, 80)

    /**
     * TCP: ONLINE when an operating system answers, STANDBY when only ping does, UNREACHABLE when
     * nothing does. UDP: REACHABLE when anything answers, otherwise UNREACHABLE.
     */
    suspend fun checkStatus(context: Context, device: DeviceEntity): StatusResult = withContext(Dispatchers.IO) {
        evaluate(device, WakeDiagnostics.readPhoneNetwork(context), NetworkProbes)
    }

    /**
     * Whether the computer has started. Stricter than the badge: a router that answers ping for a
     * sleeping computer must not end the wait after a wake.
     */
    suspend fun hasStarted(context: Context, device: DeviceEntity): Boolean = withContext(Dispatchers.IO) {
        hasStarted(device, WakeDiagnostics.readPhoneNetwork(context), NetworkProbes)
    }

    internal suspend fun evaluate(device: DeviceEntity, phone: PhoneNetwork, probes: Probes): StatusResult {
        val isUdp = StatusProtocols.resolve(device).protocol == StatusProtocol.UDP
        var onlyPing = false
        for (target in targets(device, phone)) {
            currentCoroutineContext().ensureActive()
            if (isUdp && probes.udpAnswers(target.host, udpPort(device))) return StatusResult(DeviceStatus.REACHABLE)
            if (probes.systemAnswers(target.host, target.ports, target.refusalCounts)) {
                return StatusResult(if (isUdp) DeviceStatus.REACHABLE else DeviceStatus.ONLINE)
            }
            if (probes.pingAnswers(target.host)) {
                if (isUdp) return StatusResult(DeviceStatus.REACHABLE)
                onlyPing = true
            }
        }
        return StatusResult(if (onlyPing) DeviceStatus.STANDBY else DeviceStatus.UNREACHABLE)
    }

    internal suspend fun hasStarted(device: DeviceEntity, phone: PhoneNetwork, probes: Probes): Boolean {
        val isUdp = StatusProtocols.resolve(device).protocol == StatusProtocol.UDP
        return targets(device, phone).any { target ->
            currentCoroutineContext().ensureActive()
            probes.systemAnswers(target.host, target.ports, target.refusalCounts) ||
                (isUdp && target.refusalCounts && probes.udpAnswers(target.host, udpPort(device)))
        }
    }

    private fun udpPort(device: DeviceEntity) = if (device.tcpPort in 1..65535) device.tcpPort else device.port

    private fun targets(device: DeviceEntity, phone: PhoneNetwork): List<Target> {
        val known = StatusProtocols.knownPorts(device)
        val lan = WakeDiagnostics.lanAddress(device).takeUnless(::isBroadcastAddress).orEmpty()
        val wan = device.ipAddress.trim().takeUnless { it == lan || isPrivateIp(it) || isBroadcastAddress(it) }.orEmpty()
        val isHome = WakeDiagnostics.isOnSameNetwork(device, phone)

        // At home or through a VPN a refusal comes from the computer itself. Elsewhere it may be the router.
        val lanTarget = Target(lan, (known + COMMON_PORTS).distinct(), refusalCounts = isHome || phone.vpn)
        // Port 80 of an internet address is usually the router's own page.
        val wanTarget = Target(wan, known.ifEmpty { COMMON_PORTS - 80 }, refusalCounts = false)
        return when {
            // Seen from inside, the internet address only leads back to the router.
            isHome -> listOf(lanTarget)
            phone.vpn -> listOf(lanTarget, wanTarget)
            else -> listOf(wanTarget, lanTarget)
        }.filter { it.host.isNotBlank() }
    }

    private object NetworkProbes : Probes {
        override suspend fun systemAnswers(host: String, ports: List<Int>, refusalCounts: Boolean): Boolean =
            anyTcpAnswers(host, ports, refusalCounts)

        override suspend fun udpAnswers(host: String, port: Int): Boolean = isUdpReachable(host, port, 800)

        override suspend fun pingAnswers(host: String): Boolean = withContext(Dispatchers.IO) {
            runCatching { InetAddress.getByName(host).isReachable(PING_TIMEOUT_MS) }.getOrDefault(false)
        }
    }

    private const val PING_TIMEOUT_MS = 800

    internal fun readSshBanner(host: String, port: Int, timeoutMs: Int): Boolean {
        if (host.isBlank() || isBroadcastAddress(host)) return false
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                socket.soTimeout = timeoutMs
                val input = socket.getInputStream()
                val buffer = StringBuilder()
                while (buffer.length < 255) {
                    val b = input.read()
                    if (b == -1 || b == '\n'.code) break
                    buffer.append(b.toChar())
                }
                isSshBanner(buffer.toString())
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            false
        }
    }

    internal fun isSshBanner(line: String): Boolean = line.trimStart().startsWith("SSH-")

    /** Returns on the first answer, so a running computer shows up without waiting for closed ports. */
    internal suspend fun anyTcpAnswers(host: String, ports: List<Int>, refusalCounts: Boolean): Boolean = coroutineScope {
        val answers = Channel<Boolean>(ports.size)
        val checks = ports.map { port ->
            launch { answers.send(isTcpOpen(host, port, TCP_TIMEOUT_MS, refusalCounts)) }
        }
        var answered = false
        for (check in checks) {
            if (answers.receive()) {
                answered = true
                break
            }
        }
        checks.forEach { it.cancel() }
        answered
    }

    private const val TCP_TIMEOUT_MS = 700

    /**
     * UDP has no handshake. A reply, or the "port closed" notice a running computer sends back, proves
     * it is there. Silence cannot be told apart from a firewall, so it counts as not reachable.
     */
    internal suspend fun isUdpReachable(host: String, port: Int, timeoutMs: Int): Boolean {
        if (host.isBlank() || isBroadcastAddress(host) || port !in 1..65535) return false
        return withContext(Dispatchers.IO) {
            val socket = DatagramSocket()
            val closeOnCancel = coroutineContext.job.invokeOnCompletion { error ->
                if (error != null) runCatching { socket.close() }
            }
            try {
                socket.connect(InetSocketAddress(InetAddress.getByName(host), port))
                socket.soTimeout = (timeoutMs / UDP_ATTEMPTS).coerceAtLeast(1)
                repeat(UDP_ATTEMPTS) {
                    try {
                        socket.send(DatagramPacket(ByteArray(1), 1))
                        socket.receive(DatagramPacket(ByteArray(64), 64))
                        return@withContext true
                    } catch (_: SocketTimeoutException) {
                        ensureActive()
                    }
                }
                false
            } catch (_: PortUnreachableException) {
                true
            } catch (e: Exception) {
                ensureActive()
                if (e is CancellationException) throw e
                false
            } finally {
                closeOnCancel.dispose()
                runCatching { socket.close() }
            }
        }
    }

    private const val UDP_ATTEMPTS = 2

    private fun isRefusal(error: Exception): Boolean =
        error is ConnectException && error.message.orEmpty().contains("refused", ignoreCase = true)

    internal suspend fun isTcpOpen(
        host: String,
        port: Int,
        timeoutMs: Int,
        refusalCounts: Boolean = false
    ): Boolean {
        if (host.isBlank() || isBroadcastAddress(host) || port !in 1..65535) return false
        return withContext(Dispatchers.IO) {
            val socket = Socket()
            val closeOnCancel = coroutineContext.job.invokeOnCompletion { error ->
                if (error != null) runCatching { socket.close() }
            }
            try {
                socket.connect(InetSocketAddress(host, port), timeoutMs.coerceAtLeast(1))
                true
            } catch (e: Exception) {
                ensureActive()
                if (e is CancellationException) throw e
                refusalCounts && isRefusal(e)
            } finally {
                closeOnCancel.dispose()
                runCatching { socket.close() }
            }
        }
    }

    private fun isPrivateIp(ip: String): Boolean {
        val clean = ip.trim()
        if (clean.startsWith("192.168.") || clean.startsWith("10.") || clean.startsWith("127.")) return true
        if (clean.startsWith("172.")) {
            val parts = clean.split(".")
            if (parts.size >= 2) {
                val secondOctet = parts[1].toIntOrNull() ?: 0
                if (secondOctet in 16..31) return true
            }
        }
        return false
    }

    private fun isBroadcastAddress(ip: String): Boolean {
        val clean = ip.trim()
        return clean.endsWith(".255") || clean == "255.255.255.255"
    }
}