/*
 * Adding pictures and emoji to what you write: a button that uploads a picture from the phone, the
 * + menu beside the reply box, the row of attached pictures, and the emoji picker.
 */
package app.struthio.nostr.ui

import app.struthio.nostr.str
import app.struthio.nostr.R
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.struthio.nostr.core.DEFAULT_REACTION
import app.struthio.nostr.data.Upload

/** The way to add a picture: whether one is uploading now, and [pick] to choose another. */
private class ImagePicker(val busy: Boolean, val pick: () -> Unit)

/** Picks one image through the system photo picker and uploads it. [onBusy] says when that starts and ends, so nothing is posted without it. */
@Composable
private fun rememberImagePicker(onBusy: (Boolean) -> Unit, onUploaded: (Upload) -> Unit): ImagePicker {
    val core = LocalCore.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            busy = true
            onBusy(true)
            scope.act(nav) {
                try {
                    onUploaded(core.media.upload(core.media.prepareImage(uri)))
                } finally {
                    busy = false
                    onBusy(false)
                }
            }
        }
    }
    return ImagePicker(busy) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
}

/** A button that adds a picture, with a spinner while it uploads. */
@Composable
fun AttachImageButton(onBusy: (Boolean) -> Unit, onUploaded: (Upload) -> Unit) {
    val picker = rememberImagePicker(onBusy, onUploaded)
    IconButton(picker.pick, enabled = !picker.busy) {
        if (picker.busy) {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        } else {
            Icon(Icons.Rounded.AddPhotoAlternate, str(R.string.add_image))
        }
    }
}

/** The + beside the reply box: a picture, a voice message or a Lightning invoice. */
@Composable
fun AttachMenuButton(enabled: Boolean, onBusy: (Boolean) -> Unit, onUploaded: (Upload) -> Unit, onVoice: () -> Unit, onInvoice: () -> Unit) {
    val picker = rememberImagePicker(onBusy, onUploaded)
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }, enabled = enabled && !picker.busy) {
            if (picker.busy) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Rounded.Add, str(R.string.attach))
            }
        }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(
                text = { Text(str(R.string.photo)) },
                leadingIcon = { Icon(Icons.Rounded.AddPhotoAlternate, null) },
                onClick = {
                    open = false
                    picker.pick()
                },
            )
            DropdownMenuItem(
                text = { Text(str(R.string.voice_message)) },
                leadingIcon = { Icon(Icons.Rounded.Mic, null) },
                onClick = {
                    open = false
                    onVoice()
                },
            )
            DropdownMenuItem(
                text = { Text(str(R.string.lightning_invoice)) },
                leadingIcon = { Icon(Icons.Rounded.Bolt, null) },
                onClick = {
                    open = false
                    onInvoice()
                },
            )
        }
    }
}

/** The pictures attached so far, each with a button to remove it. */
@Composable
fun AttachedImages(items: List<Upload>, onRemove: (Upload) -> Unit) {
    if (items.isEmpty()) return
    Row(Modifier.padding(horizontal = PageGutter, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { upload ->
            Box {
                NetImage(upload.url, 88.dp, Modifier.size(88.dp).clip(RoundedCornerShape(16.dp)))
                IconButton({ onRemove(upload) }, Modifier.align(Alignment.TopEnd).size(32.dp)) {
                    Icon(Icons.Rounded.Close, str(R.string.remove_image))
                }
            }
        }
    }
}

private val EMOJI = listOf(
    "💜", "❤️", "🧡", "💛", "💚", "💙", "🖤", "🤍", "👍", "👎", "🤙", "🙌", "👏", "🫡", "🙏", "💪",
    "😂", "🤣", "😅", "😊", "😍", "🥰", "😘", "😎", "🤔", "🫠", "😮", "😢", "😭", "😡", "🤯", "🥳",
    "🔥", "⚡", "✨", "💯", "🎉", "🚀", "👀", "💎", "🌱", "☕", "🍻", "🍕", "🐸", "🦤", "🌽", "₿",
)


/** Long press on the reaction button: any emoji, with the purple heart first. */
@Composable
fun EmojiSheet(onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var other by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(str(R.string.react), style = MaterialTheme.typography.titleLarge)
            LazyVerticalGrid(GridCells.Fixed(8), Modifier.fillMaxWidth()) {
                items(EMOJI) { emoji ->
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).clickable { onPick(emoji) },
                        contentAlignment = Alignment.Center,
                    ) { Text(emoji, fontSize = 24.sp) }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(other, { other = it }, label = { Text(str(R.string.any_emoji)) }, singleLine = true, modifier = Modifier.weight(1f))
                TextButton({ onPick(graphemes(other.trim(), 1).ifEmpty { DEFAULT_REACTION }) }, enabled = other.isNotBlank()) { Text(str(R.string.react)) }
            }
        }
    }
}
