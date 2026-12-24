package com.mai.wol.ui.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mai.wol.R
import com.mai.wol.data.DeviceCommand

// Numbers instead of $false: a server whose default shell is PowerShell would expand $false too early.
private const val WINDOWS_SLEEP =
    "powershell -NoProfile -Command \"Add-Type -AssemblyName System.Windows.Forms; " +
        "[System.Windows.Forms.Application]::SetSuspendState(0,0,0)\""

/** Edits the extra SSH commands of a device. Each one becomes a button on its card. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExtraCommandsEditor(commands: MutableList<DeviceCommand>) {
    val sleep = stringResource(R.string.command_sleep)
    val restart = stringResource(R.string.command_restart)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.extra_commands), style = MaterialTheme.typography.labelLarge)
        Text(
            stringResource(R.string.extra_commands_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        commands.forEachIndexed { index, item ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(
                        value = item.name,
                        onValueChange = { commands[index] = item.copy(name = it) },
                        label = { Text(stringResource(R.string.command_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = item.command,
                        onValueChange = { commands[index] = item.copy(command = it) },
                        label = { Text(stringResource(R.string.command_text)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                IconButton(onClick = { commands.removeAt(index) }) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = stringResource(R.string.delete),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                Triple("$sleep (Windows)", sleep, WINDOWS_SLEEP),
                Triple("$restart (Windows)", restart, "shutdown /r /f /t 0"),
                Triple("$sleep (Linux)", sleep, "systemctl suspend"),
                Triple("$restart (Linux)", restart, "systemctl reboot"),
                Triple("$sleep (macOS)", sleep, "pmset sleepnow"),
                Triple(stringResource(R.string.command_own), "", "")
            ).forEach { (label, name, command) ->
                SuggestionChip(
                    onClick = { commands.add(DeviceCommand(name, command)) },
                    label = { Text("+ $label", style = MaterialTheme.typography.labelSmall) }
                )
            }
        }
    }
}
