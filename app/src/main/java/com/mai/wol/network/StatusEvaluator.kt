package com.mai.wol.network

import com.mai.wol.data.DeviceEntity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class SshAnswer {
    NONE,
    /** An SSH server, but nobody can say whose: no key is saved or it could not be compared. */
    UNVERIFIED,
    SAME_KEY,
    OTHER_KEY
}

internal enum class TvAnswer {
    NONE,
    /** The control port is open, but the TV did not say whether its screen is on. */
    LISTENING,
    ON,
    STANDBY
}

internal data class PortAnswers(val accepted: Int? = null, val refused: Int? = null)

/** What can be asked of an address. Tests replace it. */
internal interface StatusProbes {
    suspend fun ssh(host: String, port: Int, savedKey: String): SshAnswer
    suspend fun tv(device: DeviceEntity, host: String): TvAnswer
    suspend fun tcp(host: String, ports: List<Int>): PortAnswers

    /** A VPN app or a mobile provider can accept every connection itself, whether the computer is on or not. */
    suspend fun isIntercepted(host: String): Boolean
    suspend fun udp(host: String, port: Int): Boolean
    suspend fun ping(host: String): Boolean
}

/**
 * Decides whether *this computer* is running, not whether something answers at its address. Another
 * device can hold the same IP on a foreign network, the internet address belongs to the router, and
 * VPN apps answer for others. So the weight of an answer depends on the way to the address.
 */
internal class StatusEvaluator(
    private val device: DeviceEntity,
    private val phone: PhoneNetwork,
    private val probes: StatusProbes
) {
    private enum class Route {
        /** Same network, nothing in between. */
        DIRECT,
        /** A private address behind a VPN or another router. */
        ROUTED,
        INTERNET
    }

    private data class Target(val host: String, val route: Route)

    private sealed interface Evidence {
        data class Running(val reason: StatusReason, val detail: String) : Evidence
        /** Something is there, but not a running system of this computer that we can prove. */
        data class Alive(val reason: StatusReason, val detail: String) : Evidence
        data class NotThisComputer(val reason: StatusReason, val detail: String) : Evidence
        data object Silent : Evidence
    }

    private val isUdp = StatusProtocols.resolve(device).protocol == StatusProtocol.UDP
    private val sshPort = device.shutdownPort.takeIf { device.shutdownType == "SSH" && it in 1..65535 }
    private val isTv = device.shutdownType == LgTvManager.SHUTDOWN_TYPE
    private val knownPorts = StatusProtocols.knownPorts(device) - setOfNotNull(sshPort)
    private val udpPort = if (device.tcpPort in 1..65535) device.tcpPort else device.port

    suspend fun status(): StatusResult {
        val targets = targets()
        if (targets.isEmpty()) return StatusResult(DeviceStatus.UNREACHABLE, reasonWithoutTarget())

        var alive: StatusResult? = null
        var silent = StatusResult(DeviceStatus.UNREACHABLE, StatusReason.SILENT, targets.joinToString { it.host })
        for (target in targets) {
            currentCoroutineContext().ensureActive()
            if (isUdp && probes.udp(target.host, udpPort)) {
                return StatusResult(DeviceStatus.REACHABLE, StatusReason.UDP_ANSWER, "${target.host}:$udpPort")
            }
            when (val evidence = evidence(target)) {
                is Evidence.Running ->
                    return StatusResult(if (isUdp) DeviceStatus.REACHABLE else DeviceStatus.ONLINE, evidence.reason, evidence.detail)
                is Evidence.Alive ->
                    alive = alive ?: StatusResult(DeviceStatus.STANDBY, evidence.reason, evidence.detail)
                is Evidence.NotThisComputer -> {
                    silent = StatusResult(DeviceStatus.UNREACHABLE, evidence.reason, evidence.detail)
                    // At home a wrong key means another device. On the internet it is the router, whose ping still counts.
                    if (target.route != Route.INTERNET) continue
                    if (alive == null && probes.ping(target.host)) alive = pinged(target)
                }
                Evidence.Silent -> if (alive == null && probes.ping(target.host)) alive = pinged(target)
            }
            if (isUdp && alive != null) return alive.copy(status = DeviceStatus.REACHABLE)
        }
        return alive ?: silent
    }

    /** Stricter than the badge: ends the wait after a wake only when the computer itself has started. */
    suspend fun hasStarted(): Boolean = targets().any { target ->
        currentCoroutineContext().ensureActive()
        evidence(target) is Evidence.Running ||
            (isUdp && target.route == Route.DIRECT && probes.udp(target.host, udpPort))
    }

    private fun pinged(target: Target) = StatusResult(DeviceStatus.STANDBY, StatusReason.PING_ONLY, target.host)

    private suspend fun evidence(target: Target): Evidence {
        if (sshPort != null) {
            val detail = "${target.host}:$sshPort"
            when (probes.ssh(target.host, sshPort, device.sshHostKey)) {
                SshAnswer.SAME_KEY -> return Evidence.Running(StatusReason.SSH_IDENTITY, detail)
                SshAnswer.UNVERIFIED -> return Evidence.Running(StatusReason.SSH_ANSWER, detail)
                SshAnswer.OTHER_KEY -> return Evidence.NotThisComputer(StatusReason.OTHER_COMPUTER, detail)
                SshAnswer.NONE -> Unit
            }
        }

        // A port the user entered replaces the question to the TV.
        if (isTv && knownPorts.isEmpty()) return tvEvidence(target)

        val ports = when {
            isTv -> knownPorts
            target.route == Route.DIRECT -> knownPorts + COMMON_PORTS
            // Port 80 is the one proxies and routers answer most often.
            target.route == Route.ROUTED -> knownPorts + (COMMON_PORTS - 80)
            // Any other open port at an internet address is the router's.
            else -> knownPorts
        }.distinct() - setOfNotNull(sshPort)
        if (ports.isEmpty()) return Evidence.Silent

        val answers = probes.tcp(target.host, ports)
        answers.accepted?.let { port ->
            val detail = "${target.host}:$port"
            return if (target.route != Route.DIRECT && probes.isIntercepted(target.host)) {
                Evidence.NotThisComputer(StatusReason.INTERCEPTED, detail)
            } else {
                Evidence.Running(StatusReason.PORT_ACCEPTED, detail)
            }
        }
        answers.refused?.let { port ->
            // Only a running system refuses, but elsewhere a router or VPN app may do it in its place. When
            // SSH should answer and does not, the address may have passed to another device.
            // A TV in standby refuses as well.
            if (target.route != Route.DIRECT || isTv) return Evidence.Silent
            val detail = "${target.host}:$port"
            return if (sshPort == null) {
                Evidence.Running(StatusReason.PORT_REFUSED, detail)
            } else {
                Evidence.Alive(StatusReason.SSH_MISSING, detail)
            }
        }
        return Evidence.Silent
    }

    /** With Quick Start+ a TV in standby keeps its port open, so an open port alone is not "on". */
    private suspend fun tvEvidence(target: Target): Evidence = when (probes.tv(device, target.host)) {
        TvAnswer.ON -> Evidence.Running(StatusReason.TV_ON, target.host)
        TvAnswer.STANDBY -> Evidence.Alive(StatusReason.TV_STANDBY, target.host)
        TvAnswer.LISTENING -> when {
            target.route == Route.INTERNET -> Evidence.Silent
            target.route == Route.ROUTED && probes.isIntercepted(target.host) ->
                Evidence.NotThisComputer(StatusReason.INTERCEPTED, target.host)
            else -> Evidence.Running(StatusReason.PORT_ACCEPTED, target.host)
        }
        TvAnswer.NONE -> Evidence.Silent
    }

    private fun targets(): List<Target> {
        val lan = lanAddress()
        val wan = wanAddress()
        // From inside, the internet address only leads back to the router.
        if (WakeDiagnostics.isOnSameNetwork(device, phone)) {
            return if (lan.isEmpty()) emptyList() else listOf(Target(lan, Route.DIRECT))
        }
        val routed = Target(lan, Route.ROUTED)
        val internet = Target(wan, Route.INTERNET)
        return when {
            phone.vpn -> listOf(routed, internet)
            // A private address on mobile data ends in the provider's own network.
            phone.link == PhoneLink.MOBILE -> listOf(internet)
            else -> listOf(internet, routed)
        }.filter { it.host.isNotEmpty() }
    }

    private fun lanAddress(): String =
        WakeDiagnostics.lanAddress(device).takeUnless { isBroadcast(it) || it == phone.local?.address }.orEmpty()

    private fun wanAddress(): String {
        val address = device.ipAddress.trim()
        return if (address == device.localIp.trim() || WakeDiagnostics.isPrivate(address) || isBroadcast(address)) "" else address
    }

    private fun reasonWithoutTarget(): StatusReason = when {
        WakeDiagnostics.lanAddress(device).let { it.isNotEmpty() && it == phone.local?.address } -> StatusReason.OWN_ADDRESS
        lanAddress().isNotEmpty() -> StatusReason.ONLY_AT_HOME
        else -> StatusReason.NO_ADDRESS
    }

    private fun isBroadcast(address: String) = address.endsWith(".255")

    private companion object {
        val COMMON_PORTS = listOf(445, 22, 3389, 135, 80)
    }
}
