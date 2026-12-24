@file:OptIn(ExperimentalComposeUiApi::class)

package com.mai.wol.ui.common

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.AutofillNode
import androidx.compose.ui.autofill.AutofillType
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalAutofill
import androidx.compose.ui.platform.LocalAutofillTree

/** Lets a password manager such as Bitwarden fill the field. */
fun Modifier.fillsUsername(onFill: (String) -> Unit) = fills(AutofillType.Username, onFill)

fun Modifier.fillsPassword(onFill: (String) -> Unit) = fills(AutofillType.Password, onFill)

private fun Modifier.fills(type: AutofillType, onFill: (String) -> Unit): Modifier = composed {
    val fill by rememberUpdatedState(onFill)
    val autofill = LocalAutofill.current
    val tree = LocalAutofillTree.current
    val node = remember { AutofillNode(autofillTypes = listOf(type), onFill = { fill(it) }) }

    DisposableEffect(node) {
        tree += node
        onDispose { tree.children.remove(node.id) }
    }

    onGloballyPositioned { node.boundingBox = it.boundsInWindow() }
        .onFocusChanged { focus ->
            // Autofill needs the position, and it is missing on phones without an autofill service.
            if (autofill == null || node.boundingBox == null) return@onFocusChanged
            if (focus.isFocused) autofill.requestAutofillForNode(node) else autofill.cancelAutofillForNode(node)
        }
}
