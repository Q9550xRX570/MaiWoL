package com.mai.wol.network

import com.mai.wol.data.DeviceEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class WebhookAddressTest {

    private fun isLocal(ip: String) = ShutdownManager.isLocalAddress(InetAddress.getByName(ip))

    private fun device(url: String) = DeviceEntity(
        name = "Priz",
        macAddress = "AA:BB:CC:DD:EE:FF",
        shutdownType = "HTTP_GET",
        shutdownHttpUrl = url
    )

    @Test
    fun homeAndVpnAddressesAreLocal() {
        listOf("192.168.1.5", "10.0.0.2", "172.16.0.1", "127.0.0.1", "169.254.1.1", "100.64.0.1", "100.127.255.254", "::1", "fe80::1", "fd12::1")
            .forEach { assertTrue(it, isLocal(it)) }
    }

    @Test
    fun internetAddressesAreNotLocal() {
        listOf("8.8.8.8", "172.32.0.1", "100.63.255.255", "100.128.0.1", "192.169.1.1", "2001:4860:4860::8888")
            .forEach { assertTrue(it, !isLocal(it)) }
    }

    @Test
    fun plainHttpToTheInternetIsRefused() = runBlocking {
        val result = ShutdownManager.executeShutdown(device("http://8.8.8.8/off"))

        assertTrue(result.exceptionOrNull()!!.message!!.contains("https://"))
    }

    @Test
    fun plainHttpOnTheLocalNetworkIsCalledOnce() = runBlocking {
        val requests = CopyOnWriteArrayList<String>()
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        server.accept().use { client ->
                            val reader = client.getInputStream().bufferedReader()
                            requests.add(reader.readLine())
                            while (!reader.readLine().isNullOrEmpty()) Unit
                            client.getOutputStream().write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
                        }
                    }
                }
            }

            val result = ShutdownManager.executeShutdown(device("http://127.0.0.1:${server.localPort}/off"))

            assertTrue(result.isSuccess)
            assertEquals(listOf("GET /off HTTP/1.1"), requests.toList())
        }
    }
}
