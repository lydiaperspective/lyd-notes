package com.lyd.notes

import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PhotoAttachment(
    photo: DocumentBlock.Photo,
    bitmap: Bitmap?,
    unavailable: Boolean,
    enabled: Boolean,
    onRetry: () -> Unit,
    onRemove: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    if (bitmap != null) {
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment=Alignment.CenterStart) {
            val width = minOf(maxWidth,640.dp)
            val height = (width / (bitmap.width.toFloat()/bitmap.height.coerceAtLeast(1))).coerceIn(64.dp,420.dp)
            Image(bitmap.asImageBitmap(), photo.alt.ifBlank { "Attached photo" },
                Modifier.width(width).height(height).clip(RoundedCornerShape(10.dp))
                    .combinedClickable(enabled=enabled,onClick={expanded=true},
                        onLongClickLabel="Remove photo",onLongClick=onRemove),
                contentScale=ContentScale.Fit)
        }
        if(expanded) AlertDialog(onDismissRequest={expanded=false},
            text={ Image(bitmap.asImageBitmap(), photo.alt.ifBlank{"Attached photo"},
                Modifier.fillMaxWidth().heightIn(max=540.dp), contentScale=ContentScale.Fit) },
            confirmButton={ TextButton(onClick={expanded=false}) { Text("Close") } },
            dismissButton={ TextButton(onClick={ expanded=false;onRemove() }, enabled=enabled) { Text("Remove") } })
    } else Surface(color=MaterialTheme.colorScheme.surfaceVariant, shape=RoundedCornerShape(10.dp),
        modifier=Modifier.fillMaxWidth().combinedClickable(enabled=enabled,
            onClick={if(unavailable) onRetry()},onLongClickLabel="Remove photo",onLongClick=onRemove)) {
        Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            if(!unavailable) CircularProgressIndicator(Modifier.size(22.dp),strokeWidth=2.dp)
            Text(if(unavailable) "Photo unavailable • tap to retry" else "Loading photo…",
                style=MaterialTheme.typography.bodyMedium)
        }
    }
}
