package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.data.NaturalSort

@Composable
fun LibraryScreen(
    ui: MainUiState,
    vm: PlayerControllerViewModel,
    onPickLocalAudio: () -> Unit,
) {
    var searchInput by remember { mutableStateOf("") }
    val audioTracks = ui.libItems.filter { it.isAudio }
    val canGoUp = ui.libSearchQuery.isNotBlank() || ui.libStack.size > 1
    val crumbText = if (ui.libSearchQuery.isNotBlank()) {
        "Search: ${ui.libSearchQuery}"
    } else {
        ui.libStack.lastOrNull()?.name ?: "Google Drive"
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GdsCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(
                    onClick = { vm.goUpLibrary() },
                    enabled = canGoUp,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, GdsColors.Border),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text("Up", fontSize = 12.sp, color = if (canGoUp) GdsColors.TextPrimary else GdsColors.TextMuted)
                }
                Text(
                    text = crumbText,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!ui.creds?.audioFolderId.isNullOrBlank()) {
                    OutlinedButton(
                        onClick = { vm.openQuickFolder("audio") },
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, GdsColors.Border),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        Text("Audiobooks", fontSize = 11.sp, color = GdsColors.TextPrimary)
                    }
                }
                OutlinedButton(
                    onClick = { vm.openQuickFolder("root") },
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, GdsColors.Border),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Text("Root", fontSize = 11.sp, color = GdsColors.TextPrimary)
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = searchInput,
                    onValueChange = { searchInput = it },
                    placeholder = { Text("Search Drive audio/folders…", fontSize = 13.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        val q = searchInput.trim()
                        if (q.isNotBlank()) vm.loadFolder("", "", pushStack = false, searchQuery = q)
                    }),
                )
                Button(
                    onClick = {
                        val q = searchInput.trim()
                        if (q.isNotBlank()) vm.loadFolder("", "", pushStack = false, searchQuery = q)
                    },
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("Go")
                }
            }
        }

        if (audioTracks.isNotEmpty() && ui.libSearchQuery.isBlank() && ui.libStack.isNotEmpty()) {
            Button(
                onClick = { vm.playCurrentFolderAsAudiobook() },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
            ) {
                Text("Play Folder as Audiobook (${audioTracks.size} tracks)", fontWeight = FontWeight.Bold)
            }
        }

        when {
            ui.libLoading -> {
                GdsCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Loading Drive…", color = GdsColors.TextMuted, fontSize = 13.sp)
                    }
                }
            }
            ui.libError != null -> {
                BannerBox(BannerMessage(ui.libError, isError = true), onDismiss = {})
            }
            ui.libItems.isEmpty() -> {
                GdsCard {
                    Text(
                        text = if (ui.creds == null && ui.lan == null) "Sign in with Google under Sync / Pair — or open any audio file directly from Google Drive app / Phone storage:"
                        else "No audiobook files or folders here.",
                        color = GdsColors.TextMuted,
                        fontSize = 13.sp,
                    )
                    if (ui.creds == null && ui.lan == null) {
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = onPickLocalAudio,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text("Open Audio File from Phone / Drive App")
                        }
                    }
                }
            }
            else -> {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(ui.libItems, key = { it.id }) { item ->
                        val isDone = ui.finishedIds.contains(item.id)
                        GdsCard(modifier = Modifier.clickable { vm.tapLibraryItem(item) }) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Icon(
                                    imageVector = if (item.isFolder) Icons.Default.Folder else Icons.Default.AudioFile,
                                    contentDescription = null,
                                    tint = if (item.isFolder) Color(0xFFFBBF24) else GdsColors.Accent,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.name,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val sub = if (item.isFolder) {
                                        "Folder"
                                    } else {
                                        item.ext.uppercase() + (if (item.size > 0L) " · ${NaturalSort.formatBytes(item.size)}" else "")
                                    }
                                    Text(sub, fontSize = 12.sp, color = GdsColors.TextMuted)
                                }
                                if (isDone) {
                                    Spacer(Modifier.width(8.dp))
                                    DoneBadge()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
