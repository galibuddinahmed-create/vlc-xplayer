package com.vlcxplayer.app.ui.library

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.AddLink
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.vlcxplayer.app.data.local.LibraryTab
import com.vlcxplayer.app.data.local.PlaybackStateEntity
import com.vlcxplayer.app.data.local.SortOrder
import com.vlcxplayer.app.data.local.StreamHistoryEntity
import com.vlcxplayer.app.data.media.Formatters
import com.vlcxplayer.app.data.media.VideoFolder
import com.vlcxplayer.app.data.media.VideoItem
import com.vlcxplayer.app.data.media.VideoRowUiModel
import com.vlcxplayer.app.ui.theme.LocalXColors
import com.vlcxplayer.app.ui.theme.XBadgeBg
import com.vlcxplayer.app.ui.theme.XCyanAccent
import com.vlcxplayer.app.ui.theme.XGlassBorder
import com.vlcxplayer.app.ui.theme.XGlassPill
import com.vlcxplayer.app.ui.theme.XGreenSuccess
import com.vlcxplayer.app.ui.theme.XOrange
import com.vlcxplayer.app.ui.theme.XOrangeBright
import com.vlcxplayer.app.ui.theme.XOrangeGlow
import com.vlcxplayer.app.ui.theme.XTextMuted
import com.vlcxplayer.app.ui.theme.XTextPrimary
import com.vlcxplayer.app.ui.theme.XTextSecondary

private val CardShape = RoundedCornerShape(18.dp)
private val ThumbShape = RoundedCornerShape(12.dp)
private val BadgeShape = RoundedCornerShape(6.dp)
private val PillShape = RoundedCornerShape(999.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    state: LibraryUiState,
    hasStoragePermission: Boolean,
    onRequestPermission: () -> Unit,
    onPickSingleVideo: () -> Unit,
    onPickSubtitleFolder: () -> Unit,
    onRefresh: () -> Unit,
    onSelectTab: (LibraryTab) -> Unit,
    onOpenFolder: (VideoFolder) -> Unit,
    onCloseFolder: () -> Unit,
    onToggleSearch: (Boolean) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onToggleGridView: () -> Unit,
    onSelectSortOrder: (SortOrder) -> Unit,
    onPlayVideo: (VideoItem, List<VideoItem>) -> Unit,
    onResumeWatched: (PlaybackStateEntity) -> Unit,
    onRemoveHistoryItem: (String) -> Unit,
    onPlayStream: (url: String, title: String) -> Unit,
    onDeleteStream: (String) -> Unit,
    onSaveSettings: (Boolean, Boolean, String, String, String, Boolean, Boolean) -> Unit
) {
    val colors = LocalXColors.current
    var sortMenuOpen by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var historyExpanded by remember { mutableStateOf(false) }

    BackHandler(enabled = state.selectedFolder != null || state.isSearchActive) {
        if (state.isSearchActive) onToggleSearch(false)
        else if (state.selectedFolder != null) onCloseFolder()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            // Modern 2026 Editorial Header
            VeloHeader(
                state = state,
                sortMenuOpen = sortMenuOpen,
                onSortMenuChange = { sortMenuOpen = it },
                onCloseFolder = onCloseFolder,
                onToggleSearch = onToggleSearch,
                onSearchQueryChange = onSearchQueryChange,
                onToggleGridView = onToggleGridView,
                onSelectSortOrder = onSelectSortOrder,
                onOpenSettings = { settingsOpen = true }
            )

            // Main Content
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                when {
                    state.activeTab == LibraryTab.STREAMS -> {
                        NetworkStreamTab(
                            streams = state.streamHistory,
                            onPlayStream = onPlayStream,
                            onDeleteStream = onDeleteStream,
                            onPickSingleVideo = onPickSingleVideo
                        )
                    }
                    !hasStoragePermission -> {
                        PermissionRequiredCard(
                            onRequestPermission = onRequestPermission,
                            onPickSingleVideo = onPickSingleVideo
                        )
                    }
                    state.isInitialLoading -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = XOrange, strokeWidth = 2.5.dp)
                        }
                    }
                    else -> {
                        PullToRefreshBox(
                            isRefreshing = state.isRefreshing,
                            onRefresh = onRefresh,
                            modifier = Modifier.fillMaxSize()
                        ) {
                            when {
                                state.selectedFolder != null -> {
                                    val playlist = remember(state.selectedFolder.videos) {
                                        state.selectedFolder.videos.map { it.video }
                                    }
                                    VideoCollectionView(
                                        rows = state.selectedFolder.videos,
                                        isGrid = state.settings.isGridView,
                                        onVideoClick = { video -> onPlayVideo(video, playlist) }
                                    )
                                }
                                state.activeTab == LibraryTab.FOLDERS -> {
                                    if (state.folders.isEmpty()) {
                                        EmptyLibraryView(onRefresh = onRefresh, onPickSingleVideo = onPickSingleVideo)
                                    } else {
                                        FolderCollectionView(
                                            folders = state.folders,
                                            isGrid = state.settings.isGridView,
                                            recentlyWatched = state.recentlyWatched,
                                            historyExpanded = historyExpanded,
                                            onToggleHistoryExpanded = { historyExpanded = !historyExpanded },
                                            onResumeWatched = onResumeWatched,
                                            onRemoveHistoryItem = onRemoveHistoryItem,
                                            onFolderClick = onOpenFolder
                                        )
                                    }
                                }
                                else -> {
                                    if (state.videos.isEmpty()) {
                                        EmptyLibraryView(onRefresh = onRefresh, onPickSingleVideo = onPickSingleVideo)
                                    } else {
                                        val playlist = remember(state.videos) { state.videos.map { it.video } }
                                        VideoCollectionView(
                                            rows = state.videos,
                                            isGrid = state.settings.isGridView,
                                            onVideoClick = { video -> onPlayVideo(video, playlist) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Subtle Auto-Refresh Banner Pill
                androidx.compose.animation.AnimatedVisibility(
                    visible = state.autoRefreshBanner != null,
                    enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
                    exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp)
                ) {
                    state.autoRefreshBanner?.let { banner ->
                        Row(
                            modifier = Modifier
                                .clip(PillShape)
                                .background(colors.surfaceElevated)
                                .border(0.75.dp, XCyanAccent.copy(alpha = 0.5f), PillShape)
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(XCyanAccent)
                            )
                            Text(banner, color = XTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }

        // Modern 2026 Floating Frosted Pill Navigation Dock
        FloatingVeloDock(
            activeTab = state.activeTab,
            onSelectTab = onSelectTab,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
        )
    }

    if (settingsOpen) {
        SettingsDialog(
            settings = state.settings,
            onPickSubtitleFolder = onPickSubtitleFolder,
            onDismiss = { settingsOpen = false },
            onSave = { oled, autoLocal, lang, osKey, subDlKey, autoSync, hwAccel ->
                onSaveSettings(oled, autoLocal, lang, osKey, subDlKey, autoSync, hwAccel)
                settingsOpen = false
            }
        )
    }
}

@Composable
private fun VeloHeader(
    state: LibraryUiState,
    sortMenuOpen: Boolean,
    onSortMenuChange: (Boolean) -> Unit,
    onCloseFolder: () -> Unit,
    onToggleSearch: (Boolean) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onToggleGridView: () -> Unit,
    onSelectSortOrder: (SortOrder) -> Unit,
    onOpenSettings: () -> Unit
) {
    val colors = LocalXColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (state.isSearchActive) {
            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text("Search movies, shows, folders...", color = XTextMuted, fontSize = 14.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = XOrange,
                    unfocusedBorderColor = colors.border,
                    focusedTextColor = XTextPrimary,
                    unfocusedTextColor = XTextPrimary,
                    cursorColor = XOrange,
                    focusedContainerColor = colors.surface,
                    unfocusedContainerColor = colors.surface
                ),
                shape = PillShape
            )
            HeaderIconPill(onClick = { onToggleSearch(false) }) {
                Icon(Icons.Default.Close, contentDescription = "Close", tint = XTextPrimary, modifier = Modifier.size(19.dp))
            }
        } else if (state.selectedFolder != null) {
            HeaderIconPill(onClick = onCloseFolder) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = XTextPrimary, modifier = Modifier.size(19.dp))
            }
            Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
                Text(
                    text = state.selectedFolder.name,
                    color = XTextPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${state.selectedFolder.videoCount} videos  •  ${state.selectedFolder.totalSizeText}",
                    color = XTextSecondary,
                    fontSize = 11.sp
                )
            }
            HeaderIconPill(onClick = onToggleGridView) {
                Icon(
                    imageVector = if (state.settings.isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                    contentDescription = "Layout",
                    tint = XTextPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }
            HeaderIconPill(onClick = { onToggleSearch(true) }) {
                Icon(Icons.Default.Search, contentDescription = "Search", tint = XTextPrimary, modifier = Modifier.size(18.dp))
            }
        } else {
            // Minimalist 2026 "velo" geometric wordmark
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "velo",
                    color = XTextPrimary,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-1.0).sp
                )
                Spacer(Modifier.width(3.dp))
                Box(
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(XOrange)
                )
            }

            HeaderIconPill(onClick = { onToggleSearch(true) }) {
                Icon(Icons.Default.Search, contentDescription = "Search", tint = XTextPrimary, modifier = Modifier.size(18.dp))
            }
            if (state.activeTab != LibraryTab.STREAMS) {
                HeaderIconPill(onClick = onToggleGridView) {
                    Icon(
                        imageVector = if (state.settings.isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                        contentDescription = "Layout",
                        tint = XTextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Box {
                    HeaderIconPill(onClick = { onSortMenuChange(true) }) {
                        Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort", tint = XTextPrimary, modifier = Modifier.size(18.dp))
                    }
                    DropdownMenu(
                        expanded = sortMenuOpen,
                        onDismissRequest = { onSortMenuChange(false) },
                        modifier = Modifier.background(colors.surfaceElevated)
                    ) {
                        SortOrder.entries.forEach { order ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = order.label,
                                        color = if (order == state.settings.sortOrder) XOrangeBright else XTextPrimary,
                                        fontWeight = if (order == state.settings.sortOrder) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                onClick = {
                                    onSelectSortOrder(order)
                                    onSortMenuChange(false)
                                }
                            )
                        }
                    }
                }
            }
            HeaderIconPill(onClick = onOpenSettings) {
                Icon(Icons.Default.Settings, contentDescription = "Settings", tint = XTextPrimary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun HeaderIconPill(onClick: () -> Unit, content: @Composable () -> Unit) {
    val colors = LocalXColors.current
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(colors.surface)
            .border(0.75.dp, colors.border, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
private fun FloatingVeloDock(
    activeTab: LibraryTab,
    onSelectTab: (LibraryTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalXColors.current
    Surface(
        modifier = modifier,
        shape = PillShape,
        color = colors.surfaceElevated.copy(alpha = 0.94f),
        border = BorderStroke(0.75.dp, XGlassBorder),
        shadowElevation = 12.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DockItem(
                icon = Icons.Default.Folder,
                label = "Library",
                selected = activeTab == LibraryTab.FOLDERS,
                onClick = { onSelectTab(LibraryTab.FOLDERS) }
            )
            DockItem(
                icon = Icons.Default.VideoLibrary,
                label = "Videos",
                selected = activeTab == LibraryTab.ALL_VIDEOS,
                onClick = { onSelectTab(LibraryTab.ALL_VIDEOS) }
            )
            DockItem(
                icon = Icons.Default.Wifi,
                label = "Stream",
                selected = activeTab == LibraryTab.STREAMS,
                onClick = { onSelectTab(LibraryTab.STREAMS) }
            )
        }
    }
}

@Composable
private fun DockItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(PillShape)
            .background(if (selected) XOrange else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = if (selected) 16.dp else 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) Color.White else XTextSecondary,
            modifier = Modifier.size(18.dp)
        )
        if (selected) {
            Text(
                text = label,
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/**
 * 1-Column Default Library View (thumbnail on the left, full folder name & details on the right)
 * with optional 2-Column Gallery toggle from the header.
 */
@Composable
private fun FolderCollectionView(
    folders: List<VideoFolder>,
    isGrid: Boolean,
    recentlyWatched: List<PlaybackStateEntity>,
    historyExpanded: Boolean,
    onToggleHistoryExpanded: () -> Unit,
    onResumeWatched: (PlaybackStateEntity) -> Unit,
    onRemoveHistoryItem: (String) -> Unit,
    onFolderClick: (VideoFolder) -> Unit
) {
    val colors = LocalXColors.current
    val cardBorder = remember(colors.border) { BorderStroke(0.75.dp, colors.border) }

    if (!isGrid) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (recentlyWatched.isNotEmpty()) {
                item(key = "continue_watching_section", contentType = "continue") {
                    ExpandableContinueWatchingSection(
                        recentlyWatched = recentlyWatched,
                        expanded = historyExpanded,
                        onToggleExpanded = onToggleHistoryExpanded,
                        onResumeWatched = onResumeWatched,
                        onRemoveHistoryItem = onRemoveHistoryItem
                    )
                }
            }

            item(key = "folders_label", contentType = "header") {
                Text(
                    text = "FOLDERS",
                    color = XTextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp,
                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                )
            }

            items(folders, key = { it.bucketId }, contentType = { "folder_row" }) { folder ->
                Surface(
                    onClick = { onFolderClick(folder) },
                    color = colors.surface,
                    shape = CardShape,
                    border = cardBorder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .width(116.dp)
                                .height(68.dp)
                                .clip(ThumbShape)
                                .background(colors.surfaceElevated),
                            contentAlignment = Alignment.Center
                        ) {
                            if (folder.coverUri != null) {
                                FastThumbImage(uri = folder.coverUri, contentDescription = folder.name)
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(0x45000000))
                            )
                            Icon(
                                imageVector = Icons.Default.Folder,
                                contentDescription = null,
                                tint = XOrangeBright,
                                modifier = Modifier.size(22.dp)
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(5.dp)
                                    .background(XBadgeBg, BadgeShape)
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = "${folder.videoCount}",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = folder.name,
                                    color = XTextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    lineHeight = 19.sp,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (folder.unwatchedCount > 0) {
                                    Spacer(Modifier.width(7.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(XOrangeBright)
                                    )
                                }
                            }
                            Spacer(Modifier.height(5.dp))
                            Text(
                                text = "${folder.videoCount} videos  •  ${folder.totalSizeText}",
                                color = XTextSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }
        }
        return
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (recentlyWatched.isNotEmpty()) {
            item(key = "continue_watching_section", span = { GridItemSpan(2) }, contentType = "continue") {
                ExpandableContinueWatchingSection(
                    recentlyWatched = recentlyWatched,
                    expanded = historyExpanded,
                    onToggleExpanded = onToggleHistoryExpanded,
                    onResumeWatched = onResumeWatched,
                    onRemoveHistoryItem = onRemoveHistoryItem
                )
            }
        }

        item(key = "folders_label", span = { GridItemSpan(2) }, contentType = "header") {
            Text(
                text = "FOLDERS",
                color = XTextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp,
                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
            )
        }

        items(folders, key = { it.bucketId }, contentType = { "folder_tile" }) { folder ->
            Surface(
                onClick = { onFolderClick(folder) },
                color = colors.surface,
                shape = CardShape,
                border = cardBorder,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1.38f)
                ) {
                    if (folder.coverUri != null) {
                        FastThumbImage(uri = folder.coverUri, contentDescription = folder.name)
                    }
                    // Cinema bottom gradient vignette
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color(0x18000000), Color(0x55000000), Color(0xEC000000))
                                )
                            )
                    )
                    // Top-right count pill
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .background(XGlassPill, PillShape)
                            .border(0.5.dp, XGlassBorder, PillShape)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (folder.unwatchedCount > 0) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(XOrangeBright)
                            )
                        }
                        Text(
                            text = "${folder.videoCount}",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    // Bottom title & size
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(11.dp)
                    ) {
                        Text(
                            text = folder.name,
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = folder.totalSizeText,
                            color = Color(0xFFB8C0D4),
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpandableContinueWatchingSection(
    recentlyWatched: List<PlaybackStateEntity>,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onResumeWatched: (PlaybackStateEntity) -> Unit,
    onRemoveHistoryItem: (String) -> Unit
) {
    val colors = LocalXColors.current
    val latest = recentlyWatched.first()
    val previousItems = recentlyWatched.drop(1)

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Section Header + Expand Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "CONTINUE WATCHING",
                color = XTextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp
            )
            if (previousItems.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .clip(PillShape)
                        .background(colors.surface)
                        .border(0.75.dp, colors.border, PillShape)
                        .clickable(onClick = onToggleExpanded)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.History,
                        contentDescription = null,
                        tint = XOrangeBright,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = if (expanded) "Collapse" else "History (${previousItems.size})",
                        color = XOrangeBright,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (expanded) "Collapse History" else "Expand History",
                        tint = XOrangeBright,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }

        // Cinema Hero Card for most recent video
        val heroProgress = if (latest.durationMs > 0) {
            (latest.positionMs.toFloat() / latest.durationMs.toFloat()).coerceIn(0f, 1f)
        } else 0f
        val heroUri = remember(latest.uriString) { Uri.parse(latest.uriString) }

        Surface(
            onClick = { onResumeWatched(latest) },
            color = colors.surface,
            shape = CardShape,
            border = BorderStroke(0.75.dp, XOrange.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(148.dp)
            ) {
                FastThumbImage(uri = heroUri, contentDescription = latest.title)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color(0x22000000), Color(0x66000000), Color(0xEE000000))
                            )
                        )
                )

                // Top-left subtitle badge if attached
                if (latest.externalSubtitlePath != null) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                            .background(XGlassPill, PillShape)
                            .border(0.5.dp, XGlassBorder, PillShape)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Default.ClosedCaption, contentDescription = null, tint = XCyanAccent, modifier = Modifier.size(13.dp))
                        Text("SRT", color = XCyanAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }

                // Bottom info + Play button
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = latest.title,
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        val remainingMs = (latest.durationMs - latest.positionMs).coerceAtLeast(0L)
                        val timeMeta = if (latest.durationMs > 0L) {
                            "${Formatters.formatDuration(latest.positionMs)}  •  ${Formatters.formatDuration(remainingMs)} left"
                        } else {
                            Formatters.formatDuration(latest.positionMs)
                        }
                        Text(text = timeMeta, color = Color(0xFFC2C9DC), fontSize = 11.sp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(XOrange),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Resume", tint = Color.White, modifier = Modifier.size(24.dp))
                    }
                }

                LightweightProgressBar(
                    progress = heroProgress,
                    trackColor = Color(0x44FFFFFF),
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }

        // Smoothly Expandable Previously Watched History List!
        AnimatedVisibility(
            visible = expanded && previousItems.isNotEmpty(),
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                previousItems.forEach { item ->
                    PreviouslyWatchedRow(
                        item = item,
                        onClick = { onResumeWatched(item) },
                        onRemove = { onRemoveHistoryItem(item.uriString) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviouslyWatchedRow(
    item: PlaybackStateEntity,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    val colors = LocalXColors.current
    val progress = if (item.durationMs > 0) {
        (item.positionMs.toFloat() / item.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val thumbUri = remember(item.uriString) { Uri.parse(item.uriString) }

    Surface(
        onClick = onClick,
        color = colors.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.75.dp, colors.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(86.dp)
                    .height(52.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(colors.surfaceElevated)
            ) {
                FastThumbImage(uri = thumbUri, contentDescription = item.title)
                if (progress > 0.01f) {
                    LightweightProgressBar(
                        progress = progress,
                        trackColor = Color(0x66000000),
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    color = XTextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "${Formatters.formatDuration(item.positionMs)} / ${Formatters.formatDuration(item.durationMs)}",
                    color = XTextSecondary,
                    fontSize = 11.sp
                )
            }
            IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Remove from history", tint = XTextMuted, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun VideoCollectionView(
    rows: List<VideoRowUiModel>,
    isGrid: Boolean,
    onVideoClick: (VideoItem) -> Unit
) {
    if (isGrid) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(rows, key = { it.video.id }, contentType = { "video_grid" }) { row ->
                VideoGridCard(row = row, onClick = { onVideoClick(row.video) })
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(rows, key = { it.video.id }, contentType = { "video_list" }) { row ->
                VideoListCard(row = row, onClick = { onVideoClick(row.video) })
            }
        }
    }
}

@Composable
private fun VideoListCard(
    row: VideoRowUiModel,
    onClick: () -> Unit
) {
    val colors = LocalXColors.current
    val cardBorder = remember(colors.border) { BorderStroke(0.75.dp, colors.border) }

    Surface(
        onClick = onClick,
        color = colors.surface,
        shape = CardShape,
        border = cardBorder,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            VideoThumbnailBox(
                row = row,
                modifier = Modifier
                    .width(126.dp)
                    .height(72.dp)
            )
            Spacer(Modifier.width(13.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = row.video.displayName,
                    color = XTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 18.sp
                )
                Spacer(Modifier.height(7.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(text = row.sizeText, color = XTextSecondary, fontSize = 11.sp)
                    if (row.dimensionsText.isNotEmpty()) {
                        Text(text = row.dimensionsText, color = XTextMuted, fontSize = 11.sp)
                    }
                    if (row.hasResume) {
                        Text(
                            text = "Resume",
                            color = XOrangeBright,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoGridCard(
    row: VideoRowUiModel,
    onClick: () -> Unit
) {
    val colors = LocalXColors.current
    val cardBorder = remember(colors.border) { BorderStroke(0.75.dp, colors.border) }

    Surface(
        onClick = onClick,
        color = colors.surface,
        shape = CardShape,
        border = cardBorder,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            VideoThumbnailBox(
                row = row,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 10f)
            )
            Column(modifier = Modifier.padding(11.dp)) {
                Text(
                    text = row.video.displayName,
                    color = XTextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 17.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(text = row.sizeText, color = XTextSecondary, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun VideoThumbnailBox(
    row: VideoRowUiModel,
    modifier: Modifier = Modifier
) {
    val colors = LocalXColors.current
    Box(
        modifier = modifier
            .clip(ThumbShape)
            .background(colors.surfaceElevated)
    ) {
        FastThumbImage(uri = row.video.uri, contentDescription = row.video.title)

        row.resolutionBadge?.let { badge ->
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .background(if (badge == "4K") XOrange else XBadgeBg, BadgeShape)
                    .padding(horizontal = 5.dp, vertical = 1.5.dp)
            ) {
                Text(badge, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (row.hasSubtitle) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .background(XBadgeBg, BadgeShape)
                    .padding(horizontal = 5.dp, vertical = 1.5.dp)
            ) {
                Text("SRT", color = XCyanAccent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(6.dp)
                .background(XBadgeBg, BadgeShape)
                .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            Text(
                text = row.durationText,
                color = Color.White,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        if (row.progress > 0.01f) {
            LightweightProgressBar(
                progress = row.progress,
                trackColor = Color(0x66000000),
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }
}

@Composable
private fun LightweightProgressBar(
    progress: Float,
    trackColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(2.5.dp)
            .background(trackColor)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .height(2.5.dp)
                .background(XOrange)
        )
    }
}

@Composable
private fun FastThumbImage(uri: Uri, contentDescription: String) {
    val context = LocalContext.current
    val request = remember(uri) {
        ImageRequest.Builder(context)
            .data(uri)
            .memoryCacheKey(uri.toString())
            .size(320, 192)
            .crossfade(false)
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun NetworkStreamTab(
    streams: List<StreamHistoryEntity>,
    onPlayStream: (String, String) -> Unit,
    onDeleteStream: (String) -> Unit,
    onPickSingleVideo: () -> Unit
) {
    val colors = LocalXColors.current
    var urlInput by remember { mutableStateOf("") }
    var titleInput by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Surface(
                color = colors.surface,
                shape = CardShape,
                border = BorderStroke(0.75.dp, colors.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.AddLink, contentDescription = null, tint = XOrangeBright)
                        Spacer(Modifier.width(8.dp))
                        Text("Network Stream", color = XTextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                    Text(
                        text = "Play HTTP/HTTPS, HLS (.m3u8), DASH, RTSP, MKV, or MP4 links via LibVLC.",
                        color = XTextSecondary,
                        fontSize = 12.sp
                    )
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text("Stream URL") },
                        placeholder = { Text("https://example.com/video.m3u8", color = XTextMuted) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = XOrange,
                            unfocusedBorderColor = colors.border,
                            focusedTextColor = XTextPrimary,
                            unfocusedTextColor = XTextPrimary,
                            focusedLabelColor = XOrangeBright,
                            unfocusedLabelColor = XTextSecondary,
                            cursorColor = XOrange,
                            focusedContainerColor = colors.bg,
                            unfocusedContainerColor = colors.bg
                        ),
                        shape = RoundedCornerShape(12.dp)
                    )
                    OutlinedTextField(
                        value = titleInput,
                        onValueChange = { titleInput = it },
                        label = { Text("Title (optional, helps subtitle search)") },
                        placeholder = { Text("Inception 2010", color = XTextMuted) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = XOrange,
                            unfocusedBorderColor = colors.border,
                            focusedTextColor = XTextPrimary,
                            unfocusedTextColor = XTextPrimary,
                            focusedLabelColor = XOrangeBright,
                            unfocusedLabelColor = XTextSecondary,
                            cursorColor = XOrange,
                            focusedContainerColor = colors.bg,
                            unfocusedContainerColor = colors.bg
                        ),
                        shape = RoundedCornerShape(12.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                if (urlInput.isNotBlank()) {
                                    onPlayStream(urlInput.trim(), titleInput.trim())
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = XOrange),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Stream", fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(onClick = onPickSingleVideo, shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = XOrangeBright)
                            Spacer(Modifier.width(6.dp))
                            Text("File", color = XTextPrimary)
                        }
                    }
                }
            }
        }

        if (streams.isNotEmpty()) {
            item {
                Text("RECENT STREAMS", color = XTextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            }
            items(streams, key = { it.url }) { stream ->
                Surface(
                    onClick = { onPlayStream(stream.url, stream.title) },
                    color = colors.surface,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(0.75.dp, colors.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Wifi, contentDescription = null, tint = XCyanAccent)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stream.title, color = XTextPrimary, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(stream.url, color = XTextMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { onDeleteStream(stream.url) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete", tint = XTextMuted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionRequiredCard(
    onRequestPermission: () -> Unit,
    onPickSingleVideo: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(CircleShape)
                .background(XOrangeGlow),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.VideoFile, contentDescription = null, tint = XOrangeBright, modifier = Modifier.size(34.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text("Welcome to Velo", color = XTextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Allow video access so Velo can organize your library, auto-detect new downloads, and auto-match local subtitles.",
            color = XTextSecondary,
            fontSize = 13.sp
        )
        Spacer(Modifier.height(22.dp))
        Button(
            onClick = onRequestPermission,
            colors = ButtonDefaults.buttonColors(containerColor = XOrange),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Grant Video Permission", color = Color.White, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onPickSingleVideo,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = XOrangeBright)
            Spacer(Modifier.width(8.dp))
            Text("Or Pick a Single Video File", color = XTextPrimary)
        }
    }
}

@Composable
private fun EmptyLibraryView(
    onRefresh: () -> Unit,
    onPickSingleVideo: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Default.VideoLibrary, contentDescription = null, tint = XTextMuted, modifier = Modifier.size(52.dp))
        Spacer(Modifier.height(12.dp))
        Text("No videos yet", color = XTextPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text("New downloads on your phone appear here automatically.", color = XTextSecondary, fontSize = 13.sp)
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onRefresh, colors = ButtonDefaults.buttonColors(containerColor = XOrange), shape = RoundedCornerShape(12.dp)) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Rescan")
            }
            OutlinedButton(onClick = onPickSingleVideo, shape = RoundedCornerShape(12.dp)) {
                Text("Open File", color = XTextPrimary)
            }
        }
    }
}
