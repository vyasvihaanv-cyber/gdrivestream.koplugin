package com.gdrivestream.audio.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.text.TextStyle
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

private val EBOOK_EXTENSIONS = setOf(
    "epub", "pdf", "mobi", "azw", "azw3", "fb2", "djvu", "cbz", "cbr",
    "txt", "md", "rtf", "doc", "docx", "html", "htm", "chm",
)

private fun DriveItem.isBookDocument(): Boolean =
    !isFolder && !isAudio && EBOOK_EXTENSIONS.contains(ext.lowercase())

/**
 * Cloud & Local Library browser with borderless pill search, plain-text path breadcrumbs,
 * smooth List <-> 2-col Cover Grid crossfade, and realistic 2:3 cover aspect ratio for ebooks.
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
                .padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Pill Search Bar + Up Button (no boxed TextField border)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                IconButton(
                    onClick = { if (canGoUp) vm.goUpLibrary() },
                    enabled = canGoUp,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Go up one folder",
                        tint = if (canGoUp) GdsColors.TextPrimary else GdsColors.TextMuted.copy(alpha = 0.35f),
                    )
                }
                TextField(
                    value = searchInput,
                    onValueChange = { searchInput = it },
                    placeholder = { Text("Search audiobooks & folders…", fontSize = 13.sp, maxLines = 1, color = GdsColors.TextMuted) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = GdsColors.TextMuted, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (searchInput.isNotEmpty()) {
                            IconButton(onClick = { searchInput = ""; triggerSearch() }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search", tint = GdsColors.TextMuted, modifier = Modifier.size(18.dp))
                            }
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { triggerSearch() }),
                    shape = RoundedCornerShape(999.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = GdsColors.CardAlt,
                        unfocusedContainerColor = GdsColors.CardAlt,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                        focusedTextColor = GdsColors.TextPrimary,
                        unfocusedTextColor = GdsColors.TextPrimary,
                    ),
                    modifier = Modifier.weight(1f),
                )
            }

            // Quick Folders + View Toggle + Plain Breadcrumbs
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    onClick = { searchInput = ""; vm.openQuickFolder("audio") },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 40.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = GdsColors.CardAlt,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(14.dp), tint = GdsColors.Accent)
                        Spacer(Modifier.width(5.dp))
                        Text("Audio Folder", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = GdsColors.TextPrimary, maxLines = 1)
                    }
                }
                Surface(
                    onClick = { searchInput = ""; vm.openQuickFolder("root") },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 40.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = GdsColors.CardAlt,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(14.dp), tint = GdsColors.FolderAmber)
                        Spacer(Modifier.width(5.dp))
                        Text("Root", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = GdsColors.TextPrimary, maxLines = 1)
                    }
                }
                IconButton(
                    onClick = { isGridMode = !isGridMode },
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = if (isGridMode) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                        contentDescription = if (isGridMode) "Switch to list view" else "Switch to cover grid view",
                        tint = GdsColors.Accent,
                    )
                }
                IconButton(
                    onClick = { refreshCurrent() },
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh folder", tint = GdsColors.TextMuted)
                }
            }

            // Plain Text Breadcrumbs (no bordered pill chain)
            if (ui.libStack.isNotEmpty() || ui.libSearchQuery.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (ui.libSearchQuery.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = GdsColors.AccentSoft,
                            onClick = {
                                searchInput = ""
                                val top = ui.libStack.lastOrNull()
                                if (top != null) vm.loadFolder(top.id, top.name, pushStack = false, searchQuery = "")
                            },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "Search: “${ui.libSearchQuery}”",
                                    fontSize = 12.sp,
                                    color = GdsColors.Accent,
                                    fontWeight = FontWeight.Medium,
                                )
                                Icon(Icons.Default.Close, contentDescription = "Clear search", tint = GdsColors.Accent, modifier = Modifier.size(13.dp))
                            }
                        }
                    } else {
                        ui.libStack.forEachIndexed { idx, entry ->
                            val isCurrent = idx == ui.libStack.lastIndex
                            Text(
                                text = entry.name,
                                fontSize = 12.sp,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isCurrent) GdsColors.TextPrimary else GdsColors.TextMuted,
                                maxLines = 1,
                                modifier = Modifier
                                    .clickable(enabled = !isCurrent) { vm.jumpToStackIndex(idx) }
                                    .padding(horizontal = 4.dp, vertical = 3.dp),
                            )
                            if (!isCurrent) {
                                Text("/", fontSize = 12.sp, color = GdsColors.TextMuted.copy(alpha = 0.6f))
                            }
                        }
                    }
                }
            }

            // Borderless Filter & Sort Strip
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
                        onClick = { filterMode = tab },
                        modifier = Modifier.defaultMinSize(minHeight = 36.dp),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = tab.label,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) Color.White else GdsColors.TextMuted,
                            )
                        }
                    }
                }

                Spacer(Modifier.width(4.dp))

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = GdsColors.CardAlt,
                    onClick = {
                        sortMode = if (sortMode == LibrarySort.NAME) LibrarySort.LARGEST else LibrarySort.NAME
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 36.dp),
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
                            fontWeight = FontWeight.Medium,
                            color = GdsColors.TextPrimary,
                        )
                    }
                }
            }

            // Play Folder Banner
            if (audioCount > 0 && ui.libStack.isNotEmpty() && ui.libSearchQuery.isBlank()) {
                val folderKey = ui.libStack.last().id
                val folderName = ui.libStack.last().name
                val isFolderOffline = ui.offlineState.books.containsKey(folderKey)
                val isFolderDl = ui.offlineState.activeDownload?.key == folderKey
                val playFolderInteract = remember { MutableInteractionSource() }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = GdsColors.GreenBg,
                    border = if (GdsColors.isAmoled) BorderStroke(0.75.dp, GdsColors.GreenBorder) else null,
                    onClick = { vm.playCurrentFolderAsAudiobook() },
                    interactionSource = playFolderInteract,
                    modifier = Modifier
                        .fillMaxWidth()
                        .pressDetent(playFolderInteract, pressedScale = 0.985f),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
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
                                    text = "Play Folder ($audioCount tracks)",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    color = GdsColors.GreenText,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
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

            // Content body: Error / Loading / Empty / List <-> Grid transition
            if (ui.libError != null) {
                GdsCard(borderColor = GdsColors.DangerBorder, containerColor = GdsColors.DangerBg) {
                    Text("Could not load folder", fontWeight = FontWeight.SemiBold, color = GdsColors.DangerText, fontSize = 14.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(ui.libError, color = GdsColors.TextPrimary, fontSize = 12.sp)
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { refreshCurrent() },
                        colors = ButtonDefaults.buttonColors(containerColor = GdsColors.Accent),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Retry", fontWeight = FontWeight.SemiBold)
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
                                text = if (ui.libItems.isEmpty()) "This folder is empty" else "No items match this filter",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                color = GdsColors.TextPrimary,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = if (ui.libItems.isEmpty()) {
                                    "Switch folders, open a local audio file on your phone, or pull down to refresh."
                                } else {
                                    "Switch back to All to see everything in this folder."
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
                                        Text("Show All", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                    }
                                } else {
                                    Button(
                                        onClick = { vm.openQuickFolder("root") },
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp),
                                    ) {
                                        Text("Go to Root", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                    }
                                }
                                Surface(
                                    onClick = onPickLocalAudio,
                                    shape = RoundedCornerShape(10.dp),
                                    color = GdsColors.CardAlt,
                                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 11.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(Icons.Default.AudioFile, contentDescription = null, modifier = Modifier.size(16.dp), tint = GdsColors.Accent)
                                        Spacer(Modifier.width(5.dp))
                                        Text("Play Local", color = GdsColors.TextPrimary, fontWeight = FontWeight.Medium, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                AnimatedContent(
                    targetState = isGridMode,
                    transitionSpec = {
                        fadeIn(GdsMotion.CalmFadeTween) togetherWith fadeOut(GdsMotion.CalmFadeTween)
                    },
                    label = "libViewMode",
                ) { grid ->
                    if (grid) {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 120.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            gridItems(visibleItems, key = { it.id }) { item ->
                                val isPlayingItem = ui.activeKey == item.id ||
                                    (ui.playlist.getOrNull(ui.currentTrackIndex)?.id == item.id && ui.isPlaying)
                                LibraryGridTile(
                                    item = item,
                                    isPlaying = isPlayingItem && ui.isPlaying,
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
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(visibleItems, key = { it.id }) { item ->
                                val isPlayingItem = (ui.activeKey == item.id ||
                                    ui.playlist.getOrNull(ui.currentTrackIndex)?.id == item.id) && ui.isPlaying
                                LibraryListRow(
                                    item = item,
                                    isPlaying = isPlayingItem,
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
    }
}

@Composable
private fun LibraryListRow(
    item: DriveItem,
    isPlaying: Boolean,
    isDone: Boolean,
    isOffline: Boolean,
    isDownloading: Boolean,
    onTap: () -> Unit,
    onDownloadAction: () -> Unit,
) {
    val canDownload = item.isFolder || item.isAudio
    val isEbook = item.isBookDocument()
    val interact = remember { MutableInteractionSource() }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = GdsColors.Card,
        border = if (GdsColors.isAmoled) BorderStroke(0.75.dp, if (isOffline) GdsColors.OfflineBadgeBorder else GdsColors.Border) else null,
        onClick = onTap,
        interactionSource = interact,
        modifier = Modifier
            .fillMaxWidth()
            .pressDetent(interact, pressedScale = 0.985f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BookCoverArt(
                title = item.name,
                width = if (isEbook) 38.dp else 46.dp,
                height = if (isEbook) 54.dp else 46.dp,
                cornerRadius = if (isEbook) 6.dp else 10.dp,
                fontSize = if (isEbook) 13.sp else 15.sp,
                isActive = false,
                coverKey = item.id,
                coverFolderId = if (item.isFolder) item.id else null,
                coverSampleTrack = if (item.isAudio) item else null,
            )

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = item.name,
                    color = if (isPlaying) GdsColors.Accent else GdsColors.TextPrimary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (isPlaying) {
                        MiniEqualizerBars(isPlaying = true, color = GdsColors.Accent, maxHeight = 10.dp)
                    }
                    val meta = buildString {
                        when {
                            item.isFolder -> append("Folder")
                            item.isAudio -> append(item.ext.ifBlank { "audio" }.uppercase())
                            else -> append(item.ext.ifBlank { "file" }.uppercase())
                        }
                        if (item.size > 0L) append(" · ${NaturalSort.formatBytes(item.size)}")
                        if (isOffline) append(" · Offline")
                    }
                    Text(
                        text = meta,
                        color = GdsColors.TextMuted,
                        fontSize = 11.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                    if (isDone) {
                        Icon(Icons.Default.CheckCircle, contentDescription = "Done", tint = GdsColors.Green, modifier = Modifier.size(13.dp))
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
    isPlaying: Boolean,
    isDone: Boolean,
    isOffline: Boolean,
    isDownloading: Boolean,
    onTap: () -> Unit,
    onDownloadAction: () -> Unit,
) {
    val canDownload = item.isFolder || item.isAudio
    val isEbook = item.isBookDocument()
    val interact = remember { MutableInteractionSource() }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = GdsColors.Card,
        border = if (GdsColors.isAmoled) BorderStroke(0.75.dp, if (isOffline) GdsColors.OfflineBadgeBorder else GdsColors.Border) else null,
        onClick = onTap,
        interactionSource = interact,
        modifier = Modifier
            .fillMaxWidth()
            .pressDetent(interact, pressedScale = 0.97f),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(106.dp),
                contentAlignment = Alignment.Center,
            ) {
                BookCoverArt(
                    title = item.name,
                    width = if (isEbook) 72.dp else 96.dp,
                    height = if (isEbook) 104.dp else 96.dp,
                    cornerRadius = if (isEbook) 8.dp else 14.dp,
                    fontSize = if (isEbook) 22.sp else 26.sp,
                    isActive = false,
                    coverKey = item.id,
                    coverFolderId = if (item.isFolder) item.id else null,
                    coverSampleTrack = if (item.isAudio) item else null,
                )
                if (canDownload) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = GdsColors.Card.copy(alpha = 0.92f),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(38.dp),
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
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }
                }
            }

            Text(
                text = item.name,
                color = if (isPlaying) GdsColors.Accent else GdsColors.TextPrimary,
                fontWeight = FontWeight.Medium,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (isPlaying) {
                    MiniEqualizerBars(isPlaying = true, color = GdsColors.Accent, maxHeight = 10.dp)
                }
                val meta = buildString {
                    when {
                        item.isFolder -> append("Folder")
                        item.size > 0L -> append(NaturalSort.formatBytes(item.size))
                        else -> append(item.ext.uppercase())
                    }
                    if (isOffline) append(" · Offline")
                }
                Text(
                    text = meta,
                    fontSize = 11.sp,
                    color = GdsColors.TextMuted,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
                if (isDone) {
                    Icon(Icons.Default.CheckCircle, contentDescription = "Done", tint = GdsColors.Green, modifier = Modifier.size(13.dp))
                }
            }
        }
    }
}

@Composable
private fun LibraryLocalFileFooter(
    onPickLocalAudio: () -> Unit,
) {
    Surface(
        onClick = onPickLocalAudio,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .defaultMinSize(minHeight = 46.dp),
        shape = RoundedCornerShape(12.dp),
        color = GdsColors.CardAlt,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.AudioFile, contentDescription = null, modifier = Modifier.size(16.dp), tint = GdsColors.Accent)
            Spacer(Modifier.width(6.dp))
            Text("Play Local File on Phone", color = GdsColors.TextPrimary, fontWeight = FontWeight.Medium, fontSize = 13.sp)
        }
    }
}
