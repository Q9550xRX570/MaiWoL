package com.mai.wol.network

import android.content.Context
import com.mai.wol.R

fun shutdownErrorText(context: Context, error: Throwable): String = when (error) {
    is SshHostKeyChangedException -> context.getString(R.string.ssh_host_key_changed, error.host)
    is SecretUnreadableException -> context.getString(R.string.secret_unreadable)
    else -> error.localizedMessage ?: error.message ?: ""
}
