package com.mai.wol.ui.diagnostics

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mai.wol.R
import com.mai.wol.data.DeviceEntity
import com.mai.wol.network.CheckLevel
import com.mai.wol.network.ComputerOs
import com.mai.wol.network.DeviceStatusChecker
import com.mai.wol.network.DeviceWaker
import com.mai.wol.network.LgTvManager
import com.mai.wol.network.WakeCheck
import com.mai.wol.network.WakeDiagnostics
import com.mai.wol.network.WakeStep
import com.mai.wol.network.WakeSymptom
import com.mai.wol.network.WakeTestResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WakeHelpScreen(
    device: DeviceEntity,
    packetCount: Int,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var checks by remember { mutableStateOf<List<WakeCheck>?>(null) }
    var os by remember { mutableStateOf(ComputerOs.WINDOWS) }
    var symptom by remember { mutableStateOf(WakeSymptom.NEVER) }
    var doneSteps by remember { mutableStateOf(emptySet<WakeStep>()) }

    LaunchedEffect(device) {
        checks = WakeDiagnostics.check(context, device)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.wake_help_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text(device.name, style = MaterialTheme.typography.titleLarge)
            }

            item { SectionTitle(R.string.wake_help_phone_checks) }
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        val results = checks
                        if (results == null) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            results.forEach { CheckRow(it) }
                        }
                    }
                }
            }

            if (device.shutdownType == LgTvManager.SHUTDOWN_TYPE) {
                item { Text(stringResource(R.string.lg_tv_help), style = MaterialTheme.typography.bodyMedium) }
            } else {
                item { SectionTitle(R.string.wake_help_computer) }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ComputerOs.entries.forEach { option ->
                                FilterChip(
                                    selected = os == option,
                                    onClick = { os = option },
                                    label = { Text(osName(option)) }
                                )
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WakeSymptom.entries.forEach { option ->
                                FilterChip(
                                    selected = symptom == option,
                                    onClick = { symptom = option },
                                    label = { Text(stringResource(symptomText(option))) }
                                )
                            }
                        }
                        Text(
                            stringResource(R.string.wake_help_steps_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                items(WakeDiagnostics.steps(os, symptom), key = { it }) { step ->
                    StepCard(
                        step = step,
                        done = step in doneSteps,
                        onToggle = { doneSteps = if (step in doneSteps) doneSteps - step else doneSteps + step }
                    )
                }
            }

            item { SectionTitle(R.string.wake_test_title) }
            item { WakeTestCard(device, packetCount) }
        }
    }
}

@Composable
private fun SectionTitle(text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun CheckRow(check: WakeCheck) {
    val (icon, tint) = when (check.level) {
        CheckLevel.OK -> Icons.Default.CheckCircle to MaterialTheme.colorScheme.primary
        CheckLevel.WARNING -> Icons.Default.Warning to MaterialTheme.colorScheme.tertiary
        CheckLevel.PROBLEM -> Icons.Default.Error to MaterialTheme.colorScheme.error
    }
    val level = when (check.level) {
        CheckLevel.OK -> R.string.check_level_ok
        CheckLevel.WARNING -> R.string.check_level_warning
        CheckLevel.PROBLEM -> R.string.check_level_problem
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, contentDescription = stringResource(level), tint = tint, modifier = Modifier.size(20.dp))
        Text(stringResource(checkText(check)), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun StepCard(step: WakeStep, done: Boolean, onToggle: () -> Unit) {
    val (title, detail) = stepText(step)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
    ) {
        Row(modifier = Modifier.padding(end = 16.dp, top = 8.dp, bottom = 12.dp)) {
            Checkbox(checked = done, onCheckedChange = { onToggle() })
            Column(modifier = Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
                if (!done) {
                    Text(
                        stringResource(detail),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun WakeTestCard(device: DeviceEntity, packetCount: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var result by remember { mutableStateOf<WakeTestResult?>(null) }
    var elapsed by remember { mutableIntStateOf(0) }
    val isRunning = job != null

    LaunchedEffect(isRunning) {
        elapsed = 0
        while (isRunning) {
            delay(1000)
            elapsed++
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.wake_test_desc), style = MaterialTheme.typography.bodyMedium)

            if (isRunning) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.wake_test_running, elapsed, WakeDiagnostics.TEST_SECONDS))
                }
            }

            result?.let { outcome ->
                val worked = outcome is WakeTestResult.Woke
                Text(
                    text = when (outcome) {
                        WakeTestResult.AlreadyOn -> stringResource(R.string.wake_test_already_on)
                        is WakeTestResult.SendFailed -> stringResource(R.string.packet_sent_error, outcome.reason)
                        is WakeTestResult.Woke -> stringResource(R.string.wake_test_woke, outcome.seconds)
                        WakeTestResult.NoAnswer -> stringResource(R.string.wake_test_no_answer)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (worked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
            }

            Button(
                onClick = {
                    val running = job
                    if (running != null) {
                        running.cancel()
                        job = null
                    } else {
                        result = null
                        job = scope.launch {
                            result = WakeDiagnostics.runWakeTest(
                                isUp = { DeviceStatusChecker.hasStarted(context, device) },
                                send = {
                                    DeviceWaker.wake(context, device, packetCount, watch = false)
                                }
                            )
                            job = null
                        }
                    }
                }
            ) {
                Text(stringResource(if (isRunning) R.string.cancel else R.string.wake_test_start))
            }
        }
    }
}

private fun osName(os: ComputerOs): String = when (os) {
    ComputerOs.WINDOWS -> "Windows"
    ComputerOs.LINUX -> "Linux"
    ComputerOs.MAC -> "macOS"
}

private fun symptomText(symptom: WakeSymptom): Int = when (symptom) {
    WakeSymptom.NEVER -> R.string.symptom_never
    WakeSymptom.NOT_FROM_OFF -> R.string.symptom_not_from_off
    WakeSymptom.NOT_AWAY -> R.string.symptom_not_away
    WakeSymptom.SOMETIMES -> R.string.symptom_sometimes
}

private fun checkText(check: WakeCheck): Int = when (check) {
    WakeCheck.MAC_OK -> R.string.check_mac_ok
    WakeCheck.MAC_INVALID -> R.string.check_mac_invalid
    WakeCheck.MAC_RANDOM -> R.string.check_mac_random
    WakeCheck.SECURE_ON_INVALID -> R.string.check_secure_on_invalid
    WakeCheck.SECURE_ON_SET -> R.string.check_secure_on_set
    WakeCheck.NO_NETWORK -> R.string.check_no_network
    WakeCheck.VPN_ACTIVE -> R.string.check_vpn_active
    WakeCheck.SAME_NETWORK -> R.string.check_same_network
    WakeCheck.LOCAL_IP_MISSING -> R.string.check_local_ip_missing
    WakeCheck.AWAY_WITHOUT_WAN -> R.string.check_away_without_wan
    WakeCheck.WAN_PRIVATE -> R.string.check_wan_private
    WakeCheck.WAN_CARRIER_NAT -> R.string.check_wan_carrier_nat
    WakeCheck.WAN_NOT_FOUND -> R.string.check_wan_not_found
    WakeCheck.WAN_NEEDS_ROUTER -> R.string.check_wan_needs_router
    WakeCheck.RELAY_USED -> R.string.check_relay_used
}

private fun stepText(step: WakeStep): Pair<Int, Int> = when (step) {
    WakeStep.CABLE -> R.string.step_cable to R.string.step_cable_desc
    WakeStep.BIOS_WAKE -> R.string.step_bios_wake to R.string.step_bios_wake_desc
    WakeStep.BIOS_DEEP_SLEEP -> R.string.step_bios_deep_sleep to R.string.step_bios_deep_sleep_desc
    WakeStep.WINDOWS_ADAPTER -> R.string.step_windows_adapter to R.string.step_windows_adapter_desc
    WakeStep.WINDOWS_FAST_STARTUP -> R.string.step_windows_fast_startup to R.string.step_windows_fast_startup_desc
    WakeStep.LINUX_ENABLE -> R.string.step_linux_enable to R.string.step_linux_enable_desc
    WakeStep.LINUX_KEEP -> R.string.step_linux_keep to R.string.step_linux_keep_desc
    WakeStep.MAC_WAKE -> R.string.step_mac_wake to R.string.step_mac_wake_desc
    WakeStep.MAC_ONLY_SLEEP -> R.string.step_mac_only_sleep to R.string.step_mac_only_sleep_desc
    WakeStep.SAME_NETWORK -> R.string.step_same_network to R.string.step_same_network_desc
    WakeStep.ROUTER_FORWARD -> R.string.step_router_forward to R.string.step_router_forward_desc
    WakeStep.ROUTER_FIXED_ADDRESS -> R.string.step_router_fixed_address to R.string.step_router_fixed_address_desc
    WakeStep.PUBLIC_ADDRESS -> R.string.step_public_address to R.string.step_public_address_desc
    WakeStep.USE_RELAY -> R.string.step_use_relay to R.string.step_use_relay_desc
}
