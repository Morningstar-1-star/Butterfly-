package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.UserPlaylist
import com.example.model.VideoItem

/**
 * Clean YouTube Premium / LibreTube style "Save video to..." bottom sheet.
 * Opened when long-pressing the Watch Later button on a video thumbnail or selecting "Save to playlist".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SaveToPlaylistBottomSheet(
    video: VideoItem,
    isWatchLater: Boolean,
    isInQueue: Boolean,
    userPlaylists: List<UserPlaylist>,
    onToggleWatchLater: (Boolean) -> Unit,
    onToggleQueue: (Boolean) -> Unit,
    onTogglePlaylist: (String, Boolean) -> Unit,
    onCreateNewPlaylist: (String, VideoItem) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }

    if (showCreatePlaylistDialog) {
        AlertDialog(
            onDismissRequest = { showCreatePlaylistDialog = false },
            title = {
                Text(
                    text = "New playlist",
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
            },
            text = {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    placeholder = { Text("Enter playlist title") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("new_playlist_title_input")
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val cleanTitle = newPlaylistName.trim()
                        if (cleanTitle.isNotEmpty()) {
                            onCreateNewPlaylist(cleanTitle, video)
                            Toast.makeText(context, "Saved to $cleanTitle", Toast.LENGTH_SHORT).show()
                            newPlaylistName = ""
                            showCreatePlaylistDialog = false
                        }
                    },
                    modifier = Modifier.testTag("create_playlist_confirm_button")
                ) {
                    Text("Create", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreatePlaylistDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141414),
        contentColor = Color.White,
        scrimColor = Color.Black.copy(alpha = 0.65f),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp)
                .verticalScroll(rememberScrollState())
        ) {
            // Header: "Save video to..." + "+ New playlist"
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Save video to...",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
                TextButton(
                    onClick = { showCreatePlaylistDialog = true },
                    modifier = Modifier.testTag("sheet_new_playlist_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "New playlist",
                        tint = Color(0xFF3EA6FF),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "New playlist",
                        color = Color(0xFF3EA6FF),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // 1. Watch Later row
            PlaylistCheckboxRow(
                title = "Watch Later",
                checked = isWatchLater,
                onCheckedChange = { checked ->
                    onToggleWatchLater(checked)
                }
            )

            // 2. Queue row
            PlaylistCheckboxRow(
                title = "Queue",
                checked = isInQueue,
                onCheckedChange = { checked ->
                    onToggleQueue(checked)
                }
            )

            // 3. User Custom Playlists
            userPlaylists.forEach { playlist ->
                val isVideoInPlaylist = playlist.videos.any { it.id == video.id }
                PlaylistCheckboxRow(
                    title = playlist.title,
                    checked = isVideoInPlaylist,
                    onCheckedChange = { checked ->
                        onTogglePlaylist(playlist.id, checked)
                    }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(color = Color.White.copy(alpha = 0.1f))

            // Done footer row matching reference video
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onDismiss() }
                    .padding(horizontal = 20.dp, vertical = 14.dp)
                    .testTag("save_to_playlist_done_button"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Done",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(16.dp))
                Text(
                    text = "Done",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
private fun PlaylistCheckboxRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = CheckboxDefaults.colors(
                    checkedColor = Color(0xFF3EA6FF),
                    uncheckedColor = Color.White.copy(alpha = 0.7f),
                    checkmarkColor = Color.Black
                )
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Normal,
                color = Color.White
            )
        }
        Icon(
            imageVector = Icons.Outlined.Lock,
            contentDescription = "Private",
            tint = Color.White.copy(alpha = 0.65f),
            modifier = Modifier
                .padding(end = 4.dp)
                .size(18.dp)
        )
    }
}
