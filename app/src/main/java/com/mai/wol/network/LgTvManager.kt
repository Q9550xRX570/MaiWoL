package com.mai.wol.network

import com.mai.wol.data.DeviceEntity
import com.mai.wol.data.SecretCipher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Collections
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** What a TV hands over once somebody accepts the request on its screen. */
data class LgTvPairing(
    val clientKey: String,
    /** SHA-256 of the TV's certificate, or blank for an old TV that only speaks plain ws://. */
    val certificate: String,
    val wifiMac: String,
    val wiredMac: String
)

/**
 * Talks to LG webOS TVs (2014 and later) with SSAP, the protocol LG's own phone app uses.
 * Turning the TV on is not here: a TV that is off only listens for a magic packet.
 */
object LgTvManager {

    const val SHUTDOWN_TYPE = "LG_WEBOS"

    private const val CONNECT_TIMEOUT_MS = 3000
    private const val REPLY_TIMEOUT_MS = 6000
    // The TV withdraws its prompt after 120 seconds and says so.
    private const val PROMPT_TIMEOUT_MS = 130_000

    /** 3001 is TLS. Newer firmware refuses 3000, and the oldest TVs do not have 3001. */
    internal data class Ports(val secure: Int = 3001, val plain: Int = 3000)

    // Asking with a key the TV has dropped makes it show a prompt. Status checks must not repeat that.
    private val rejectedKeys: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    /** Shows the prompt on the TV and waits for the answer. Cancelling the coroutine hangs up. */
    suspend fun pair(device: DeviceEntity): Result<LgTvPairing> = pair(device, Ports())

    internal suspend fun pair(device: DeviceEntity, ports: Ports): Result<LgTvPairing> =
        onEachHost(device) { address ->
            // Pairing starts over, so neither the old key nor the old certificate counts.
            withConnection(address, savedCertificate = "", ports) { connection, certificate ->
                val key = register(connection, clientKey = "", mayPrompt = true)
                val info = runCatching {
                    request(connection, "ssap://com.webos.service.connectionmanager/getinfo")
                }.getOrNull()
                LgTvPairing(
                    clientKey = key,
                    certificate = certificate,
                    wifiMac = readMac(info, "wifiInfo"),
                    wiredMac = readMac(info, "wiredInfo")
                )
            }
        }

    suspend fun powerOff(device: DeviceEntity): Result<String> = powerOff(device, Ports())

    internal suspend fun powerOff(device: DeviceEntity, ports: Ports): Result<String> {
        if (device.tvClientKey.isBlank()) {
            return Result.failure(LgTvException("TV henüz eşleştirilmedi. Cihazı düzenleyip \"TV ile Eşleştir\"e dokunun."))
        }
        if (SecretCipher.isEncrypted(device.tvClientKey)) return Result.failure(SecretUnreadableException())
        return onEachHost(device) { address ->
            withConnection(address, device.tvCertificate, ports) { connection, _ ->
                register(connection, device.tvClientKey, mayPrompt = false)
                // In standby some TVs treat turnOff as the power button and switch on.
                if (askPowerState(connection) == false) {
                    return@withConnection "TV zaten kapalı (${address.hostAddress})"
                }
                try {
                    request(connection, "ssap://system/turnOff")
                } catch (_: IOException) {
                    // The TV often drops the line before it answers. A refusal is an LgTvException.
                }
                "Kapatma komutu iletildi (${address.hostAddress})"
            }
        }
    }

    /**
     * False when a TV that still answers on the network says it is in standby.
     * Null when it cannot be asked, so the open port has to do as the answer.
     */
    suspend fun isScreenOn(device: DeviceEntity, host: String): Boolean? = isScreenOn(device, host, Ports())

    internal suspend fun isScreenOn(device: DeviceEntity, host: String, ports: Ports): Boolean? {
        val key = device.tvClientKey
        if (key.isBlank() || SecretCipher.isEncrypted(key) || key in rejectedKeys) return null
        return onEachHost(device.copy(localIp = host, ipAddress = "")) { address ->
            withConnection(address, device.tvCertificate, ports) { connection, _ ->
                register(connection, key, mayPrompt = false)
                askPowerState(connection)
            }
        }.getOrNull()
    }

    /** For the network scan: only the TLS port, which all but the oldest TVs have. */
    internal suspend fun isListeningSecurely(host: String, timeoutMs: Int): Boolean =
        DeviceStatusChecker.isTcpOpen(host, Ports().secure, timeoutMs)

    /** True if the TV's control port is open. It says nothing about the screen. */
    internal suspend fun isListening(host: String, timeoutMs: Int): Boolean {
        val ports = Ports()
        return DeviceStatusChecker.isTcpOpen(host, ports.secure, timeoutMs) ||
            DeviceStatusChecker.isTcpOpen(host, ports.plain, timeoutMs)
    }

    private suspend fun <T> onEachHost(
        device: DeviceEntity,
        action: suspend (InetAddress) -> T
    ): Result<T> = withContext(Dispatchers.IO) {
        val hosts = listOf(device.localIp.trim(), device.ipAddress.trim()).filter { it.isNotBlank() }.distinct()
        if (hosts.isEmpty()) {
            return@withContext Result.failure(LgTvException("TV'nin yerel IP adresi girilmedi."))
        }

        var triedLocalAddress = false
        for (host in hosts) {
            try {
                val address = InetAddress.getAllByName(host).firstOrNull(ShutdownManager::isLocalAddress) ?: continue
                triedLocalAddress = true
                return@withContext Result.success(action(address))
            } catch (e: LgTvException) {
                // The TV answered. Another address would only ask the same TV again.
                ensureActive()
                return@withContext Result.failure(e)
            } catch (_: Exception) {
                ensureActive()
                triedLocalAddress = true
            }
        }
        Result.failure(
            LgTvException(
                if (triedLocalAddress) "TV'ye ulaşılamadı. Açık ve aynı ağda olduğundan emin olun."
                else "LG TV yalnızca ev ağından veya VPN üzerinden kontrol edilebilir."
            )
        )
    }

    private suspend fun <T> withConnection(
        address: InetAddress,
        savedCertificate: String,
        ports: Ports,
        action: suspend (WebSocketConnection, String) -> T
    ): T {
        val trust = PinnedCertificateTrustManager(savedCertificate)
        try {
            return withSocket(address, ports.secure, trust) { action(it, trust.seenCertificate) }
        } catch (e: ConnectFailedException) {
            if (trust.mismatch) {
                throw LgTvException("TV'nin kimliği değişmiş (${address.hostAddress}). Komut gönderilmedi. Cihazı düzenleyip yeniden eşleştirin.")
            }
            // A TV known to speak TLS is never asked over plain text: that would give its key away.
            if (savedCertificate.isNotBlank()) throw e
        }
        return withSocket(address, ports.plain, trust = null) { action(it, "") }
    }

    private suspend fun <T> withSocket(
        address: InetAddress,
        port: Int,
        trust: PinnedCertificateTrustManager?,
        action: suspend (WebSocketConnection) -> T
    ): T = coroutineScope {
        val plainSocket = Socket()
        // Blocking reads ignore cancellation. Closing the socket is what ends them.
        val hangUp = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                runCatching { plainSocket.close() }
            }
        }
        try {
            val connection = try {
                plainSocket.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
                plainSocket.soTimeout = REPLY_TIMEOUT_MS
                val socket = if (trust == null) plainSocket else startTls(plainSocket, address, port, trust)
                WebSocketConnection(socket, "${address.hostAddress}:$port").also { it.open() }
            } catch (e: IOException) {
                throw ConnectFailedException(e)
            }
            connection.use { action(it) }
        } finally {
            hangUp.cancel()
        }
    }

    private fun startTls(
        plainSocket: Socket,
        address: InetAddress,
        port: Int,
        trust: PinnedCertificateTrustManager
    ): Socket {
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(trust), null)
        val socket = context.socketFactory.createSocket(plainSocket, address.hostAddress, port, true) as SSLSocket
        socket.startHandshake()
        return socket
    }

    /** Signs in and returns the key to keep. A TV that does not know [clientKey] would show a prompt. */
    private fun register(connection: WebSocketConnection, clientKey: String, mayPrompt: Boolean): String {
        connection.sendText(registration(clientKey, signed = true))
        var reply = JSONObject(connection.receiveText(REPLY_TIMEOUT_MS))
        if (reply.optString("type") == "error") {
            // Newer firmware refuses LG's old signed request but accepts the same one without it.
            connection.sendText(registration(clientKey, signed = false))
            reply = JSONObject(connection.receiveText(REPLY_TIMEOUT_MS))
        }

        if (reply.optString("type") == "response") {
            if (!mayPrompt) {
                rejectedKeys.add(clientKey)
                throw LgTvException("TV bu telefonu artık tanımıyor. Cihazı düzenleyip yeniden eşleştirin.")
            }
            reply = try {
                JSONObject(connection.receiveText(PROMPT_TIMEOUT_MS))
            } catch (_: SocketTimeoutException) {
                throw LgTvException("TV ekranındaki istek yanıtlanmadı.")
            }
            if (reply.optString("type") == "error") {
                throw LgTvException("Bağlantı isteği TV'de onaylanmadı.")
            }
        }

        if (reply.optString("type") != "registered") {
            throw LgTvException("TV bağlantıyı reddetti: ${reply.optString("error")}")
        }
        val key = reply.optJSONObject("payload")?.optString("client-key").orEmpty().ifBlank { clientKey }
        if (key.isBlank()) throw LgTvException("TV eşleşme anahtarı göndermedi.")
        rejectedKeys.remove(key)
        return key
    }

    private fun request(connection: WebSocketConnection, uri: String): JSONObject {
        connection.sendText(
            JSONObject()
                .put("type", "request")
                .put("id", uri)
                .put("uri", uri)
                .put("payload", JSONObject())
                .toString()
        )
        val deadline = System.nanoTime() + REPLY_TIMEOUT_MS * 1_000_000L
        while (true) {
            val leftMs = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
            if (leftMs <= 0) throw SocketTimeoutException()
            val reply = JSONObject(connection.receiveText(leftMs))
            if (reply.optString("id") != uri) continue
            val payload = reply.optJSONObject("payload") ?: JSONObject()
            if (reply.optString("type") == "error" || !payload.optBoolean("returnValue", true)) {
                val reason = reply.optString("error").ifBlank { payload.optString("errorText") }
                throw LgTvException("TV komutu reddetti: $reason")
            }
            return payload
        }
    }

    /** Null if this webOS version does not say. */
    private fun askPowerState(connection: WebSocketConnection): Boolean? = try {
        isOnState(request(connection, "ssap://com.webos.service.tvpower/power/getPowerState"))
    } catch (_: LgTvException) {
        null
    }

    internal fun isOnState(payload: JSONObject): Boolean? {
        val state = payload.optString("state")
        if (state.isBlank()) return null
        if (state in OFF_STATES) return false
        // While shutting down the state is still "Active" and only "processing" tells.
        val processing = payload.optString("processing").lowercase()
        return OFF_PROCESSING.none { it in processing }
    }

    private fun readMac(info: JSONObject?, name: String): String {
        val mac = info?.optJSONObject(name)?.optString("macAddress").orEmpty()
        val digits = mac.filter { it.isLetterOrDigit() }.uppercase()
        if (digits.length != 12 || digits.any { it !in "0123456789ABCDEF" } || digits.all { it == '0' }) return ""
        return digits.chunked(2).joinToString(":")
    }

    internal fun registration(clientKey: String, signed: Boolean): String {
        val manifest = JSONObject()
            .put("manifestVersion", 1)
            .put("appVersion", "1.1")
            .put("permissions", JSONArray(PERMISSIONS))
        if (signed) {
            manifest.put("signed", JSONObject(SIGNED_MANIFEST))
            manifest.put(
                "signatures",
                JSONArray().put(JSONObject().put("signatureVersion", 1).put("signature", MANIFEST_SIGNATURE))
            )
        }
        val payload = JSONObject()
            .put("forcePairing", false)
            .put("pairingType", "PROMPT")
            .put("manifest", manifest)
        if (clientKey.isNotBlank()) payload.put("client-key", clientKey)
        return JSONObject()
            .put("type", "register")
            .put("id", "register_0")
            .put("payload", payload)
            .toString()
    }

    private val OFF_STATES = setOf("Power Off", "Suspend", "Active Standby")
    private val OFF_PROCESSING = listOf("power off", "active standby", "suspend")

    // MaiWoL only needs CONTROL_POWER, READ_POWER_STATE and READ_NETWORK_STATE. The rest is the list
    // other webOS remotes send, kept whole because TVs are only known to accept it that way.
    private val PERMISSIONS = listOf(
        "LAUNCH", "LAUNCH_WEBAPP", "APP_TO_APP", "CLOSE", "TEST_OPEN", "TEST_PROTECTED", "CONTROL_AUDIO",
        "CONTROL_DISPLAY", "CONTROL_INPUT_JOYSTICK", "CONTROL_INPUT_MEDIA_RECORDING",
        "CONTROL_INPUT_MEDIA_PLAYBACK", "CONTROL_INPUT_TV", "CONTROL_POWER", "CONTROL_TV_SCREEN",
        "READ_APP_STATUS", "READ_CURRENT_CHANNEL", "READ_INPUT_DEVICE_LIST", "READ_NETWORK_STATE",
        "READ_RUNNING_APPS", "READ_TV_CHANNEL_LIST", "WRITE_NOTIFICATION_TOAST", "READ_POWER_STATE",
        "READ_COUNTRY_INFO", "CONTROL_INPUT_TEXT", "CONTROL_MOUSE_AND_KEYBOARD", "READ_INSTALLED_APPS",
        "READ_SETTINGS"
    )

    // LG's published test manifest. Every third-party webOS remote sends it, and the signature
    // covers this exact content, so nothing in it can be renamed.
    private const val SIGNED_MANIFEST = """{
        "created": "20140509",
        "appId": "com.lge.test",
        "vendorId": "com.lge",
        "localizedAppNames": {"": "LG Remote App", "ko-KR": "리모컨 앱", "zxx-XX": "ЛГ Rэмotэ AПП"},
        "localizedVendorNames": {"": "LG Electronics"},
        "permissions": ["TEST_SECURE", "CONTROL_INPUT_TEXT", "CONTROL_MOUSE_AND_KEYBOARD",
            "READ_INSTALLED_APPS", "READ_LGE_SDX", "READ_NOTIFICATIONS", "SEARCH", "WRITE_SETTINGS",
            "WRITE_NOTIFICATION_ALERT", "CONTROL_POWER", "READ_CURRENT_CHANNEL", "READ_RUNNING_APPS",
            "READ_UPDATE_INFO", "UPDATE_FROM_REMOTE_APP", "READ_LGE_TV_INPUT_EVENTS", "READ_TV_CURRENT_TIME"],
        "serial": "2f930e2d2cfe083771f68e4fe7bb07"
    }"""

    private const val MANIFEST_SIGNATURE =
        "eyJhbGdvcml0aG0iOiJSU0EtU0hBMjU2Iiwia2V5SWQiOiJ0ZXN0LXNpZ25pbmctY2VydCIsInNpZ25hdHVyZVZl" +
            "cnNpb24iOjF9.hrVRgjCwXVvE2OOSpDZ58hR+59aFNwYDyjQgKk3auukd7pcegmE2CzPCa0bJ0ZsRAcKkCTJrWo5" +
            "iDzNhMBWRyaMOv5zWSrthlf7G128qvIlpMT0YNY+n/FaOHE73uLrS/g7swl3/qH/BGFG2Hu4RlL48eb3lLKqTt2x" +
            "KHdCs6Cd4RMfJPYnzgvI4BNrFUKsjkcu+WD4OO2A27Pq1n50cMchmcaXadJhGrOqH5YmHdOCj5NSHzJYrsW0HPlp" +
            "uAx/ECMeIZYDh6RMqaFM2DXzdKX9NmmyqzJ3o/0lkk/N97gfVRLW5hA29yeAwaCViZNCP8iC9aO0q9fQojoa7NQn" +
            "Atw=="
}

/** A reason the user can act on. Its message is shown as it is. */
class LgTvException(message: String) : Exception(message)

private class ConnectFailedException(cause: IOException) : IOException(cause.message, cause)

/**
 * TVs sign their own certificate, so there is no authority to check it with. The one seen while
 * pairing is remembered, and afterwards any other is refused before the key is sent.
 */
private class PinnedCertificateTrustManager(private val saved: String) : X509TrustManager {

    var seenCertificate = ""
        private set

    var mismatch = false
        private set

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val certificate = chain?.firstOrNull() ?: throw CertificateException("No certificate")
        val fingerprint = bytesToHex(MessageDigest.getInstance("SHA-256").digest(certificate.encoded))
        if (saved.isNotBlank() && !saved.equals(fingerprint, ignoreCase = true)) {
            mismatch = true
            throw CertificateException("Certificate changed")
        }
        seenCertificate = fingerprint
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("Not a server")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
