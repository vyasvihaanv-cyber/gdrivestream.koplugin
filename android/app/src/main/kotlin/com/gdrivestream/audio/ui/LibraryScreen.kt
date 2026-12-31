package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.data.NaturalSort
import com.gdrivestream.audio.model.DriveItem

private enum class LibraryFilter(val label: String) {
    ALL("All"),
    FOLDERS("Folders"),
    AUDIO("Audio"),
    OFFLINE("Offline"),
}

private enum class LibrarySort(val label: String) {
    NAME("Name"),
    LARGEST("Largest"),
}

/**
 * Cloud & Local Library browser featuring Pull-to-Refresh, List / 2-column Cover Grid toggle,
 * tappable breadcrumb path chips, filter/sort chips, and 48dp accessible controls.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    ui: MainUiState,
    vm: PlayerControllerViewModel,
    onPickLocalAudio: () -> Unit,
) {
    var searchInput by remember { mutableStateOf(ui.libSearchQuery) }
    var isGridMode by rememberSaveable { mutableStateOf(false) }
    var filterMode by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    var sortMode by rememberSaveable { mutableStateOf(LibrarySort.NAME) }

    LaunchedEffect(ui.libSearchQuery) {
        if (ui.libSearchQuery.isBlank() && searchInput.isNotBlank() && ui.libStack.isNotEmpty()) {
            searchInput = ""
        }
    }

    fun triggerSearch() {
        val q = searchInput.trim()
        if (q.isNotEmpty()) {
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

    fun refreshCurrent() {
        val currentTop = ui.libStack.lastOrNull()
        when {
            ui.libSearchQuery.isNotBlank() -> vm.loadFolder("", "", pushStack = false, searchQuery = ui.libSearchQuery, forceRefresh = true)
            currentTop != null -> vm.loadFolder(currentTop.id, currentTop.name, pushStack = false, searchQuery = "", forceRefresh = true)
            else -> vm.openQuickFolder("root")
        }
    }

    val canGoUp = ui.libStack.size > 1 || ui.libSearchQuery.isNotBlank()
    val audioCount = remember(ui.libItems) { ui.libItems.count { it.isAudio } }

    val visibleItems = remember(ui.libItems, filterMode, sortMode, ui.offlineState.books) {
        val filtered = when (filterMode) {
            LibraryFilter.ALL -> ui.libItems
            LibraryFilter.FOLDERS -> ui.libItems.filter { it.isFolder }
            LibraryFilter.AUDIO -> ui.libItems.filter { it.isAudio }
            LibraryFilter.OFFLINE -> ui.libItems.filter { ui.offlineState.books.containsKey(it.id) }
        }
        when (sortMode) {
            LibrarySort.NAME -> filtered
            LibrarySort.LARGEST -> filtered.sortedWith(
                compareByDescending<DriveItem> { it.isFolder }
                    .thenByDescending { it.size },
            )
        }
    }

    PullToRefreshBox(
        isRefreshing = ui.libLoading,
        onRefresh = { refreshCurrent() },
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Search & Quick Folders Card
            GdsCard(contentPadding = 12.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconButton(
                        onClick = { if (canGoUp) vm.goUpLibrary() },
                        enabled = canGoUp,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Go up one folder",
                            tint = if (canGoUp) GdsColors.TextPrimary else GdsColors.TextMuted.copy(alpha = 0.35f),
                        )
                    }
                    OutlinedTextField(
                        value = searchInput,
                        onValueChange = { searchInput = it },
                        placeholder = { Text("Search audiobooks & folders…", fontSize = 13.sp, maxLines = 1) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { triggerSearch() }),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { triggerSearch() }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Search, contentDescription = "Search", tint = GdsColors.Accent)
                    }
                }

                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = {
                            searchInput = ""
                            vm.openQuickFolder("audio")
                        },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 44.dp),
                        shape = RoundedCornerShape(9.dp),
                        border = BorderStroke(1.dp, GdsColors.BorderBright),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(14.dp), tint = GdsColors.Accent)
                        Spacer(Modifier.width(4.dp))
                        Text("Audio Folder", fontSize = 12.sp, color = GdsColors.TextPrimary, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            searchInput = ""
                            vm.openQuickFolder("root")
                        },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 44.dp),
                        shape = RoundedCornerShape(9.dp),
                        border = BorderStroke(1.dp, GdsColors.BorderBright),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(14.dp), tint = GdsColors.FolderAmber)
                        Spacer(Modifier.width(4.dp))
                        Text("Root", fontSize = 12.sp, color = GdsColors.TextPrimary, maxLines = 1)
                    }
                    IconButton(
                        onClick = { isGridMode = !isGridMode },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = if (isGridMode) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                            contentDescription = if (isGridMode) "Switch to list view" else "Switch to cover grid view",
                            tint = GdsColors.Accent,
                        )
                    }
                    IconButton(
                        onClick = { refreshCurrent() },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh folder", tint = GdsColors.TextMuted)
                    }
                }

                // Tappable multi-level Breadcrumb Chips
                if (ui.libStack.isNotEmpty() || ui.libSearchQuery.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (ui.libSearchQuery.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = GdsColors.AccentSoft,
                                border = BorderStroke(1.dp, GdsColors.BorderBright),
                                onClick = {
                                    searchInput = ""
                                    val top = ui.libStack.lastOrNull()
                                    if (top != null) vm.loadFolder(top.id, top.name, pushStack = false, searchQuery = "")
                                },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = "Search: “${ui.libSearchQuery}”",
                                        fontSize = 11.sp,
                                        color = GdsColors.Accent,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Icon(Icons.Default.Close, contentDescription = "Clear search", tint = GdsColors.Accent, modifier = Modifier.size(13.dp))
                                }
                            }
                        } else {
                            ui.libStack.forEachIndexed { idx, entry ->
                                val isCurrent = idx == ui.libStack.lastIndex
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (isCurrent) GdsColors.AccentSoft else GdsColors.CardAlt,
                                    border = BorderStroke(1.dp, if (isCurrent) GdsColors.Accent else GdsColors.Border),
                                    onClick = { if (!isCurrent) vm.jumpToStackIndex(idx) },
                                ) {
                                    Text(
                                        text = entry.name,
                                        fontSize = 11.sp,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isCurrent) GdsColors.Accent else GdsColors.TextPrimary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        maxLines = 1,
                                    )
                                }
                                if (!isCurrent) {
                                    Icon(
                                        imageVector = Icons.Default.ChevronRight,
                                        contentDescription = null,
                                        tint = GdsColors.TextMuted,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Filter & Sort Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LibraryFilter.entries.forEach { tab ->
                    val selected = filterMode == tab
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) GdsColors.Accent else GdsColors.CardAlt,
                        border = BorderStroke(1.dp, if (selected) GdsColors.Accent else GdsColors.Border),
                        onClick = { filterMode = tab },
                        modifier = Modifier.defaultMinSize(minHeight = 38.dp),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = tab.label,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) Color.White else GdsColors.TextPrimary,
                            )
                        }
                    }
                }

                Spacer(Modifier.width(4.dp))

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = GdsColors.CardAlt,
                    border = BorderStroke(1.dp, GdsColors.BorderBright),
                    onClick = {
                        sortMode = if (sortMode == LibrarySort.NAME) LibrarySort.LARGEST else LibrarySort.NAME
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 38.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Default.SwapVert, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(14.dp))
                        Text(
                            text = "Sort: ${sortMode.label}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = GdsColors.TextPrimary,
                        )
                    }
                }
            }

            // Play Current Folder Audiobook Banner
            if (audioCount > 0 && ui.libStack.isNotEmpty() && ui.libSearchQuery.isBlank()) {
                val folderKey = ui.libStack.last().id
                val folderName = ui.libStack.last().name
                val isFolderOffline = ui.offlineState.books.containsKey(folderKey)
                val isFolderDl = ui.offlineState.activeDownload?.key == folderKey

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = GdsColors.GreenBg,
                    border = BorderStroke(1.dp, GdsColors.GreenBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { vm.playCurrentFolderAsAudiobook() },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = GdsColors.Green, modifier = Modifier.size(22.dp))
                            Column {
                                Text(
                                    text = "Play Folder as Audiobook ($audioCount tracks)",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    color = GdsColors.GreenText,
                                )
                                Text(
                                    text = folderName,
                                    fontSize = 11.sp,
                                    color = GdsColors.TextMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                if (isFolderDl) vm.cancelOfflineDownload(folderKey)
                                else if (isFolderOffline) vm.removeOfflineBook(folderKey)
                                else vm.downloadCurrentFolderAudiobook()
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = when {
                                    isFolderDl -> Icons.Default.Close
                                    isFolderOffline -> Icons.Default.DownloadDone
                                    else -> Icons.Default.Download
                                },
                                contentDescription = when {
                                    isFolderDl -> "Cancel folder download"
                                    isFolderOffline -> "Remove offline folder"
                                    else -> "Download whole audiobook folder"
                                },
                                tint = when {
                                    isFolderDl -> GdsColors.DangerText
                                    isFolderOffline -> GdsColors.Green
                                    else -> GdsColors.GreenText
                                },
                            )
                        }
                    }
                }
            }

            // Content body: Error / Initial Loading / Empty / List or 2-Col Grid
            if (ui.libError != null) {
                GdsCard(borderColor = GdsColors.DangerBorder, containerColor = GdsColors.DangerBg) {
                    Text("Could not load folder", fontWeight = FontWeight.Bold, color = GdsColors.DangerText, fontSize = 14.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(ui.libError, color = GdsColors.TextPrimary, fontSize = 12.sp)
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { refreshCurrent() },
                        colors = ButtonDefaults.buttonColors(containerColor = GdsColors.Accent),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Retry", fontWeight = FontWeight.Bold)
                    }
                }
            } else if (ui.libLoading && ui.libItems.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = GdsColors.Accent)
                        Spacer(Modifier.height(10.dp))
                        Text("Loading folder…", color = GdsColors.TextMuted, fontSize = 13.sp)
                    }
                }
            } else if (visibleItems.isEmpty()) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 120.dp),
                ) {
                    item {
                        GdsCard(contentPadding = 16.dp) {
                            Text(
                                text = if (ui.libItems.isEmpty()) "This folder is empty" else "No items match the current filter",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = GdsColors.TextPrimary,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = if (ui.libItems.isEmpty()) {
                                    "Switch folders, open a local audio file on your phone, or pull down to refresh."
                                } else {
                                    "Switch filter back to All to see every item in this folder."
                                },
                                fontSize = 12.sp,
                                color = GdsColors.TextMuted,
                            )
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (filterMode != LibraryFilter.ALL) {
                                    Button(
                                        onClick = { filterMode = LibraryFilter.ALL },
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp),
                                    ) {
                                        Text("Show All", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    }
                                } else {
                                    Button(
                                        onClick = { vm.openQuickFolder("root") },
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp),
                                    ) {
                                        Text("Go to Root", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    }
                                }
                                OutlinedButton(
                                    onClick = onPickLocalAudio,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, GdsColors.BorderBright),
                                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp),
                                ) {
                                    Icon(Icons.Default.AudioFile, contentDescription = null, modifier = Modifier.size(16.dp), tint = GdsColors.Accent)
                                    Spacer(Modifier.width(5.dp))
                                    Text("Play Local", color = GdsColors.TextPrimary, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            } else if (isGridMode) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 120.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    gridItems(visibleItems, key = { it.id }) { item ->
                        LibraryGridTile(
                            item = item,
                            isDone = ui.finishedIds.contains(item.id),
                            isOffline = ui.offlineState.books.containsKey(item.id),
                            isDownloading = ui.offlineState.activeDownload?.key == item.id,
                            onTap = { vm.tapLibraryItem(item) },
                            onDownloadAction = {
                                val isDl = ui.offlineState.activeDownload?.key == item.id
                                val isOff = ui.offlineState.books.containsKey(item.id)
                                if (isDl) vm.cancelOfflineDownload(item.id)
                                else if (isOff) vm.removeOfflineBook(item.id)
                                else if (item.isFolder) vm.downloadFolderItem(item)
                                else vm.downloadSingleItem(item)
                            },
                        )
                    }
                    item(span = { GridItemSpan(2) }) {
                        LibraryLocalFileFooter(onPickLocalAudio = onPickLocalAudio)
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 120.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(visibleItems, key = { it.id }) { item ->
                        LibraryListRow(
                            item = item,
                            isDone = ui.finishedIds.contains(item.id),
                            isOffline = ui.offlineState.books.containsKey(item.id),
                            isDownloading = ui.offlineState.activeDownload?.key == item.id,
                            onTap = { vm.tapLibraryItem(item) },
                            onDownloadAction = {
                                val isDl = ui.offlineState.activeDownload?.key == item.id
                                val isOff = ui.offlineState.books.containsKey(item.id)
                                if (isDl) vm.cancelOfflineDownload(item.id)
                                else if (isOff) vm.removeOfflineBook(item.id)
                                else if (item.isFolder) vm.downloadFolderItem(item)
                                else vm.downloadSingleItem(item)
                            },
                        )
                    }
                    item {
                        LibraryLocalFileFooter(onPickLocalAudio = onPickLocalAudio)
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryListRow(
    item: DriveItem,
    isDone: Boolean,
    isOffline: Boolean,
    isDownloading: Boolean,
    onTap: () -> Unit,
    onDownloadAction: () -> Unit,
) {
    val canDownload = item.isFolder || item.isAudio
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = GdsColors.Card,
        border = BorderStroke(1.dp, if (isOffline) GdsColors.OfflineBadgeBorder else GdsColors.Border),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onTap),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (item.isAudio || item.isFolder) {
                BookCoverArt(
                    title = item.name,
                    size = 46.dp,
                    cornerRadius = 10.dp,
                    fontSize = 15.sp,
                    coverKey = item.id,
                    coverFolderId = if (item.isFolder) item.id else null,
                    coverSampleTrack = if (item.isAudio) item else null,
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = GdsColors.CardAlt,
                    border = BorderStroke(1.dp, GdsColors.Border),
                    modifier = Modifier.size(46.dp),
                ) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.MenuBook,
                            contentDescription = null,
                            tint = GdsColors.Accent,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = item.name,
                    color = GdsColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = buildString {
                            when {
                                item.isFolder -> append("Folder")
                                item.isAudio -> append(item.ext.ifBlank { "audio" }.uppercase())
                                else -> append(item.ext.ifBlank { "file" }.uppercase())
                            }
                            if (item.size > 0L) append(" · ${NaturalSort.formatBytes(item.size)}")
                        },
                        color = GdsColors.TextMuted,
                        fontSize = 11.sp,
                    )
                    if (isDone) {
                        Icon(Icons.Default.CheckCircle, contentDescription = "Done", tint = GdsColors.Green, modifier = Modifier.size(13.dp))
                    }
                    if (isOffline) {
                        OfflineBadge()
                    }
                }
            }

            if (canDownload) {
                IconButton(
                    onClick = onDownloadAction,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = when {
                            isDownloading -> Icons.Default.Close
                            isOffline -> Icons.Default.DownloadDone
                            else -> Icons.Default.Download
                        },
                        contentDescription = when {
                            isDownloading -> "Cancel download of ${item.name}"
                            isOffline -> "Remove offline copy of ${item.name}"
                            else -> "Download ${item.name}"
                        },
                        tint = when {
                            isDownloading -> GdsColors.DangerText
                            isOffline -> GdsColors.Green
                            else -> GdsColors.TextMuted
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryGridTile(
    item: DriveItem,
    isDone: Boolean,
    isOffline: Boolean,
    isDownloading: Boolean,
    onTap: () -> Unit,
    onDownloadAction: () -> Unit,
) {
    val canDownload = item.isFolder || item.isAudio
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = GdsColors.Card,
        border = BorderStroke(1.dp, if (isOffline) GdsColors.OfflineBadgeBorder else GdsColors.Border),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onTap),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                BookCoverArt(
                    title = item.name,
                    size = 96.dp,
                    cornerRadius = 14.dp,
                    fontSize = 26.sp,
                    coverKey = item.id,
                    coverFolderId = if (item.isFolder) item.id else null,
                    coverSampleTrack = if (item.isAudio) item else null,
                )
                if (canDownload) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = GdsColors.Card.copy(alpha = 0.9f),
                        border = BorderStroke(1.dp, GdsColors.BorderBright),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(48.dp)
                            .padding(4.dp),
                        onClick = onDownloadAction,
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = when {
                                    isDownloading -> Icons.Default.Close
                                    isOffline -> Icons.Default.DownloadDone
                                    else -> Icons.Default.Download
                                },
                                contentDescription = when {
                                    isDownloading -> "Cancel download of ${item.name}"
                                    isOffline -> "Remove offline copy"
                                    else -> "Download ${item.name}"
                                },
                                tint = when {
                                    isDownloading -> GdsColors.DangerText
                                    isOffline -> GdsColors.Green
                                    else -> GdsColors.Accent
                                },
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            Text(
                text = item.name,
                color = GdsColors.TextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = when {
                        item.isFolder -> "Folder"
                        item.size > 0L -> NaturalSort.formatBytes(item.size)
                        else -> item.ext.uppercase()
                    },
                    fontSize = 11.sp,
                    color = GdsColors.TextMuted,
                )
                if (isDone) {
                    Icon(Icons.Default.CheckCircle, contentDescription = "Done", tint = GdsColors.Green, modifier = Modifier.size(13.dp))
                }
            }
        }
    }
}

@Composable
private fun LibraryLocalFileFooter(onPickLocalAudio: () -> Unit) {
    OutlinedButton(
        onClick = onPickLocalAudio,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .padding(top = 4.dp),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, GdsColors.Border),
    ) {
        Icon(Icons.Default.AudioFile, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text("Play Local Audio File From Phone", fontSize = 12.sp, color = GdsColors.TextPrimary)
    }
}
