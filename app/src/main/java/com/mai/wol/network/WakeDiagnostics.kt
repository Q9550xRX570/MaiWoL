package com.mai.wol.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.mai.wol.data.DeviceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.InetAddress

enum class PhoneLink { NONE, LAN, MOBILE }

data class PhoneNetwork(
    val link: PhoneLink,
    val vpn: Boolean = false,
    val local: LocalIpv4? = null
)

enum class CheckLevel { OK, WARNING, PROBLEM }

enum class WakeCheck(val level: CheckLevel) {
    MAC_OK(CheckLevel.OK),
    MAC_INVALID(CheckLevel.PROBLEM),
    MAC_RANDOM(CheckLevel.WARNING),
    SECURE_ON_INVALID(CheckLevel.PROBLEM),
    SECURE_ON_SET(CheckLevel.WARNING),
    NO_NETWORK(CheckLevel.PROBLEM),
    VPN_ACTIVE(CheckLevel.WARNING),
    SAME_NETWORK(CheckLevel.OK),
    LOCAL_IP_MISSING(CheckLevel.WARNING),
    AWAY_WITHOUT_WAN(CheckLevel.PROBLEM),
    WAN_PRIVATE(CheckLevel.PROBLEM),
    WAN_CARRIER_NAT(CheckLevel.PROBLEM),
    WAN_NOT_FOUND(CheckLevel.PROBLEM),
    WAN_NEEDS_ROUTER(CheckLevel.WARNING),
    RELAY_USED(CheckLevel.OK)
}

enum class ComputerOs { WINDOWS, LINUX, MAC }

enum class WakeSymptom { NEVER, NOT_FROM_OFF, NOT_AWAY, SOMETIMES }

enum class WakeStep {
    CABLE,
    BIOS_WAKE,
    BIOS_DEEP_SLEEP,
    WINDOWS_ADAPTER,
    WINDOWS_FAST_STARTUP,
    LINUX_ENABLE,
    LINUX_KEEP,
    MAC_WAKE,
    MAC_ONLY_SLEEP,
    SAME_NETWORK,
    ROUTER_FORWARD,
    ROUTER_FIXED_ADDRESS,
    PUBLIC_ADDRESS,
    USE_RELAY
}

sealed interface WakeTestResult {
    data object AlreadyOn : WakeTestResult
    data class SendFailed(val reason: String) : WakeTestResult
    data class Woke(val seconds: Int) : WakeTestResult
    data object NoAnswer : WakeTestResult
}

/** What the "Why won't it wake?" screen checks and suggests. */
object WakeDiagnostics {

    const val TEST_SECONDS = 180

    suspend fun isPhoneOnSameNetwork(context: Context, device: DeviceEntity): Boolean =
        withContext(Dispatchers.IO) { isOnSameNetwork(device, readPhoneNetwork(context)) }

    /** False when no saved address could answer from where the phone is now. */
    suspend fun canPhoneSee(context: Context, device: DeviceEntity): Boolean = withContext(Dispatchers.IO) {
        canSee(device, readPhoneNetwork(context))
    }

    internal fun canSee(device: DeviceEntity, phone: PhoneNetwork): Boolean {
        val hasPublicAddress = device.ipAddress.isNotBlank() && !isPrivate(device.ipAddress)
        return when {
            phone.link == PhoneLink.NONE -> false
            hasPublicAddress || isOnSameNetwork(device, phone) -> true
            else -> phone.vpn && lanAddress(device).isNotEmpty()
        }
    }

    suspend fun check(context: Context, device: DeviceEntity): List<WakeCheck> = withContext(Dispatchers.IO) {
        val phone = readPhoneNetwork(context)
        val wan = device.ipAddress.trim()
        // Only look the name up when the packet has to travel over the internet.
        val wanAddress = if (wan.isNotEmpty() && phone.link != PhoneLink.NONE && !isOnSameNetwork(device, phone)) {
            runCatching { InetAddress.getByName(wan) }.getOrNull()
        } else {
            null
        }
        evaluate(device, phone, wanAddress)
    }

    internal fun evaluate(device: DeviceEntity, phone: PhoneNetwork, wanAddress: InetAddress?): List<WakeCheck> =
        buildList {
            add(checkMac(device.macAddress))

            val secureOn = device.secureOnPassword.orEmpty()
            if (secureOn.isNotBlank()) {
                add(if (hexDigits(secureOn).length == 12) WakeCheck.SECURE_ON_SET else WakeCheck.SECURE_ON_INVALID)
            }

            if (phone.link == PhoneLink.NONE) {
                add(WakeCheck.NO_NETWORK)
                return@buildList
            }
            if (phone.vpn) add(WakeCheck.VPN_ACTIVE)

            val hasWan = device.ipAddress.isNotBlank() && !isPrivate(device.ipAddress)
            when {
                isOnSameNetwork(device, phone) -> add(WakeCheck.SAME_NETWORK)
                device.relayDeviceId != 0L -> add(WakeCheck.RELAY_USED)
                // Without a local address, or behind a VPN, being at home cannot be ruled out.
                phone.link == PhoneLink.LAN && !hasWan && (phone.vpn || lanAddress(device).isEmpty()) -> {
                    if (lanAddress(device).isEmpty()) add(WakeCheck.LOCAL_IP_MISSING)
                }
                device.ipAddress.isBlank() -> add(WakeCheck.AWAY_WITHOUT_WAN)
                !hasWan -> add(if (device.localIp.isBlank()) WakeCheck.AWAY_WITHOUT_WAN else WakeCheck.WAN_PRIVATE)
                wanAddress == null -> add(WakeCheck.WAN_NOT_FOUND)
                isCarrierNat(wanAddress) -> add(WakeCheck.WAN_CARRIER_NAT)
                ShutdownManager.isLocalAddress(wanAddress) -> add(WakeCheck.WAN_PRIVATE)
                else -> add(WakeCheck.WAN_NEEDS_ROUTER)
            }
        }

    /** The likeliest cause for the symptom comes first. */
    fun steps(os: ComputerOs, symptom: WakeSymptom): List<WakeStep> {
        val enable = when (os) {
            ComputerOs.WINDOWS -> listOf(WakeStep.WINDOWS_ADAPTER, WakeStep.WINDOWS_FAST_STARTUP)
            ComputerOs.LINUX -> listOf(WakeStep.LINUX_ENABLE, WakeStep.LINUX_KEEP)
            ComputerOs.MAC -> listOf(WakeStep.MAC_WAKE, WakeStep.MAC_ONLY_SLEEP)
        }
        // Macs have no BIOS menu.
        val bios = if (os == ComputerOs.MAC) emptyList() else listOf(WakeStep.BIOS_WAKE, WakeStep.BIOS_DEEP_SLEEP)
        return when (symptom) {
            WakeSymptom.NEVER -> listOf(WakeStep.CABLE) + bios.take(1) + enable + bios.drop(1) + WakeStep.SAME_NETWORK
            WakeSymptom.NOT_FROM_OFF -> when (os) {
                ComputerOs.WINDOWS -> listOf(WakeStep.WINDOWS_FAST_STARTUP, WakeStep.BIOS_DEEP_SLEEP, WakeStep.BIOS_WAKE)
                ComputerOs.LINUX -> listOf(WakeStep.LINUX_KEEP, WakeStep.BIOS_DEEP_SLEEP, WakeStep.BIOS_WAKE)
                ComputerOs.MAC -> listOf(WakeStep.MAC_ONLY_SLEEP)
            }
            WakeSymptom.NOT_AWAY -> listOf(WakeStep.ROUTER_FORWARD, WakeStep.ROUTER_FIXED_ADDRESS, WakeStep.PUBLIC_ADDRESS, WakeStep.USE_RELAY)
            WakeSymptom.SOMETIMES -> when (os) {
                ComputerOs.WINDOWS -> listOf(WakeStep.WINDOWS_FAST_STARTUP)
                ComputerOs.LINUX -> listOf(WakeStep.LINUX_KEEP)
                ComputerOs.MAC -> listOf(WakeStep.MAC_ONLY_SLEEP)
            } + bios.drop(1) + WakeStep.ROUTER_FIXED_ADDRESS + WakeStep.SAME_NETWORK
        }
    }

    /** Wakes the computer and watches it long enough for a full start, unlike the badge on the card. */
    suspend fun runWakeTest(
        isUp: suspend () -> Boolean,
        send: suspend () -> Result<Unit>,
        timeoutMs: Long = TEST_SECONDS * 1000L,
        pollMs: Long = 2000L,
        now: () -> Long = { System.nanoTime() / 1_000_000 }
    ): WakeTestResult {
        if (isUp()) return WakeTestResult.AlreadyOn
        send().onFailure { return WakeTestResult.SendFailed(it.message.orEmpty()) }
        val start = now()
        while (now() - start < timeoutMs) {
            delay(pollMs)
            if (isUp()) return WakeTestResult.Woke(((now() - start) / 1000).toInt())
        }
        return WakeTestResult.NoAnswer
    }

    internal fun readPhoneNetwork(context: Context): PhoneNetwork {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val capabilities = manager?.activeNetwork?.let(manager::getNetworkCapabilities)
            ?: return PhoneNetwork(PhoneLink.NONE)
        val lan = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        return PhoneNetwork(
            link = if (lan) PhoneLink.LAN else PhoneLink.MOBILE,
            vpn = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            local = NetworkScanner.getLocalIpv4(context)
        )
    }

    private fun checkMac(mac: String): WakeCheck {
        val digits = hexDigits(mac)
        if (digits.length != 12 || digits.all { it == '0' }) return WakeCheck.MAC_INVALID
        val firstByte = digits.take(2).toInt(16)
        return when {
            // A network card never has a group address. FF:FF:FF:FF:FF:FF is one as well.
            firstByte and 1 != 0 -> WakeCheck.MAC_INVALID
            firstByte and 2 != 0 -> WakeCheck.MAC_RANDOM
            else -> WakeCheck.MAC_OK
        }
    }

    internal fun isOnSameNetwork(device: DeviceEntity, phone: PhoneNetwork): Boolean {
        val local = phone.local ?: return false
        return phone.link == PhoneLink.LAN && !phone.vpn &&
            sameIpv4Subnet(local.address, lanAddress(device), prefixForLanCompare(local.prefixLength))
    }

    internal fun lanAddress(device: DeviceEntity): String {
        val local = device.localIp.trim()
        if (local.isNotEmpty()) return local
        return device.ipAddress.trim().takeIf(::isPrivate).orEmpty()
    }

    /** Private only when written as an address. Names are judged after the lookup. */
    internal fun isPrivate(value: String): Boolean {
        val address = ipv4ToInt(value) ?: return false
        val first = address ushr 24
        val second = (address ushr 16) and 0xFF
        return first == 10 || first == 127 || (first == 172 && second in 16..31) || (first == 192 && second == 168)
    }

    private fun isCarrierNat(address: InetAddress): Boolean {
        val bytes = address.address
        return bytes.size == 4 && bytes[0].toInt() == 100 && (bytes[1].toInt() and 0xC0) == 0x40
    }

    private fun hexDigits(value: String): String = value.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
}
