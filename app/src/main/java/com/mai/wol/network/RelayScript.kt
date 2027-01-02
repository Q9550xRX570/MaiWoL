package com.mai.wol.network

import com.mai.wol.data.DeviceEntity

/**
 * The script a relay runs to send the magic packet on its own network. It goes to `sh` over stdin, so
 * the login shell does not matter. Only hex digits, numbers and checked addresses are written into it.
 */
internal object RelayScript {

    private const val MAC_PLACEHOLDER = "{mac}"

    /** Throws [IllegalArgumentException] when the MAC address is not valid. */
    fun build(device: DeviceEntity, packetCount: Int, targets: List<String> = broadcastTargets(device.localIp)): String {
        val packet = WolManager.buildMagicPacket(device.macAddress, device.secureOnPassword)
        val mac = colonSeparated(packet.copyOfRange(6, 12))
        val password = if (packet.size > 102) colonSeparated(packet.copyOfRange(102, 108)) else null
        val port = device.port.takeIf { it in 1..65535 } ?: 9
        val hosts = targets.joinToString(",") { "\"$it\"" }
        val etherwakePassword = password?.let { " -p $it" }.orEmpty()

        return buildString {
            appendLine("PATH=\"\$PATH:/usr/sbin:/sbin:/usr/local/bin:/usr/local/sbin:/opt/bin:/opt/homebrew/bin\"")
            appendLine(
                """
                if command -v python3 >/dev/null 2>&1 && python3 -c '
                import socket
                s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
                s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
                p = bytes.fromhex("${bytesToHex(packet)}")
                sent = 0
                for h in [$hosts]:
                    for _ in range(${packetCount.coerceIn(1, 20)}):
                        try:
                            s.sendto(p, (h, $port))
                            sent += 1
                        except OSError:
                            pass
                raise SystemExit(0 if sent else 1)
                ' </dev/null; then exit 0; fi
                ok=0
                for t in etherwake ether-wake; do
                  command -v "${'$'}t" >/dev/null 2>&1 || continue
                  for p in /sys/class/net/*; do
                    i="${'$'}{p##*/}"
                    [ "${'$'}i" = lo ] && continue
                    "${'$'}t" -b -i "${'$'}i"$etherwakePassword $mac </dev/null >/dev/null 2>&1 && ok=1
                  done
                done
                [ "${'$'}ok" = 1 ] && exit 0
                """.trimIndent()
            )
            // These two cannot send a SecureOn password, and the card would ignore the packet without it.
            if (password == null) {
                appendLine("command -v wakeonlan >/dev/null 2>&1 && wakeonlan $mac </dev/null >/dev/null 2>&1 && exit 0")
                appendLine("command -v wol >/dev/null 2>&1 && wol $mac </dev/null >/dev/null 2>&1 && exit 0")
            }
            appendLine("echo 'python3, etherwake veya wakeonlan bulunamadı ya da çalışmadı.' >&2")
            appendLine("exit 1")
        }
    }

    /** A command the user wrote for this relay, for routers without a normal shell. */
    fun customCommand(command: String, macAddress: String): String {
        val packet = WolManager.buildMagicPacket(macAddress, null)
        return command.trim().replace(MAC_PLACEHOLDER, colonSeparated(packet.copyOfRange(6, 12)), ignoreCase = true)
    }

    /** The home network's own broadcast address too: a relay with a VPN may send the general one elsewhere. */
    internal fun broadcastTargets(localIp: String): List<String> {
        val address = ipv4ToInt(localIp) ?: return listOf("255.255.255.255")
        val network = listOf(address ushr 24, (address ushr 16) and 0xFF, (address ushr 8) and 0xFF)
        return listOf(network.joinToString(".") + ".255", "255.255.255.255")
    }

    private fun colonSeparated(bytes: ByteArray): String =
        bytesToHex(bytes).uppercase().chunked(2).joinToString(":")
}
