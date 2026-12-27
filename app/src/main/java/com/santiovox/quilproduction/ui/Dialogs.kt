package com.santiovox.quilproduction.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** Botão de texto para o que não tem volta: pergunta antes, e o foco do teclado e do controle começa em Cancelar. */
@Composable
internal fun ConfirmTextButton(label: String, title: String, message: String, confirm: String = label, danger: Boolean = false, onConfirm: () -> Unit) {
    var ask by remember { mutableStateOf(false) }
    TextButton(onClick = { ask = true }) { Text(label, color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified) }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = { ask = false; onConfirm() }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = { ask = false }, modifier = Modifier.firstFocus(Unit)) { Text("Cancelar") } },
    )
}
