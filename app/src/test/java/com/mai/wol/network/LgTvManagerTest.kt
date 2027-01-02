package com.mai.wol.network

import com.mai.wol.data.DeviceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.DefaultSSLWebSocketServerFactory
import org.java_websocket.server.WebSocketServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

class LgTvManagerTest {

    private val started = mutableListOf<FakeTv>()

    @After
    fun stopTvs() = started.forEach { it.stop(500) }

    @Test
    fun pairingReturnsKeyCertificateAndMacAddresses() = runBlocking {
        val tv = tv(secure = true)

        val pairing = LgTvManager.pair(device(), secureOnly(tv)).getOrThrow()

        assertEquals("key-1", pairing.clientKey)
        assertEquals(64, pairing.certificate.length)
        assertEquals("AA:BB:CC:00:11:22", pairing.wifiMac)
        assertEquals("AA:BB:CC:00:11:33", pairing.wiredMac)
        assertEquals(1, tv.prompts)
    }

    @Test
    fun pairedTvIsTurnedOffWithoutAnotherPrompt() = runBlocking {
        val tv = tv(secure = true)
        val device = paired(tv)

        assertTrue(LgTvManager.powerOff(device, secureOnly(tv)).isSuccess)

        assertTrue("ssap://system/turnOff" in tv.requests)
        assertEquals(1, tv.prompts)
    }

    @Test
    fun droppedLineAfterTurnOffIsSuccess() = runBlocking {
        val tv = tv(secure = true) { dropOnTurnOff = true }
        assertTrue(LgTvManager.powerOff(paired(tv), secureOnly(tv)).isSuccess)
        assertTrue("ssap://system/turnOff" in tv.requests)
    }

    @Test
    fun refusedTurnOffIsReported() = runBlocking {
        val tv = tv(secure = true) { refuseTurnOff = true }
        val error = LgTvManager.powerOff(paired(tv), secureOnly(tv)).exceptionOrNull()
        assertTrue("$error", error?.message.orEmpty().contains("401"))
    }

    @Test
    fun tvInStandbyIsNotSentTurnOff() = runBlocking {
        val tv = tv(secure = true) { state = "Active Standby" }
        val device = paired(tv)

        assertTrue(LgTvManager.powerOff(device, secureOnly(tv)).isSuccess)

        assertFalse("ssap://system/turnOff" in tv.requests)
        assertEquals(false, LgTvManager.isScreenOn(device, "127.0.0.1", secureOnly(tv)))
    }

    @Test
    fun changedCertificateStopsBeforeTheKeyIsSent() = runBlocking {
        val tv = tv(secure = true)
        val plain = tv(secure = false)
        val device = paired(tv).copy(tvCertificate = "00".repeat(32))
        val messagesBefore = tv.messages.size

        val result = LgTvManager.powerOff(device, LgTvManager.Ports(tv.port, plain.port))

        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("kimliği değişmiş"))
        assertEquals(messagesBefore, tv.messages.size)
        assertTrue(plain.messages.isEmpty())
    }

    @Test
    fun tvPairedOverTlsIsNeverAskedInPlainText() = runBlocking {
        val plain = tv(secure = false)
        val device = device().copy(tvClientKey = "key-1", tvCertificate = "00".repeat(32))

        assertTrue(LgTvManager.powerOff(device, LgTvManager.Ports(freePort(), plain.port)).isFailure)
        assertTrue(plain.messages.isEmpty())
    }

    @Test
    fun oldTvWithoutTlsWorksOverPlainPort() = runBlocking {
        val tv = tv(secure = false) { state = null }
        val ports = LgTvManager.Ports(freePort(), tv.port)

        val pairing = LgTvManager.pair(device(), ports).getOrThrow()
        assertEquals("", pairing.certificate)
        assertTrue(LgTvManager.powerOff(device().copy(tvClientKey = pairing.clientKey), ports).isSuccess)
        assertTrue("ssap://system/turnOff" in tv.requests)
    }

    @Test
    fun firmwareThatRefusesTheSignatureGetsAnUnsignedRequest() = runBlocking {
        val tv = tv(secure = true) { refuseSigned = true }
        assertTrue(LgTvManager.powerOff(paired(tv), secureOnly(tv)).isSuccess)
        assertTrue("ssap://system/turnOff" in tv.requests)
    }

    @Test
    fun declinedPromptIsReportedAndNotRepeated() = runBlocking {
        val tv = tv(secure = true) { answer = Answer.DECLINE }
        val device = device().copy(ipAddress = "localhost")

        val error = LgTvManager.pair(device, secureOnly(tv)).exceptionOrNull()

        assertTrue("$error", error?.message.orEmpty().contains("onaylanmadı"))
        assertEquals(1, tv.prompts)
    }

    @Test
    fun statusChecksDoNotKeepPromptingWithAForgottenKey() = runBlocking {
        val tv = tv(secure = true)
        val device = device().copy(tvClientKey = "forgotten-by-tv")

        repeat(3) { assertNull(LgTvManager.isScreenOn(device, "127.0.0.1", secureOnly(tv))) }

        assertEquals(1, tv.prompts)
    }

    @Test
    fun cancellingHangsUpWhileThePromptIsOpen() = runBlocking {
        val tv = tv(secure = true) { answer = Answer.IGNORE }
        val job = launch(Dispatchers.Default) { LgTvManager.pair(device(), secureOnly(tv)) }
        withTimeout(10_000) { while (tv.prompts == 0) delay(20) }

        job.cancel()

        withTimeout(5_000) { job.join() }
        assertTrue(tv.hungUp.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun internetAddressIsRefused() = runBlocking {
        val device = device().copy(localIp = "8.8.8.8", tvClientKey = "key-1")
        val error = LgTvManager.powerOff(device).exceptionOrNull()
        assertTrue("$error", error?.message.orEmpty().contains("ev ağından"))
    }

    @Test
    fun unpairedTvIsNotContacted() = runBlocking {
        val tv = tv(secure = true)
        assertTrue(LgTvManager.powerOff(device(), secureOnly(tv)).isFailure)
        assertTrue(tv.messages.isEmpty())
    }

    @Test
    fun powerStateIsReadTheWayTheTvReportsIt() {
        assertEquals(true, LgTvManager.isOnState(JSONObject("""{"state":"Active"}""")))
        assertEquals(true, LgTvManager.isOnState(JSONObject("""{"state":"Active","processing":"Request Screen Saver"}""")))
        assertEquals(false, LgTvManager.isOnState(JSONObject("""{"state":"Active","processing":"Request Power Off"}""")))
        assertEquals(false, LgTvManager.isOnState(JSONObject("""{"state":"Suspend"}""")))
        assertNull(LgTvManager.isOnState(JSONObject("{}")))
    }

    private fun device() = DeviceEntity(name = "Salon", macAddress = "", localIp = "127.0.0.1", shutdownType = "LG_WEBOS")

    private suspend fun paired(tv: FakeTv): DeviceEntity {
        val pairing = LgTvManager.pair(device(), secureOnly(tv)).getOrThrow()
        return device().copy(tvClientKey = pairing.clientKey, tvCertificate = pairing.certificate)
    }

    private fun secureOnly(tv: FakeTv) = LgTvManager.Ports(secure = tv.port, plain = freePort())

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun tv(secure: Boolean, configure: FakeTv.() -> Unit = {}): FakeTv {
        val tv = FakeTv().apply(configure)
        if (secure) tv.setWebSocketFactory(DefaultSSLWebSocketServerFactory(tls))
        tv.isReuseAddr = true
        tv.start()
        assertTrue(tv.ready.await(10, TimeUnit.SECONDS))
        started += tv
        return tv
    }

    enum class Answer { ACCEPT, DECLINE, IGNORE }

    /** Answers like webOS does. The WebSocket side is an independent library, not MaiWoL's own code. */
    class FakeTv : WebSocketServer(InetSocketAddress("127.0.0.1", 0), 1) {
        var answer = Answer.ACCEPT
        var state: String? = "Active"
        var refuseSigned = false
        var refuseTurnOff = false
        var dropOnTurnOff = false

        val ready = CountDownLatch(1)
        val hungUp = CountDownLatch(1)
        val messages = CopyOnWriteArrayList<String>()
        val requests = CopyOnWriteArrayList<String>()

        @Volatile
        var prompts = 0

        override fun onStart() = ready.countDown()
        override fun onOpen(conn: WebSocket, handshake: ClientHandshake) = Unit
        override fun onClose(conn: WebSocket, code: Int, reason: String?, remote: Boolean) = hungUp.countDown()
        override fun onError(conn: WebSocket?, ex: Exception) = Unit

        override fun onMessage(conn: WebSocket, message: String) {
            messages += message
            val json = JSONObject(message)
            if (json.getString("type") == "register") register(conn, json.getJSONObject("payload"))
            else request(conn, json.getString("id"), json.getString("uri"))
        }

        private fun register(conn: WebSocket, payload: JSONObject) {
            val manifest = payload.getJSONObject("manifest")
            if (refuseSigned && manifest.has("signed")) {
                conn.send("""{"type":"error","id":"register_0","error":"403 invalid signature","payload":{}}""")
                return
            }
            if (payload.optString("client-key") != "key-1") {
                prompts++
                conn.send("""{"type":"response","id":"register_0","payload":{"pairingType":"PROMPT","returnValue":true}}""")
                conn.sendPing()
                if (answer == Answer.IGNORE) return
                if (answer == Answer.DECLINE) {
                    conn.send("""{"type":"error","id":"register_0","error":"403 User denied access","payload":""}""")
                    return
                }
            }
            conn.send("""{"type":"registered","id":"register_0","payload":{"client-key":"key-1"}}""")
        }

        private fun request(conn: WebSocket, id: String, uri: String) {
            requests += uri
            val payload = JSONObject().put("returnValue", true)
            when (uri) {
                "ssap://com.webos.service.tvpower/power/getPowerState" -> {
                    if (state == null) {
                        conn.send("""{"type":"error","id":"$id","error":"404 no such service or method","payload":{}}""")
                        return
                    }
                    payload.put("state", state)
                }
                "ssap://com.webos.service.connectionmanager/getinfo" -> payload
                    .put("wifiInfo", JSONObject().put("macAddress", "aa:bb:cc:00:11:22"))
                    .put("wiredInfo", JSONObject().put("macAddress", "aa:bb:cc:00:11:33"))
                    // Long enough for the 64-bit frame length.
                    .put("padding", "ş".repeat(70_000))
                "ssap://system/turnOff" -> {
                    if (dropOnTurnOff) {
                        conn.closeConnection(1006, "power off")
                        return
                    }
                    if (refuseTurnOff) {
                        conn.send("""{"type":"error","id":"$id","error":"401 insufficient permissions","payload":{}}""")
                        return
                    }
                }
            }
            conn.send(JSONObject().put("type", "response").put("id", id).put("payload", payload).toString())
        }
    }

    companion object {
        private lateinit var tls: SSLContext

        @BeforeClass
        @JvmStatic
        fun createSelfSignedCertificate() {
            val file = Files.createTempFile("maiwol-tv", ".p12").toFile().also { it.delete() }
            val password = "changeit"
            val keytool = File(System.getProperty("java.home"), "bin/keytool").path
            val process = ProcessBuilder(
                keytool, "-genkeypair", "-alias", "tv", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=LGE TV",
                "-validity", "30", "-storetype", "PKCS12", "-keystore", file.path, "-storepass", password
            ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(output, 0, process.waitFor())

            val store = KeyStore.getInstance("PKCS12")
            file.inputStream().use { store.load(it, password.toCharArray()) }
            file.delete()
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            keys.init(store, password.toCharArray())
            tls = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        }
    }
}
