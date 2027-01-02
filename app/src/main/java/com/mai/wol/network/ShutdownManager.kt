package com.mai.wol.network

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.jcraft.jsch.Session
import com.mai.wol.data.DeviceEntity
import com.mai.wol.data.SecretCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.Properties

enum class SshKeyProblem {
    NONE,
    EMPTY,
    PUBLIC_KEY,
    INVALID
}

data class SshKeyInfo(
    val valid: Boolean,
    val typeLabel: String,
    val encrypted: Boolean,
    val problem: SshKeyProblem = if (valid) SshKeyProblem.NONE else SshKeyProblem.INVALID
)

/** Telefonun anahtar deposu kayıtlı değeri artık açamıyor. Şifreli hali karşı tarafa asla gönderilmez. */
internal class SecretUnreadableException :
    Exception("Bu telefon kayıtlı parolayı veya anahtarı artık okuyamıyor. Cihazı düzenleyip yeniden girin.")

object ShutdownManager {

    private const val COMMAND_WAIT_MS = 5000L
    private const val RELAY_WAIT_MS = 10_000L
    private const val MAX_ERROR_TEXT = 200

    /**
     * [onHostKeyLearned] is called once, on a background thread, when a device without a saved
     * server key signs in for the first time. The caller stores the key in [DeviceEntity.sshHostKey].
     */
    suspend fun executeShutdown(
        device: DeviceEntity,
        onHostKeyLearned: (String) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        when (device.shutdownType.uppercase()) {
            "SSH" -> executeSshShutdown(device, onHostKeyLearned)
            "HTTP_GET" -> executeHttpShutdown(device, "GET")
            "HTTP_POST" -> executeHttpShutdown(device, "POST")
            LgTvManager.SHUTDOWN_TYPE -> LgTvManager.powerOff(device)
            else -> Result.failure(Exception("Kapatma yöntemi yapılandırılmamış."))
        }
    }

    /** Runs one of the device's extra commands. */
    suspend fun executeCommand(
        device: DeviceEntity,
        command: String,
        onHostKeyLearned: (String) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        runSsh(device, command, onHostKeyLearned)
    }

    suspend fun testSshConnection(
        device: DeviceEntity,
        onHostKeyLearned: (String) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        runSsh(device, command = null, onHostKeyLearned)
    }

    /** Signs in to [relay] and sends the magic packet for [target] from there. */
    internal suspend fun wakeFrom(
        relay: DeviceEntity,
        target: DeviceEntity,
        packetCount: Int,
        onHostKeyLearned: (String) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!relay.shutdownType.equals("SSH", ignoreCase = true)) {
            return@withContext Result.failure(Exception("Bu cihazda SSH ayarlı değil."))
        }
        try {
            if (target.relayCommand.isBlank()) {
                val script = RelayScript.build(target, packetCount)
                runSsh(relay, "sh", onHostKeyLearned, stdin = script, isRelay = true)
            } else {
                val command = RelayScript.customCommand(target.relayCommand, target.macAddress)
                runSsh(relay, command, onHostKeyLearned, isRelay = true)
            }
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        }
    }

    /** OpenSSH style fingerprint (SHA256:...) of a saved server key, or blank if it is unreadable. */
    fun hostKeyFingerprint(savedKey: String): String = try {
        HostKey("maiwol", hexToBytes(savedKey)).getFingerPrint(JSch()).orEmpty()
    } catch (_: Exception) {
        ""
    }

    fun inspectPrivateKey(keyText: String): SshKeyInfo {
        val extracted = SshKeyText.extract(keyText)
        if (extracted.isBlank()) return SshKeyInfo(false, "", false, SshKeyProblem.EMPTY)
        if (SshKeyText.looksLikePublicKey(extracted)) {
            return SshKeyInfo(false, "", false, SshKeyProblem.PUBLIC_KEY)
        }
        return try {
            val keyPair = KeyPair.load(JSch(), extracted.toByteArray(Charsets.UTF_8), null)
            val label = when (keyPair.keyType) {
                KeyPair.RSA -> "RSA"
                KeyPair.DSA -> "DSA"
                KeyPair.ECDSA -> "ECDSA"
                KeyPair.ED25519 -> "Ed25519"
                KeyPair.ED448 -> "Ed448"
                else -> keyPair.keyTypeString.ifBlank { "SSH" }
            }
            val encrypted = keyPair.isEncrypted
            keyPair.dispose()
            SshKeyInfo(true, label, encrypted, SshKeyProblem.NONE)
        } catch (_: Exception) {
            SshKeyInfo(false, "", false, SshKeyProblem.INVALID)
        }
    }

    private fun executeSshShutdown(device: DeviceEntity, onHostKeyLearned: (String) -> Unit): Result<String> {
        val command = device.shutdownCommand.takeIf { it.isNotBlank() } ?: "shutdown /s /f /t 0"
        return runSsh(device, command, onHostKeyLearned)
    }

    private fun runSsh(
        device: DeviceEntity,
        command: String?,
        onHostKeyLearned: (String) -> Unit,
        stdin: String? = null,
        isRelay: Boolean = false
    ): Result<String> {
        val username = device.shutdownUsername.trim()
        val port = if (device.shutdownPort > 0) device.shutdownPort else 22
        val useKey = device.sshAuthType.equals("KEY", ignoreCase = true)

        if (username.isBlank()) {
            return Result.failure(Exception("SSH Kullanıcı adı boş bırakılamaz."))
        }
        val usedSecrets = if (useKey) listOf(device.sshPrivateKey, device.sshKeyPassphrase) else listOf(device.shutdownPassword)
        if (usedSecrets.any(SecretCipher::isEncrypted)) return Result.failure(SecretUnreadableException())

        val keyBytes = if (useKey) {
            val material = SshKeyText.extract(device.sshPrivateKey)
            if (material.isBlank()) {
                return Result.failure(Exception("SSH anahtarı girilmedi."))
            }
            if (SshKeyText.looksLikePublicKey(material)) {
                return Result.failure(Exception("Bu bir açık anahtar. -----BEGIN ile başlayan özel anahtarı girin."))
            }
            val keyPair = try {
                KeyPair.load(JSch(), material.toByteArray(Charsets.UTF_8), null)
            } catch (_: Exception) {
                return Result.failure(Exception("SSH anahtarı okunamadı."))
            }
            val unlocked = !keyPair.isEncrypted || keyPair.decrypt(device.sshKeyPassphrase)
            keyPair.dispose()
            if (!unlocked) {
                return Result.failure(Exception("SSH anahtar parolası hatalı veya eksik."))
            }
            material.toByteArray(Charsets.UTF_8)
        } else {
            null
        }

        val candidateHosts = listOfNotNull(
            device.localIp.trim().takeIf { it.isNotBlank() },
            device.ipAddress.trim().takeIf { it.isNotBlank() && it != device.localIp.trim() }
        ).distinct().let { hosts ->
            // A relay is used away from home, where the local address only costs time.
            if (isRelay) hosts.reversed() else hosts
        }

        if (candidateHosts.isEmpty()) {
            return Result.failure(Exception("Hedef IP veya Host adresi girilmedi."))
        }

        var lastErrorMsg = "Cihaza ulaşılamadı."
        var hostKeyErrorMsg: String? = null

        for (host in candidateHosts) {
            var session: Session? = null
            val hostKeys = PinnedHostKeyRepository(device.sshHostKey)
            try {
                if (!isTcpPortOpen(host, port, 3000)) {
                    lastErrorMsg = "$host:$port portu kapalı veya SSH servisi çalışmıyor."
                    continue
                }

                session = openSession(device, username, host, port, keyBytes, hostKeys)
                session.connect(6000)

                // Only a server that accepted the sign-in is remembered.
                hostKeys.learnedKey?.let(onHostKeyLearned)

                if (command == null) {
                    session.disconnect()
                    return Result.success(host)
                }

                val channel = session.openChannel("exec") as ChannelExec
                val errorOutput = BoundedOutputStream(MAX_ERROR_TEXT)
                channel.setCommand(command)
                channel.setErrStream(errorOutput)
                stdin?.let { channel.setInputStream(ByteArrayInputStream(it.toByteArray(Charsets.UTF_8))) }
                channel.connect(5000)

                val deadline = System.currentTimeMillis() + if (isRelay) RELAY_WAIT_MS else COMMAND_WAIT_MS
                while (!channel.isClosed && System.currentTimeMillis() < deadline) {
                    Thread.sleep(100)
                }

                // -1: no exit code. The machine went down or is still busy, so the command was accepted.
                val finished = channel.isClosed
                val exitStatus = if (finished) channel.exitStatus else -1

                channel.disconnect()
                session.disconnect()

                if (exitStatus > 0) {
                    val reason = errorOutput.toString("UTF-8").trim()
                    val detail = if (reason.isEmpty()) "" else ": $reason"
                    return Result.failure(Exception("Komut başarısız oldu (çıkış kodu $exitStatus)$detail"))
                }
                // A relay stays on, so silence means the packet was not sent.
                if (isRelay && !finished) {
                    return Result.failure(Exception("Komut zamanında bitmedi."))
                }
                return Result.success("Komut iletildi ($host): $command")
            } catch (e: Exception) {
                val err = e.localizedMessage ?: e.message ?: ""
                if (hostKeys.mismatch) {
                    hostKeyErrorMsg = "Sunucu kimliği değişmiş ($host). Şifre gönderilmedi. " +
                        "Bilgisayarı yeniden kurduysanız cihazı düzenleyip kayıtlı kimliği unutturun."
                }
                lastErrorMsg = when {
                    err.contains("Auth fail", ignoreCase = true) || err.contains("Auth cancel", ignoreCase = true) ->
                        if (keyBytes != null) "SSH anahtarı reddedildi!" else "Kullanıcı adı veya Şifre hatalı!"
                    err.contains("invalid privatekey", ignoreCase = true) ->
                        "SSH anahtarı okunamadı veya parola hatalı."
                    else -> "SSH Hatası ($host): $err"
                }
                try { session?.disconnect() } catch (_: Exception) {}
            }
        }

        return Result.failure(Exception(hostKeyErrorMsg ?: lastErrorMsg))
    }

    private fun openSession(
        device: DeviceEntity,
        username: String,
        host: String,
        port: Int,
        keyBytes: ByteArray?,
        hostKeys: PinnedHostKeyRepository
    ): Session {
        val jsch = JSch()
        jsch.hostKeyRepository = hostKeys
        if (keyBytes != null) {
            val passphrase = device.sshKeyPassphrase.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
            jsch.addIdentity("maiwol", keyBytes, null, passphrase)
        }

        val session = jsch.getSession(username, host, port)
        if (keyBytes == null) {
            session.setPassword(device.shutdownPassword)
        }

        val config = Properties()
        config["StrictHostKeyChecking"] = "yes"
        config["PreferredAuthentications"] = if (keyBytes != null) "publickey" else "password,keyboard-interactive"
        session.setConfig(config)
        session.timeout = 6000
        return session
    }

    private fun isTcpPortOpen(host: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun executeHttpShutdown(device: DeviceEntity, method: String): Result<String> {
        val urlStr = device.shutdownHttpUrl.trim()
        if (urlStr.isBlank()) {
            return Result.failure(Exception("HTTP Webhook URL adresi belirtilmedi."))
        }

        if (device.shutdownUsername.isNotBlank() && SecretCipher.isEncrypted(device.shutdownPassword)) {
            return Result.failure(SecretUnreadableException())
        }

        var connection: HttpURLConnection? = null
        return try {
            val url = URL(urlStr)
            if (url.protocol.equals("http", ignoreCase = true) && !isLocalHost(url.host)) {
                return Result.failure(
                    Exception("Şifresiz http:// yalnızca yerel ağdaki adreslerde kullanılabilir. İnternet adresleri için https:// kullanın.")
                )
            }
            connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = method
            connection.connectTimeout = 6000
            connection.readTimeout = 6000

            if (device.shutdownUsername.isNotBlank() && device.shutdownPassword.isNotBlank()) {
                val userCredentials = "${device.shutdownUsername}:${device.shutdownPassword}"
                val basicAuth = "Basic " + android.util.Base64.encodeToString(userCredentials.toByteArray(), android.util.Base64.NO_WRAP)
                connection.setRequestProperty("Authorization", basicAuth)
            }

            val responseCode = connection.responseCode

            runCatching { connection.inputStream?.close() }
            runCatching { connection.errorStream?.close() }

            if (responseCode in 200..299) {
                Result.success("HTTP İsteği Başarılı (Kod: $responseCode)")
            } else {
                Result.failure(Exception("HTTP Sunucu Hatası: $responseCode"))
            }
        } catch (e: Exception) {
            Result.failure(Exception("HTTP Hatası: ${e.localizedMessage ?: e.message}"))
        } finally {
            connection?.disconnect()
        }
    }

    private fun isLocalHost(host: String): Boolean {
        val addresses = InetAddress.getAllByName(host)
        return addresses.isNotEmpty() && addresses.all(::isLocalAddress)
    }

    /** Home networks, this phone, and the private ranges VPNs such as Tailscale use. */
    internal fun isLocalAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress) return true
        val bytes = address.address
        return when (address) {
            is Inet4Address -> bytes[0].toInt() == 100 && (bytes[1].toInt() and 0xC0) == 0x40
            is Inet6Address -> (bytes[0].toInt() and 0xFE) == 0xFC
            else -> false
        }
    }
}

/** Keeps the start of a command's error text and drops the rest. */
private class BoundedOutputStream(private val limit: Int) : ByteArrayOutputStream() {
    @Synchronized
    override fun write(b: Int) {
        if (count < limit) super.write(b)
    }

    @Synchronized
    override fun write(b: ByteArray, off: Int, len: Int) {
        val room = minOf(len, limit - count)
        if (room > 0) super.write(b, off, room)
    }
}
