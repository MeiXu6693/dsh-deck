package com.meixu6693.dshdeck.share

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.ui.components.DeckDialog
import com.meixu6693.dshdeck.ui.components.ButtonKind
import com.meixu6693.dshdeck.ui.components.DialogButton
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ShareDialog(
    batch: ShareInbox.Batch?,
    targets: Map<String, String>,
    cancel: () -> Unit,
    confirm: (ShareInbox.Batch, String) -> Unit,
) {
    var selected by rememberSaveable { mutableStateOf("new") }
    val choices = mapOf("new" to stringResource(R.string.harness_share_new_session)) + targets
    val available = batch != null && (batch.text.isNotBlank() || batch.attachments.isNotEmpty())
    DeckDialog(
        onDismissRequest = cancel,
        title = { Text(stringResource(R.string.harness_share_title)) },
        text = {
            if (batch == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                    if (batch.text.isNotBlank()) item {
                        Text(batch.text, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    }
                    items(batch.attachments.size) { index ->
                        val file = batch.attachments[index]
                        Attachment(batch.file(index), file.name, file.mime, file.bytes)
                    }
                    if (batch.omitted > 0) item {
                        Text(stringResource(R.string.harness_share_omitted, batch.omitted),
                            color = MaterialTheme.colorScheme.error)
                    }
                    item { HorizontalDivider(Modifier.padding(vertical = 10.dp)) }
                    choices.forEach { (id, label) ->
                        item(key = id) {
                            Row(
                                Modifier.fillMaxWidth().selectable(
                                    selected = id == selected, role = Role.RadioButton,
                                    onClick = { selected = id },
                                ).heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = id == selected, onClick = null)
                                Spacer(Modifier.width(12.dp))
                                Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        dismissButton = { DialogButton(stringResource(R.string.cancel), cancel, kind = ButtonKind.Secondary) },
        confirmButton = {
            DialogButton(stringResource(R.string.harness_share_add), { batch?.let { confirm(it, selected) } },
                enabled = available && selected in choices)
        },
    )
}

@Composable
private fun Attachment(file: File, name: String, mime: String, bytes: Long) {
    val preview by produceState<Bitmap?>(null, file) {
        if (mime.startsWith("image/", true) || name.substringAfterLast('.').lowercase() in
            setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "avif")) {
            value = withContext(Dispatchers.IO) {
                try {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                        val longest = maxOf(info.size.width, info.size.height)
                        decoder.setTargetSampleSize((longest / 360).coerceAtLeast(1))
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                } catch (_: Exception) {
                    null // An unsupported image still has a name and can be attached.
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        preview?.let {
            Image(it.asImageBitmap(), null, Modifier.size(88.dp).clip(RoundedCornerShape(10.dp)),
                contentScale = ContentScale.Fit)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(Formatter.formatShortFileSize(LocalContext.current, bytes),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
