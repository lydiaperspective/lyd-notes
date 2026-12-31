package com.lyd.notes

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Shared, at least 48 dp touch targets for the workspace and canvas. */
@Composable
internal fun WorkspaceIconButton(
    icon: String, description: String, modifier: Modifier = Modifier,
    enabled: Boolean = true, active: Boolean = false, onClick: () -> Unit
) {
    IconButton(onClick = onClick, enabled = enabled,
        modifier = modifier.size(48.dp).semantics { contentDescription = description },
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
            contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
        )) { ToolGlyph(icon, LocalContentColor.current) }
}

@Composable
internal fun SheetAction(
    label: String, icon: String, modifier: Modifier = Modifier,
    destructive: Boolean = false, enabled: Boolean = true, onClick: () -> Unit
) {
    val tone = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Surface(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 56.dp),
        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = tone) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ToolGlyph(icon, if (destructive) tone else MaterialTheme.colorScheme.primary)
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
