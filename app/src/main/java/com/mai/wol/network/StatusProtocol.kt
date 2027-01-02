package com.mai.wol.network

import com.mai.wol.data.DeviceEntity
import java.net.URL

enum class StatusProtocol { TCP, UDP }

/** Why the automatic choice picked its protocol. The device form shows it. */
enum class ProtocolReason { CHOSEN, SSH, TV, PORT, WEBHOOK, LOCAL_ADDRESS, INTERNET_ONLY }

data class ProtocolChoice(val protocol: StatusProtocol, val reason: ProtocolReason)

object StatusProtocols {
    const val AUTO = "AUTO"

    /**
     * TCP can tell a running system from a sleeping computer, so it wins whenever something points to a
     * TCP service or the computer can be asked directly. With only an internet address and no known
     * port, the common ports would test the router. UDP then answers the question that is left: is it
     * reachable at all?
     */
    fun resolve(device: DeviceEntity): ProtocolChoice = when {
        device.statusProtocol.equals("TCP", ignoreCase = true) -> ProtocolChoice(StatusProtocol.TCP, ProtocolReason.CHOSEN)
        device.statusProtocol.equals("UDP", ignoreCase = true) -> ProtocolChoice(StatusProtocol.UDP, ProtocolReason.CHOSEN)
        device.shutdownType == "SSH" -> ProtocolChoice(StatusProtocol.TCP, ProtocolReason.SSH)
        device.tcpPort in 1..65535 -> ProtocolChoice(StatusProtocol.TCP, ProtocolReason.PORT)
        device.shutdownType == LgTvManager.SHUTDOWN_TYPE -> ProtocolChoice(StatusProtocol.TCP, ProtocolReason.TV)
        webhookPort(device) != null -> ProtocolChoice(StatusProtocol.TCP, ProtocolReason.WEBHOOK)
        WakeDiagnostics.lanAddress(device).isEmpty() && device.ipAddress.isNotBlank() ->
            ProtocolChoice(StatusProtocol.UDP, ProtocolReason.INTERNET_ONLY)
        else -> ProtocolChoice(StatusProtocol.TCP, ProtocolReason.LOCAL_ADDRESS)
    }

    /** Ports the user has told the app about: these belong to the computer, not to the router. */
    internal fun knownPorts(device: DeviceEntity): List<Int> = listOfNotNull(
        device.tcpPort,
        device.shutdownPort.takeIf { device.shutdownType == "SSH" },
        webhookPort(device)
    ).filter { it in 1..65535 }.distinct()

    /** Only when the webhook runs on the computer itself, not on a smart plug or another server. */
    private fun webhookPort(device: DeviceEntity): Int? {
        if (!device.shutdownType.startsWith("HTTP")) return null
        val url = runCatching { URL(device.shutdownHttpUrl.trim()) }.getOrNull() ?: return null
        val isThisDevice = listOf(device.localIp, device.ipAddress).any {
            it.isNotBlank() && it.trim().equals(url.host, ignoreCase = true)
        }
        return if (isThisDevice) url.port.takeIf { it > 0 } ?: url.defaultPort else null
    }
}
