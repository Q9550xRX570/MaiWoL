package com.mai.wol.ui.backup

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.mai.wol.data.BackupData
import com.mai.wol.data.BackupManager
import kotlinx.coroutines.launch

import com.mai.wol.R
import com.mai.wol.MainViewModel
import com.mai.wol.ui.DocumentLaunch

@Composable
fun BackupAndRestoreDialog(
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var pendingImport by remember { mutableStateOf<BackupData?>(null) }
    var pendingEncryptedRawJson by remember { mutableStateOf<String?>(null) }

    var showExportOptionsDialog by remember { mutableStateOf(false) }
    var exportPassword by remember { mutableStateOf<String?>(null) }

    fun onBackupSaved() {
        Toast.makeText(context, context.getString(R.string.backup_success), Toast.LENGTH_SHORT).show()
        exportPassword = null
        onDismiss()
    }

    fun onBackupFailed(err: String) {
        Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
        exportPassword = null
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) {
            viewModel.exportBackup(
                context = context,
                uri = uri,
                password = exportPassword,
                onSuccess = { onBackupSaved() },
                onError = { err -> onBackupFailed(err) }
            )
        }
    }

    fun acceptImport(uri: Uri?) {
        if (uri == null) return
        val rawJson = BackupManager.readStringFromUri(context, uri)
        if (rawJson != null) {
            if (BackupManager.isFileEncrypted(rawJson)) {
                pendingEncryptedRawJson = rawJson
            } else {
                val backup = BackupManager.parseBackupJson(rawJson)
                if (backup != null && backup.devices.isNotEmpty()) {
                    pendingImport = backup
                } else {
                    Toast.makeText(context, context.getString(R.string.invalid_backup_file), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val importOpenLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> acceptImport(uri) }

    val importGetLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri -> acceptImport(uri) }

    fun launchImport() {
        val opened = DocumentLaunch.open(
            context = context,
            mimeTypes = arrayOf("*/*"),
            openDocument = importOpenLauncher,
            getContent = importGetLauncher
        )
        if (!opened) {
            Toast.makeText(context, context.getString(R.string.backup_picker_missing), Toast.LENGTH_LONG).show()
        }
    }

    fun launchExport(fileName: String) {
        val opened = DocumentLaunch.create(
            context = context,
            title = fileName,
            mimeType = "application/octet-stream",
            createDocument = exportLauncher
        )
        if (!opened) {
            viewModel.exportBackupToDownloads(
                context = context,
                fileName = fileName,
                password = exportPassword,
                onSuccess = { saved ->
                    Toast.makeText(
                        context,
                        context.getString(R.string.backup_saved_to_downloads, saved),
                        Toast.LENGTH_LONG
                    ).show()
                    exportPassword = null
                    onDismiss()
                },
                onError = { err -> onBackupFailed(err) }
            )
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Backup, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.backup_and_restore))
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = stringResource(R.string.backup_restore_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Button(
                    onClick = { showExportOptionsDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium
                ) {
                    Icon(Icons.Default.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.export_backup))
                }

                OutlinedButton(
                    onClick = { launchImport() },
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.import_backup))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.ok))
            }
        }
    )

    if (showExportOptionsDialog) {
        var isEncryptedOption by remember { mutableStateOf(true) }
        var passwordInput by remember { mutableStateOf("") }
        var passwordConfirm by remember { mutableStateOf("") }
        var passwordError by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showExportOptionsDialog = false },
            title = { Text(stringResource(R.string.export_backup)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = !isEncryptedOption,
                            onClick = { isEncryptedOption = false },
                            label = { Text(stringResource(R.string.plain_backup)) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = isEncryptedOption,
                            onClick = { isEncryptedOption = true },
                            label = { Text(stringResource(R.string.encrypted_backup)) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (isEncryptedOption) {
                        HorizontalDivider()
                        Text(
                            stringResource(R.string.backup_password_hint, BackupManager.MIN_PASSWORD_LENGTH),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        OutlinedTextField(
                            value = passwordInput,
                            onValueChange = { passwordInput = it; passwordError = null },
                            label = { Text(stringResource(R.string.backup_password)) },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = passwordConfirm,
                            onValueChange = { passwordConfirm = it; passwordError = null },
                            label = { Text(stringResource(R.string.backup_password_confirm)) },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (passwordError != null) {
                            Text(passwordError ?: "", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        Text(
                            stringResource(R.string.plain_backup_warning),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (isEncryptedOption) {
                            if (passwordInput.length < BackupManager.MIN_PASSWORD_LENGTH) {
                                passwordError = context.getString(R.string.backup_password_short, BackupManager.MIN_PASSWORD_LENGTH)
                                return@TextButton
                            }
                            if (passwordInput != passwordConfirm) {
                                passwordError = context.getString(R.string.backup_password_mismatch)
                                return@TextButton
                            }
                            exportPassword = passwordInput
                        } else {
                            exportPassword = null
                        }
                        showExportOptionsDialog = false
                        val fileName = BackupManager.generateBackupFileName()
                        launchExport(fileName)
                    }
                ) {
                    Text(stringResource(R.string.save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportOptionsDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    pendingEncryptedRawJson?.let { rawJson ->
        BackupPasswordDialog(
            rawJson = rawJson,
            onDecrypted = { backup ->
                pendingEncryptedRawJson = null
                pendingImport = backup
            },
            onDismiss = { pendingEncryptedRawJson = null }
        )
    }

    pendingImport?.let { backup ->
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text(stringResource(R.string.import_confirm_title)) },
            text = {
                Text(stringResource(R.string.import_confirm_desc, backup.devices.size, backup.schedules.size))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.importBackup(
                            context = context,
                            backupData = backup,
                            onSuccess = { count ->
                                Toast.makeText(context, context.getString(R.string.import_success, count), Toast.LENGTH_SHORT).show()
                                pendingImport = null
                                onDismiss()
                            },
                            onError = { err ->
                                Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                pendingImport = null
                            }
                        )
                    }
                ) {
                    Text(stringResource(R.string.yes))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingImport = null }) {
                    Text(stringResource(R.string.no))
                }
            }
        )
    }
}
