package com.mai.wol.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface

object WolManager {

    private val HEX_CLEAN_REGEX = Regex("[^a-fA-F0-9]")

    suspend fun sendMagicPacket(
        macAddress: String,
        ipAddress: String = "",
        localIp: String = "",
        port: Int = 9,
        secureOnPassword: String? = null,
        packetCount: Int = 1,
        waitForAll: Boolean = true
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val bytes = try {
            buildMagicPacket(macAddress, secureOnPassword)
        } catch (e: IllegalArgumentException) {
            return@withContext Result.failure(e)
        }

        val targets = resolveWakeTargets(ipAddress, localIp, localBroadcastTargets())

        if (targets.isEmpty()) {
            return@withContext Result.failure(Exception("Gönderilecek geçerli hedef IP/Adres girilmedi."))
        }

        val countToSet = packetCount.coerceIn(1, 20)

        if (!waitForAll) {
            // At home the local packet is the one that counts. Looking up a DDNS name can take seconds,
            // so that packet goes out on its own.
            val sends = targets.map { host ->
                CoroutineScope(Dispatchers.IO).async { sendToHost(host, bytes, port, countToSet) }
            }
            if (sends.first().await().isSuccess) return@withContext Result.success(Unit)
            sends.forEach { it.cancel() }
        }

        val results = coroutineScope {
            targets.map { targetHost ->
                async {
                    sendToHost(targetHost, bytes, port, countToSet)
                }
            }
        }.map { it.await() }

        val successfulHosts = results.filter { it.isSuccess }
        if (successfulHosts.isNotEmpty()) {
            Result.success(Unit)
        } else {
            val errorMsg = results.mapNotNull { it.exceptionOrNull()?.message }.joinToString("; ")
            Result.failure(Exception("Paket gönderilemedi: $errorMsg"))
        }
    }

    internal fun buildMagicPacket(macAddress: String, secureOnPassword: String?): ByteArray {
        val cleanMac = macAddress.replace(HEX_CLEAN_REGEX, "")
        if (cleanMac.length != 12) {
            throw IllegalArgumentException("Geçersiz MAC adresi. 12 haneli hex olmalıdır.")
        }

        val macBytes = ByteArray(6)
        for (i in 0 until 6) {
            val idx = i * 2
            macBytes[i] = cleanMac.substring(idx, idx + 2).toInt(16).toByte()
        }

        val secureOnBytes = secureOnPassword?.takeIf { it.isNotBlank() }?.let { pwd ->
            val cleanPwd = pwd.replace(HEX_CLEAN_REGEX, "")
            if (cleanPwd.length == 12) {
                ByteArray(6).apply {
                    for (i in 0 until 6) {
                        val idx = i * 2
                        this[i] = cleanPwd.substring(idx, idx + 2).toInt(16).toByte()
                    }
                }
            } else {
                null
            }
        }

        val packetSize = 6 + (16 * 6) + (secureOnBytes?.size ?: 0)
        val bytes = ByteArray(packetSize)

        for (i in 0..5) {
            bytes[i] = 0xFF.toByte()
        }

        for (i in 6 until 102 step 6) {
            System.arraycopy(macBytes, 0, bytes, i, 6)
        }

        secureOnBytes?.let {
            System.arraycopy(it, 0, bytes, 102, 6)
        }

        return bytes
    }

    internal fun resolveWakeTargets(
        ipAddress: String,
        localIp: String,
        broadcasts: List<String>
    ): List<String> {
        val local = localIp.trim()
        val wan = ipAddress.trim()
        val cleanBroadcasts = broadcasts.map { it.trim() }.filter { it.isNotBlank() }
        val privateAddress = listOf(local, wan).firstOrNull { isPrivateLanIp(it) }.orEmpty()
        val lan = subnetBroadcast(privateAddress, cleanBroadcasts)
        val targets = mutableListOf(lan)
        if (wan.isNotBlank() && wan != lan) targets.add(wan)
        if (isWanTarget(local) && local != lan) targets.add(local)
        return targets.distinct()
    }

    private fun subnetBroadcast(privateAddress: String, broadcasts: List<String>): String {
        if (isPrivateLanIp(privateAddress)) {
            val network = privateAddress.substringBeforeLast('.')
            broadcasts.firstOrNull { it.startsWith("$network.") && it.endsWith(".255") }?.let { return it }
        }
        return broadcasts.firstOrNull { it == "255.255.255.255" }
            ?: broadcasts.firstOrNull()
            ?: "255.255.255.255"
    }

    private fun isWanTarget(value: String): Boolean {
        if (value.isBlank() || isPrivateLanIp(value)) return false
        if (value == "255.255.255.255" || value.endsWith(".255")) return false
        return true
    }

    private fun isPrivateLanIp(ip: String): Boolean {
        val clean = ip.trim()
        if (clean.startsWith("10.") || clean.startsWith("192.168.")) return true
        if (clean.startsWith("172.")) {
            val second = clean.split('.').getOrNull(1)?.toIntOrNull() ?: return false
            return second in 16..31
        }
        return false
    }

    private fun localBroadcastTargets(): List<String> {
        val targets = linkedSetOf("255.255.255.255")
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return targets.toList()
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (!networkInterface.isUp || networkInterface.isLoopback) continue
                for (address in networkInterface.interfaceAddresses) {
                    val host = address.broadcast?.hostAddress ?: continue
                    if (host.contains(':')) continue
                    targets.add(host)
                }
            }
        } catch (_: Exception) {
        }
        return targets.toList()
    }

    private suspend fun sendToHost(
        host: String,
        payload: ByteArray,
        port: Int,
        count: Int
    ): Result<Int> {
        return try {
            val address = InetAddress.getAllByName(host)
                .firstOrNull { it is java.net.Inet4Address }
                ?: InetAddress.getByName(host)
            val packet = DatagramPacket(payload, payload.size, address, port)

            DatagramSocket().use { socket ->
                runCatching { socket.broadcast = true }
                var sent = 0
                repeat(count) { i ->
                    try {
                        socket.send(packet)
                        sent++
                    } catch (_: Exception) {}

                    if (count > 1 && i < count - 1) {
                        delay(50)
                    }
                }
                if (sent > 0) Result.success(sent)
                else Result.failure(Exception("$host adresine paket iletilemedi"))
            }
        } catch (e: Exception) {
            Result.failure(Exception("$host (${e.localizedMessage ?: e.message})"))
        }
    }
}