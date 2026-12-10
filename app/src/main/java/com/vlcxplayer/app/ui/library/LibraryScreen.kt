package com.vlcxplayer.app.ui.library

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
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
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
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
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import com.vlcxplayer.app.ui.theme.XGreenSuccess
import com.vlcxplayer.app.ui.theme.XOrange
import com.vlcxplayer.app.ui.theme.XOrangeBright
import com.vlcxplayer.app.ui.theme.XOrangeGlow
import com.vlcxplayer.app.ui.theme.XTextMuted
import com.vlcxplayer.app.ui.theme.XTextPrimary
import com.vlcxplayer.app.ui.theme.XTextSecondary

private val CardShape = RoundedCornerShape(14.dp)
private val ThumbShape = RoundedCornerShape(10.dp)
private val BadgeShape = RoundedCornerShape(4.dp)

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
    onResumeLastPlayed: (PlaybackStateEntity) -> Unit,
    onPlayStream: (url: String, title: String) -> Unit,
    onDeleteStream: (String) -> Unit,
    onSaveSettings: (Boolean, Boolean, String, String, String, Boolean, Boolean) -> Unit
) {
    val colors = LocalXColors.current
    var sortMenuOpen by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }

    BackHandler(enabled = state.selectedFolder != null || state.isSearchActive) {
        if (state.isSearchActive) onToggleSearch(false)
        else if (state.selectedFolder != null) onCloseFolder()
    }

    Scaffold(
        containerColor = colors.bg,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = colors.bg,
                        titleContentColor = XTextPrimary
                    ),
                    navigationIcon = {
                        if (state.selectedFolder != null) {
                            IconButton(onClick = onCloseFolder) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = XTextPrimary)
                            }
                        }
                    },
                    title = {
                        if (state.isSearchActive) {
                            OutlinedTextField(
                                value = state.searchQuery,
                                onValueChange = onSearchQueryChange,
                                placeholder = { Text("Search movies, episodes...", color = XTextMuted, fontSize = 14.sp) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = XOrange,
                                    unfocusedBorderColor = colors.border,
                                    focusedTextColor = XTextPrimary,
                                    unfocusedTextColor = XTextPrimary,
                                    cursorColor = XOrange,
                                    focusedContainerColor = colors.surface,
                                    unfocusedContainerColor = colors.surface
                                ),
                                shape = RoundedCornerShape(12.dp)
                            )
                        } else if (state.selectedFolder != null) {
                            Column {
                                Text(
                                    text = state.selectedFolder.name,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${state.selectedFolder.videoCount} videos  •  ${state.selectedFolder.totalSizeText}",
                                    fontSize = 11.sp,
                                    color = XTextSecondary
                                )
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Brush.linearGradient(listOf(XOrange, XOrangeBright))),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                                }
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = "XPlayer",
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.4).sp,
                                    color = XTextPrimary
                                )
                                Spacer(Modifier.width(6.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(XOrangeGlow)
                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                ) {
                                    Text(
                                        text = "VLC",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = XOrangeBright
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        if (state.isSearchActive) {
                            IconButton(onClick = { onToggleSearch(false) }) {
                                Icon(Icons.Default.Close, contentDescription = "Close Search", tint = XTextPrimary)
                            }
                        } else {
                            IconButton(onClick = { onToggleSearch(true) }) {
                                Icon(Icons.Default.Search, contentDescription = "Search", tint = XTextPrimary)
                            }
                            if (state.activeTab != LibraryTab.STREAMS) {
                                IconButton(onClick = onToggleGridView) {
                                    Icon(
                                        imageVector = if (state.settings.isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                                        contentDescription = "Toggle Layout",
                                        tint = XTextPrimary
                                    )
                                }
                                Box {
                                    IconButton(onClick = { sortMenuOpen = true }) {
                                        Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort", tint = XTextPrimary)
                                    }
                                    DropdownMenu(
                                        expanded = sortMenuOpen,
                                        onDismissRequest = { sortMenuOpen = false },
                                        modifier = Modifier.background(colors.surfaceElevated)
                                    ) {
                                        SortOrder.entries.forEach { order ->
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = order.label,
                                                        color = if (order == state.settings.sortOrder) XOrange else XTextPrimary,
                                                        fontWeight = if (order == state.settings.sortOrder) FontWeight.Bold else FontWeight.Normal
                                                    )
                                                },
                                                onClick = {
                                                    onSelectSortOrder(order)
                                                    sortMenuOpen = false
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                            IconButton(onClick = { settingsOpen = true }) {
                                Icon(Icons.Default.Settings, contentDescription = "Settings", tint = XTextPrimary)
                            }
                        }
                    }
                )
                HorizontalDivider(thickness = 0.5.dp, color = colors.border)
            }
        },
        bottomBar = {
            Column {
                HorizontalDivider(thickness = 0.5.dp, color = colors.border)
                NavigationBar(
                    containerColor = colors.bg,
                    tonalElevation = 0.dp
                ) {
                    NavigationBarItem(
                        selected = state.activeTab == LibraryTab.FOLDERS,
                        onClick = { onSelectTab(LibraryTab.FOLDERS) },
                        icon = { Icon(Icons.Default.Folder, contentDescription = "Folders") },
                        label = { Text("Folders", fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = XOrange,
                            selectedTextColor = XOrange,
                            unselectedIconColor = XTextMuted,
                            unselectedTextColor = XTextMuted,
                            indicatorColor = XOrangeGlow
                        )
                    )
                    NavigationBarItem(
                        selected = state.activeTab == LibraryTab.ALL_VIDEOS,
                        onClick = { onSelectTab(LibraryTab.ALL_VIDEOS) },
                        icon = { Icon(Icons.Default.VideoLibrary, contentDescription = "Videos") },
                        label = { Text("Videos", fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = XOrange,
                            selectedTextColor = XOrange,
                            unselectedIconColor = XTextMuted,
                            unselectedTextColor = XTextMuted,
                            indicatorColor = XOrangeGlow
                        )
                    )
                    NavigationBarItem(
                        selected = state.activeTab == LibraryTab.STREAMS,
                        onClick = { onSelectTab(LibraryTab.STREAMS) },
                        icon = { Icon(Icons.Default.Wifi, contentDescription = "Stream") },
                        label = { Text("Stream", fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = XOrange,
                            selectedTextColor = XOrange,
                            unselectedIconColor = XTextMuted,
                            unselectedTextColor = XTextMuted,
                            indicatorColor = XOrangeGlow
                        )
                    )
                }
            }
        },
        floatingActionButton = {
            val lastPlayed = state.lastPlayed
            if (lastPlayed != null && state.activeTab != LibraryTab.STREAMS) {
                FloatingActionButton(
                    onClick = { onResumeLastPlayed(lastPlayed) },
                    containerColor = XOrange,
                    contentColor = Color.White,
                    shape = CircleShape,
                    modifier = Modifier.size(54.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Resume Last Video",
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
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
                                    FolderListView(
                                        folders = state.folders,
                                        lastPlayed = state.lastPlayed,
                                        onResumeLastPlayed = onResumeLastPlayed,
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

            AnimatedVisibility(
                visible = state.autoRefreshBanner != null,
                enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp)
            ) {
                state.autoRefreshBanner?.let { banner ->
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(colors.surfaceElevated)
                            .border(0.75.dp, XGreenSuccess.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(XGreenSuccess)
                        )
                        Text(banner, color = XTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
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
private fun FolderListView(
    folders: List<VideoFolder>,
    lastPlayed: PlaybackStateEntity?,
    onResumeLastPlayed: (PlaybackStateEntity) -> Unit,
    onFolderClick: (VideoFolder) -> Unit
) {
    val colors = LocalXColors.current
    val cardBorder = remember(colors.border) { BorderStroke(0.75.dp, colors.border) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (lastPlayed != null) {
            item(key = "continue_watching", contentType = "banner") {
                ContinueWatchingCard(
                    state = lastPlayed,
                    onClick = { onResumeLastPlayed(lastPlayed) }
                )
            }
        }
        items(folders, key = { it.bucketId }, contentType = { "folder" }) { folder ->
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
                            .width(86.dp)
                            .height(56.dp)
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
                                .background(Color(0x52000000))
                        )
                        Icon(
                            imageVector = Icons.Default.Folder,
                            contentDescription = null,
                            tint = XOrangeBright,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    Spacer(Modifier.width(14.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = folder.name,
                                color = XTextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (folder.unwatchedCount > 0) {
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(XOrange)
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "${folder.videoCount} videos  •  ${folder.totalSizeText}",
                            color = XTextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }
        item(key = "spacer") { Spacer(Modifier.height(74.dp)) }
    }
}

@Composable
private fun ContinueWatchingCard(
    state: PlaybackStateEntity,
    onClick: () -> Unit
) {
    val colors = LocalXColors.current
    val progress = if (state.durationMs > 0) {
        (state.positionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val thumbUri = remember(state.uriString) { Uri.parse(state.uriString) }

    Surface(
        onClick = onClick,
        color = colors.surface,
        shape = CardShape,
        border = BorderStroke(0.75.dp, XOrange.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .width(72.dp)
                        .height(44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.surfaceElevated),
                    contentAlignment = Alignment.Center
                ) {
                    FastThumbImage(uri = thumbUri, contentDescription = state.title)
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(XOrange.copy(alpha = 0.92f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Resume", tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "CONTINUE WATCHING",
                        color = XOrangeBright,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = state.title,
                        color = XTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${Formatters.formatDuration(state.positionMs)} / ${Formatters.formatDuration(state.durationMs)}",
                        color = XTextSecondary,
                        fontSize = 11.sp
                    )
                }
                if (state.externalSubtitlePath != null) {
                    Icon(
                        imageVector = Icons.Default.ClosedCaption,
                        contentDescription = "Subtitle Attached",
                        tint = XCyanAccent,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            LightweightProgressBar(progress = progress, trackColor = colors.border)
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
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(rows, key = { it.video.id }, contentType = { "video_grid" }) { row ->
                VideoGridCard(row = row, onClick = { onVideoClick(row.video) })
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            items(rows, key = { it.video.id }, contentType = { "video_list" }) { row ->
                VideoListCard(row = row, onClick = { onVideoClick(row.video) })
            }
            item(key = "spacer") { Spacer(Modifier.height(74.dp)) }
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
            modifier = Modifier.padding(9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            VideoThumbnailBox(
                row = row,
                modifier = Modifier
                    .width(122.dp)
                    .height(70.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = row.video.displayName,
                    color = XTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 18.sp
                )
                Spacer(Modifier.height(6.dp))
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
            Column(modifier = Modifier.padding(10.dp)) {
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
                    .padding(5.dp)
                    .background(if (badge == "4K") XOrange else XBadgeBg, BadgeShape)
                    .padding(horizontal = 5.dp, vertical = 1.dp)
            ) {
                Text(badge, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (row.hasSubtitle) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .background(XBadgeBg, BadgeShape)
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            ) {
                Text("SRT", color = XCyanAccent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(5.dp)
                .background(XBadgeBg, BadgeShape)
                .padding(horizontal = 5.dp, vertical = 1.dp)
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

/**
 * Zero-jank OS + Disk-cached video thumbnail image (no crossfade allocation during flings).
 */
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
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Surface(
                color = colors.surface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(0.75.dp, colors.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.AddLink, contentDescription = null, tint = XOrange)
                        Spacer(Modifier.width(8.dp))
                        Text("Network Stream", color = XTextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                    Text(
                        text = "Play direct HTTP/HTTPS, HLS (.m3u8), DASH, RTSP, MKV, or MP4 links via LibVLC.",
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
                            focusedLabelColor = XOrange,
                            unfocusedLabelColor = XTextSecondary,
                            cursorColor = XOrange,
                            focusedContainerColor = colors.bg,
                            unfocusedContainerColor = colors.bg
                        )
                    )
                    OutlinedTextField(
                        value = titleInput,
                        onValueChange = { titleInput = it },
                        label = { Text("Title (optional, helps subtitle matching)") },
                        placeholder = { Text("Inception 2010", color = XTextMuted) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = XOrange,
                            unfocusedBorderColor = colors.border,
                            focusedTextColor = XTextPrimary,
                            unfocusedTextColor = XTextPrimary,
                            focusedLabelColor = XOrange,
                            unfocusedLabelColor = XTextSecondary,
                            cursorColor = XOrange,
                            focusedContainerColor = colors.bg,
                            unfocusedContainerColor = colors.bg
                        )
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                if (urlInput.isNotBlank()) {
                                    onPlayStream(urlInput.trim(), titleInput.trim())
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = XOrange),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Stream", fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(onClick = onPickSingleVideo, shape = RoundedCornerShape(10.dp)) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = XOrange)
                            Spacer(Modifier.width(6.dp))
                            Text("File", color = XTextPrimary)
                        }
                    }
                }
            }
        }

        if (streams.isNotEmpty()) {
            item {
                Text("Recent Streams", color = XTextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            items(streams, key = { it.url }) { stream ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surface)
                        .border(0.75.dp, colors.border, RoundedCornerShape(12.dp))
                        .clickable { onPlayStream(stream.url, stream.title) }
                        .padding(12.dp),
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
            Icon(Icons.Default.VideoFile, contentDescription = null, tint = XOrange, modifier = Modifier.size(34.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text("Access Your Videos", color = XTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Allow video access so XPlayer VLC automatically detects newly downloaded movies and matches local subtitles.",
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
            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = XOrange)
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
        Text("No videos found", color = XTextPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text("Downloaded videos will appear here automatically.", color = XTextSecondary, fontSize = 13.sp)
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onRefresh, colors = ButtonDefaults.buttonColors(containerColor = XOrange), shape = RoundedCornerShape(10.dp)) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Rescan")
            }
            OutlinedButton(onClick = onPickSingleVideo, shape = RoundedCornerShape(10.dp)) {
                Text("Open File", color = XTextPrimary)
            }
        }
    }
}
