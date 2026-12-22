package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
    var searchInput by remember { mutableStateOf(ui.libSearchQuery) }
    LaunchedEffect(ui.libSearchQuery) {
        if (ui.libSearchQuery.isBlank() && searchInput.isNotBlank() && ui.libStack.isNotEmpty()) {
            searchInput = ""
        }
    }

    val audioTracks = ui.libItems.filter { it.isAudio }
    val canGoUp = ui.libSearchQuery.isNotBlank() || ui.libStack.size > 1
    val currentTop = ui.libStack.lastOrNull()
    val provName = ui.creds?.providerDisplayName() ?: "Cloud"
    val crumbText = if (ui.libSearchQuery.isNotBlank()) {
        "Results for “${ui.libSearchQuery}”"
    } else {
        currentTop?.name ?: provName
    }

    fun triggerSearch() {
        val q = searchInput.trim()
        if (q.isNotBlank()) {
            vm.loadFolder("", "", pushStack = false, searchQuery = q)
        } else {
            val top = ui.libStack.lastOrNull()
            if (top != null) {
                vm.loadFolder(top.id, top.name, pushStack = false, searchQuery = "")
            } else {
                vm.openQuickFolder("root")
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        GdsCard(contentPadding = 12.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = GdsColors.CardAlt,
                    border = BorderStroke(1.dp, GdsColors.Border),
                    onClick = { if (canGoUp) vm.goUpLibrary() },
                ) {
                    Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = if (canGoUp) GdsColors.TextPrimary else GdsColors.TextMuted.copy(alpha = 0.4f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = crumbText,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = GdsColors.TextPrimary,
                    )
                    if (ui.libSearchQuery.isBlank() && ui.libStack.size > 1) {
                        Text(
                            text = ui.libStack.dropLast(1).joinToString(" / ") { it.name },
                            fontSize = 11.sp,
                            color = GdsColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (!ui.creds?.audioFolderId.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = GdsColors.CardAlt,
                        border = BorderStroke(1.dp, GdsColors.Border),
                        onClick = {
                            searchInput = ""
                            vm.openQuickFolder("audio")
                        },
                    ) {
                        Text(
                            text = "Audio",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = GdsColors.BlueBadgeText,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(9.dp),
                    color = GdsColors.CardAlt,
                    border = BorderStroke(1.dp, GdsColors.Border),
                    onClick = {
                        searchInput = ""
                        vm.openQuickFolder("root")
                    },
                ) {
                    Text(
                        text = "Root",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = GdsColors.TextPrimary,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                    )
                }

                Surface(
                    shape = RoundedCornerShape(9.dp),
                    color = GdsColors.CardAlt,
                    border = BorderStroke(1.dp, GdsColors.Border),
                    onClick = {
                        if (ui.libSearchQuery.isNotBlank()) {
                            vm.loadFolder("", "", pushStack = false, searchQuery = ui.libSearchQuery, forceRefresh = true)
                        } else if (currentTop != null) {
                            vm.loadFolder(currentTop.id, currentTop.name, pushStack = false, searchQuery = "", forceRefresh = true)
                        } else {
                            vm.openQuickFolder("root")
                        }
                    },
                ) {
                    Box(modifier = Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh",
                            tint = GdsColors.TextMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            OutlinedTextField(
                value = searchInput,
                onValueChange = { searchInput = it },
                placeholder = { Text("Search $provName audiobooks or folders…", fontSize = 13.sp) },
                leadingIcon = {
                    Icon(Icons.Default.Search, contentDescription = null, tint = GdsColors.TextMuted, modifier = Modifier.size(18.dp))
                },
                trailingIcon = {
                    if (searchInput.isNotEmpty() || ui.libSearchQuery.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (searchInput.trim().isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = GdsColors.Accent,
                                    onClick = { triggerSearch() },
                                    modifier = Modifier.padding(end = 4.dp),
                                ) {
                                    Text(
                                        text = "Search",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                    )
                                }
                            }
                            IconButton(onClick = {
                                searchInput = ""
                                val top = ui.libStack.lastOrNull()
                                if (top != null) vm.loadFolder(top.id, top.name, pushStack = false, searchQuery = "")
                            }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear", tint = GdsColors.TextMuted, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { triggerSearch() }),
            )
        }

        if (audioTracks.isNotEmpty() && ui.libSearchQuery.isBlank() && ui.libStack.isNotEmpty()) {
            val totalSize = audioTracks.sumOf { it.size }
            val folderKey = ui.libStack.last().id
            val isFolderOffline = ui.offlineState.books.containsKey(folderKey)
            val isFolderDl = ui.offlineState.activeDownload?.key == folderKey
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = GdsColors.GreenBg,
                border = BorderStroke(1.dp, GdsColors.GreenBorder),
                modifier = Modifier.fillMaxWidth().clickable { vm.playCurrentFolderAsAudiobook() },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Play Folder as Audiobook",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = GdsColors.GreenText,
                        )
                        val dlActive = ui.offlineState.activeDownload
                        val meta = if (isFolderDl && dlActive != null) {
                            "Downloading ${dlActive.completedTracks + 1}/${dlActive.totalTracks}..."
                        } else {
                            "${audioTracks.size} track" + (if (audioTracks.size == 1) "" else "s") +
                                (if (totalSize > 0L) " · ${NaturalSort.formatBytes(totalSize)}" else "")
                        }
                        Text(text = meta, fontSize = 12.sp, color = GdsColors.TextMuted)
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isFolderOffline) GdsColors.BlueBadgeBg else GdsColors.CardAlt,
                            border = BorderStroke(1.dp, if (isFolderOffline) GdsColors.BlueBadgeBorder else GdsColors.Border),
                            onClick = {
                                if (isFolderDl) vm.cancelOfflineDownload(folderKey)
                                else if (isFolderOffline) vm.removeOfflineBook(folderKey)
                                else vm.downloadCurrentFolderAudiobook()
                            },
                        ) {
                            Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = when {
                                        isFolderDl -> Icons.Default.Close
                                        isFolderOffline -> Icons.Default.CheckCircle
                                        else -> Icons.Default.Download
                                    },
                                    contentDescription = if (isFolderOffline) "Remove offline folder" else "Download folder offline",
                                    tint = if (isFolderOffline) GdsColors.BlueBadgeText else GdsColors.TextPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = GdsColors.GreenStrong,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Play", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color.White)
                            }
                        }
                    }
                }
            }
        }

        when {
            ui.libLoading -> {
                GdsCard {
                    Row(
                        modifier = Modifier.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp, color = GdsColors.Accent)
                        Text("Loading $provName…", color = GdsColors.TextMuted, fontSize = 14.sp)
                    }
                }
            }
            ui.libError != null -> {
                GdsCard(borderColor = GdsColors.DangerBorder, containerColor = GdsColors.DangerBg) {
                    Text(
                        text = ui.libError,
                        color = GdsColors.DangerText,
                        fontSize = 13.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = {
                            if (currentTop != null) vm.loadFolder(currentTop.id, currentTop.name, pushStack = false, searchQuery = ui.libSearchQuery, forceRefresh = true)
                            else vm.openQuickFolder("root")
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, GdsColors.DangerBorder),
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, tint = GdsColors.DangerText, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Retry", color = GdsColors.DangerText, fontSize = 12.sp)
                    }
                }
            }
            ui.libItems.isEmpty() -> {
                GdsCard {
                    Text(
                        text = if (ui.libSearchQuery.isNotBlank()) "No matching audiobooks or folders found."
                        else "No audiobook files or folders in this folder.",
                        color = GdsColors.TextMuted,
                        fontSize = 13.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                searchInput = ""
                                vm.openQuickFolder("root")
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, GdsColors.Border),
                        ) {
                            Text("Go to Root", fontSize = 12.sp, color = GdsColors.TextPrimary)
                        }
                        OutlinedButton(
                            onClick = onPickLocalAudio,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, GdsColors.Border),
                        ) {
                            Text("Local Audio", fontSize = 12.sp, color = GdsColors.TextPrimary)
                        }
                    }
                }
            }
            else -> {
                val activeTrackId = ui.playlist.getOrNull(ui.currentTrackIndex)?.id
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(ui.libItems, key = { it.id }) { item ->
                        val isDone = ui.finishedIds.contains(item.id)
                        val isNow = (!item.isFolder && item.id == activeTrackId) ||
                            (item.isFolder && item.id == ui.activeFolderId)
                        val isItemOffline = ui.offlineState.books.containsKey(item.id)
                        val isItemDl = ui.offlineState.activeDownload?.key == item.id

                        GdsCard(
                            borderColor = if (isNow) GdsColors.Accent else GdsColors.Border,
                            containerColor = if (isNow) GdsColors.ActiveCardBg else GdsColors.Card,
                            contentPadding = 12.dp,
                            modifier = Modifier.clickable { vm.tapLibraryItem(item) },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (item.isFolder) GdsColors.FolderTintBg else GdsColors.AccentSoft
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = when {
                                            item.isFolder -> Icons.Default.Folder
                                            isNow -> Icons.Default.GraphicEq
                                            else -> Icons.Default.AudioFile
                                        },
                                        contentDescription = when {
                                            item.isFolder -> "Folder"
                                            isNow -> "Currently playing"
                                            else -> "Audio track"
                                        },
                                        tint = if (item.isFolder) GdsColors.FolderAmber else GdsColors.Accent,
                                        modifier = Modifier.size(21.dp),
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = item.name,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = GdsColors.TextPrimary,
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (item.isFolder) {
                                            Text("Folder", fontSize = 12.sp, color = GdsColors.TextMuted)
                                        } else {
                                            if (item.ext.isNotBlank()) {
                                                StatusBadge(
                                                    text = item.ext.uppercase(),
                                                    textColor = GdsColors.BlueBadgeText,
                                                    bgColor = GdsColors.BlueBadgeBg,
                                                    borderColor = GdsColors.BlueBadgeBorder,
                                                )
                                            }
                                            if (item.size > 0L) {
                                                Text(NaturalSort.formatBytes(item.size), fontSize = 12.sp, color = GdsColors.TextMuted)
                                            }
                                        }
                                        if (isItemOffline) OfflineBadge()
                                    }
                                }
                                Spacer(Modifier.width(4.dp))
                                when {
                                    isDone -> DoneBadge()
                                    isNow -> StatusBadge(
                                        text = "Playing",
                                        textColor = Color.White,
                                        bgColor = GdsColors.Accent,
                                        borderColor = GdsColors.Accent,
                                    )
                                }
                                if (item.isFolder || item.isAudio) {
                                    IconButton(
                                        onClick = {
                                            if (isItemDl) vm.cancelOfflineDownload(item.id)
                                            else if (isItemOffline) vm.removeOfflineBook(item.id)
                                            else if (item.isFolder) vm.downloadFolderItem(item)
                                            else vm.downloadSingleItem(item)
                                        },
                                        modifier = Modifier.size(34.dp),
                                    ) {
                                        Icon(
                                            imageVector = when {
                                                isItemDl -> Icons.Default.Close
                                                isItemOffline -> Icons.Default.CheckCircle
                                                else -> Icons.Default.Download
                                            },
                                            contentDescription = "Download offline",
                                            tint = if (isItemOffline) GdsColors.BlueBadgeText else GdsColors.TextMuted,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                if (item.isFolder) {
                                    Icon(
                                        imageVector = Icons.Default.ChevronRight,
                                        contentDescription = null,
                                        tint = GdsColors.TextMuted,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
