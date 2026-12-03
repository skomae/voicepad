package com.voicepad.app.ime

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
fun KeysTab(onCommit: (String) -> Unit, onDelete: () -> Unit, onClose: () -> Unit) {
    var shifted by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        // Row 1: digits
        Row(Modifier.weight(1f)) {
            "1234567890".forEach { c ->
                Key(
                    label = c.toString(),
                    modifier = Modifier.weight(1f),
                    onClick = { onCommit(c.toString()) }
                )
            }
        }

        // Row 2: qwertyuiop
        Row(Modifier.weight(1f)) {
            "qwertyuiop".forEach { c ->
                Key(
                    label = if (shifted) c.uppercaseChar().toString() else c.toString(),
                    modifier = Modifier.weight(1f),
                    onClick = { onCommit(if (shifted) c.uppercaseChar().toString() else c.toString()) }
                )
            }
        }

        // Row 3: asdfghjkl
        Row(Modifier.weight(1f)) {
            "asdfghjkl".forEach { c ->
                Key(
                    label = if (shifted) c.uppercaseChar().toString() else c.toString(),
                    modifier = Modifier.weight(1f),
                    onClick = { onCommit(if (shifted) c.uppercaseChar().toString() else c.toString()) }
                )
            }
        }

        // Row 4: shift + zxcvbnm + backspace
        Row(Modifier.weight(1f)) {
            Key(
                label = "\u21E7",
                modifier = Modifier.weight(1f),
                onClick = { shifted = !shifted }
            )
            "zxcvbnm".forEach { c ->
                Key(
                    label = if (shifted) c.uppercaseChar().toString() else c.toString(),
                    modifier = Modifier.weight(1f),
                    onClick = { onCommit(if (shifted) c.uppercaseChar().toString() else c.toString()) }
                )
            }
            Key(
                label = "\u232B",
                modifier = Modifier.weight(1f),
                onClick = onDelete
            )
        }

        // Row 5: comma + keyboard + space + period + enter
        Row(Modifier.weight(1f)) {
            Key(
                label = ",",
                modifier = Modifier.weight(1f),
                onClick = { onCommit(",") }
            )
            Key(
                label = "\u2328",
                modifier = Modifier.weight(1f),
                onClick = onClose
            )
            Key(
                label = " ",
                modifier = Modifier.weight(4f),
                onClick = { onCommit(" ") }
            )
            Key(
                label = ".",
                modifier = Modifier.weight(1f),
                onClick = { onCommit(".") }
            )
            Key(
                label = "\u23CE",
                modifier = Modifier.weight(1f),
                onClick = { onCommit("\n") }
            )
        }
    }
}

@Composable
internal fun Key(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxHeight()
            .padding(2.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center
        )
    }
}
