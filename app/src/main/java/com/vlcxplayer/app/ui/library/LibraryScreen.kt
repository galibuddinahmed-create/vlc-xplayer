package com.vlcxplayer.app.ui.library

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.CachePolicy
import com.vlcxplayer.app.data.local.AppSettings
import com.vlcxplayer.app.data.local.LibraryTab
import com.vlcxplayer.app.data.local.PlaybackStateEntity
import com.vlcxplayer.app.data.local.SortOrder
import com.vlcxplayer.app.data.local.StreamHistoryEntity
import com.vlcxplayer.app.data.local.VaultVideoEntity
import com.vlcxplayer.app.data.media.Formatters
import com.vlcxplayer.app.data.media.StreamAddress
import com.vlcxplayer.app.data.media.VideoThumbRequest
import com.vlcxplayer.app.data.media.VideoFolder
import com.vlcxplayer.app.data.media.VideoItem
import com.vlcxplayer.app.data.media.VideoRowUiModel
import com.vlcxplayer.app.ui.theme.LocalXColors
import com.vlcxplayer.app.ui.theme.XBadgeBg
import com.vlcxplayer.app.ui.theme.SecondaryAccent
import com.vlcxplayer.app.ui.theme.XGlassBorder
import com.vlcxplayer.app.ui.theme.XGlassPill
import com.vlcxplayer.app.ui.theme.XGreenSuccess
import com.vlcxplayer.app.ui.theme.AccentFill
import com.vlcxplayer.app.ui.theme.AccentText
import com.vlcxplayer.app.ui.theme.AccentTint
import com.vlcxplayer.app.ui.theme.XRedDanger
import com.vlcxplayer.app.ui.theme.XTextMuted
import com.vlcxplayer.app.ui.theme.XTextPrimary
import com.vlcxplayer.app.ui.theme.XTextSecondary

private val CardShape = RoundedCornerShape(8.dp)
private val ThumbShape = RoundedCornerShape(5.dp)
private val BadgeShape = RoundedCornerShape(3.dp)
private val ChipShape = RoundedCornerShape(6.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    state: LibraryUiState,
    hasStoragePermission: Boolean,
    hasPartialMediaAccess: Boolean,
    onRequestPermission: () -> Unit,
    onOpenPermissionSettings: () -> Unit,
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
    onUndoWatchHistoryHide: () -> Unit,
    onToggleVideoSelect: (Long) -> Unit,
    onSelectAllVideos: () -> Unit,
    onClearSelection: () -> Unit,
    onShareSingle: (VideoItem) -> Unit,
    onShareSelected: () -> Unit,
    onDeleteSingle: (VideoItem) -> Unit,
    onDeleteSelected: () -> Unit,
    onEncryptSingle: (VideoItem) -> Unit,
    onEncryptSelected: () -> Unit,
    onSetupVaultPin: (String, (Boolean) -> Unit) -> Unit,
    onDismissPinSetupModal: () -> Unit,
    onUnlockVault: (String, (Boolean) -> Unit) -> Unit,
    onLockVault: () -> Unit,
    onChangeVaultPin: (String, String, String, (Boolean) -> Unit) -> Unit,
    onToggleVaultSelect: (String) -> Unit,
    onSelectAllVault: (Set<String>) -> Unit,
    onPlayVaultVideo: (VaultVideoEntity) -> Unit,
    onRestoreVault: (List<VaultVideoEntity>) -> Unit,
    onAcknowledgeImportResult: (String) -> Unit,
    onCancelVaultImport: () -> Unit,
    onDeleteVaultSingle: (VaultVideoEntity) -> Unit,
    onDeleteVaultSelected: () -> Unit,
    onLoadVaultThumb: suspend (VaultVideoEntity) -> Bitmap?,
    onLoadVaultFullPhoto: suspend (VaultVideoEntity) -> Bitmap?,
    onImportToVault: () -> Unit,
    onPlayStream: (url: String, title: String, remember: Boolean) -> Unit,
    onDeleteStream: (String) -> Unit,
    onSaveSettings: (AppSettings, (Boolean) -> Unit) -> Unit
) {
    val colors = LocalXColors.current
    var sortMenuOpen by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var historyExpanded by remember { mutableStateOf(false) }
    var confirmBulkVaultDelete by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var confirmExport by remember(state.isVaultUnlocked) { mutableStateOf<List<VaultVideoEntity>>(emptyList()) }
    var awaitingExportPermission by remember(state.isVaultUnlocked) { mutableStateOf<List<VaultVideoEntity>>(emptyList()) }
    var exportPermissionError by remember { mutableStateOf<String?>(null) }
    val exportPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val approved = awaitingExportPermission
        awaitingExportPermission = emptyList()
        if (granted && state.isVaultUnlocked && approved.isNotEmpty()) onRestoreVault(approved)
        else exportPermissionError = if (granted) {
            "Nothing was exported. Unlock Vault and confirm the export again."
        } else {
            "Nothing was exported. Gallery write permission is required on this Android version."
        }
    }

    val inPublicSelection = state.selectedVideoIds.isNotEmpty()
    var vaultFilter by remember(state.isVaultUnlocked) { mutableStateOf(VaultFilter.ALL) }
    val inVaultSelection = state.selectedVaultIds.isNotEmpty()
    var voluntaryVaultRecovery by remember(state.activeTab, state.isVaultUnlocked) { mutableStateOf(false) }
    val folderPlaylist = remember(state.selectedFolder?.videos) {
        naturalPlaylist(state.selectedFolder?.videos.orEmpty().map { it.video })
    }
    val searching = state.isSearchActive && state.searchQuery.isNotBlank()
    val playbackQueue = remember(state.videos, searching, state.selectedFolder?.bucketId, folderPlaylist) {
        if (state.selectedFolder != null && !searching) folderPlaylist else state.videos.map { it.video }
    }
    val queueScope = when {
        searching && state.selectedFolder != null -> "Search results in this folder"
        searching -> "Search results"
        state.selectedFolder != null -> "This folder · episode order"
        else -> "All videos · current sort"
    }

    BackHandler(enabled = inPublicSelection || inVaultSelection || state.selectedFolder != null || state.isSearchActive) {
        when {
            inPublicSelection || inVaultSelection -> onClearSelection()
            state.isSearchActive -> onToggleSearch(false)
            state.selectedFolder != null -> onCloseFolder()
        }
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
            // Contextual Multi-Select Header OR Normal Velo Editorial Header
            when {
                inPublicSelection -> SelectionHeader(
                    count = state.selectedVideoIds.size,
                    onCancel = onClearSelection,
                    onSelectAll = onSelectAllVideos
                )
                inVaultSelection -> SelectionHeader(
                    count = state.selectedVaultIds.size,
                    onCancel = onClearSelection,
                    onSelectAll = {
                        onSelectAllVault(state.vaultVideos.filter(vaultFilter::includes).map { it.id }.toSet())
                    }
                )
                else -> VeloHeader(
                    state = state,
                    sortMenuOpen = sortMenuOpen,
                    onSortMenuChange = { sortMenuOpen = it },
                    onCloseFolder = onCloseFolder,
                    onPlayFolder = if (folderPlaylist.isEmpty()) null else {
                        { onPlayVideo(folderPlaylist.first(), folderPlaylist) }
                    },
                    onToggleSearch = onToggleSearch,
                    onSearchQueryChange = onSearchQueryChange,
                    onToggleGridView = onToggleGridView,
                    onSelectSortOrder = onSelectSortOrder,
                    onOpenSettings = { settingsOpen = true }
                )
            }

            if (state.usingSeparatePublicStorage && state.activeTab != LibraryTab.VAULT) {
                Text("Some saved settings or history could not be read. They were kept; new activity can use separate storage.",
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    color = XTextSecondary, fontSize = 12.sp)
            }

            if (hasPartialMediaAccess && state.activeTab in setOf(LibraryTab.FOLDERS, LibraryTab.ALL_VIDEOS)) {
                PartialMediaBanner(onRequestPermission, onOpenPermissionSettings)
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                when {
                    state.activeTab == LibraryTab.VAULT -> {
                        if (state.vaultRecoveryRequired || voluntaryVaultRecovery) {
                            SameDeviceVaultRecovery(required = state.vaultRecoveryRequired, onBack = { voluntaryVaultRecovery = false })
                        } else if (!state.isVaultPinConfigured) {
                            VaultPinPadScreen(
                                isSetupMode = true,
                                onSetupPin = onSetupVaultPin,
                                onUnlockPin = onUnlockVault,
                                onStartSameDeviceRecovery = { voluntaryVaultRecovery = true }
                            )
                        } else if (!state.isVaultUnlocked) {
                            VaultPinPadScreen(
                                isSetupMode = false,
                                onSetupPin = onSetupVaultPin,
                                onUnlockPin = onUnlockVault
                            )
                        } else {
                            VaultUnlockedGallery(
                                activeFilter = vaultFilter,
                                onFilter = { next ->
                                    if (next != vaultFilter) onClearSelection()
                                    vaultFilter = next
                                },
                                items = state.vaultVideos,
                                selectedIds = state.selectedVaultIds,
                                onToggleSelect = onToggleVaultSelect,
                                onPlayVaultVideo = onPlayVaultVideo,
                                onRestoreSingle = { confirmExport = listOf(it) },
                                onDeleteSingle = onDeleteVaultSingle,
                                onLoadThumb = onLoadVaultThumb,
                                onLoadFullPhoto = onLoadVaultFullPhoto,
                                onLockNow = onLockVault,
                                onImportPhotosOrVideos = onImportToVault,
                                onChangePin = onChangeVaultPin
                            )
                        }
                    }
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
                            onOpenSettings = onOpenPermissionSettings,
                            onPickSingleVideo = onPickSingleVideo
                        )
                    }
                    state.isInitialLoading -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = AccentText, strokeWidth = 2.5.dp)
                        }
                    }
                    else -> {
                        PullToRefreshBox(
                            isRefreshing = state.isRefreshing,
                            onRefresh = onRefresh,
                            modifier = Modifier.fillMaxSize()
                        ) {
                            when {
                                state.isSearchFiltering -> {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(color = AccentText, strokeWidth = 2.dp)
                                    }
                                }
                                searching && state.videos.isEmpty() -> {
                                    EmptySearchView(state.searchQuery, state.selectedFolder?.name) { onSearchQueryChange("") }
                                }
                                searching || state.selectedFolder != null || state.activeTab != LibraryTab.FOLDERS -> {
                                    if (state.videos.isEmpty() && state.selectedFolder == null) {
                                        EmptyLibraryView(onRefresh = onRefresh, onPickSingleVideo = onPickSingleVideo)
                                    } else {
                                        Column(Modifier.fillMaxSize()) {
                                            Text("Playback queue: $queueScope (${playbackQueue.size})",
                                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 5.dp),
                                                color = XTextSecondary, fontSize = 12.sp)
                                            VideoCollectionView(
                                                rows = state.videos,
                                                isGrid = state.settings.isGridView,
                                                selectedIds = state.selectedVideoIds,
                                                onToggleSelect = onToggleVideoSelect,
                                                onVideoClick = { video -> onPlayVideo(video, playbackQueue.ifEmpty { listOf(video) }) },
                                                onShareSingle = onShareSingle,
                                                onEncryptSingle = onEncryptSingle,
                                                onDeleteSingle = onDeleteSingle
                                            )
                                        }
                                    }
                                }
                                else -> {
                                    if (state.folders.isEmpty() && state.recentlyWatched.isEmpty() &&
                                        state.continueWatching.isEmpty()
                                    ) {
                                        EmptyLibraryView(onRefresh = onRefresh, onPickSingleVideo = onPickSingleVideo)
                                    } else {
                                        FolderCollectionView(
                                            folders = state.folders,
                                            isGrid = state.settings.isGridView,
                                            recentlyWatched = state.recentlyWatched,
                                            continueWatching = state.continueWatching,
                                            thumbnailRevisions = remember(state.folders) {
                                                state.folders.flatMap { it.videos }.associate {
                                                    it.video.uri.toString() to it.video.thumbnailRevision
                                                }
                                            },
                                            historyExpanded = historyExpanded,
                                            onToggleHistoryExpanded = { historyExpanded = !historyExpanded },
                                            onResumeWatched = onResumeWatched,
                                            onRemoveHistoryItem = onRemoveHistoryItem,
                                            onFolderClick = onOpenFolder
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Live Banner Toast Pill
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
                                .clip(ChipShape)
                                .background(colors.surfaceElevated)
                                .border(0.75.dp, SecondaryAccent.copy(alpha = 0.5f), ChipShape)
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(SecondaryAccent)
                            )
                            Text(banner, color = XTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }

        if (state.canUndoWatchHistoryHide && state.activeTab == LibraryTab.FOLDERS) {
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, bottom = 84.dp),
                shape = CardShape,
                color = colors.surfaceElevated,
                border = BorderStroke(0.75.dp, colors.border)
            ) {
                Row(Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Hidden from watch history", color = XTextPrimary, fontSize = 13.sp)
                    TextButton(onClick = onUndoWatchHistoryHide) { Text("Undo", color = AccentText) }
                }
            }
        }

        // Bottom Floating Bar: Contextual Bulk Action Pill OR Normal Navigation Dock
        when {
            inPublicSelection -> {
                BulkActionDock(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 16.dp),
                    actions = listOf(
                        BulkActionSpec(Icons.Default.Share, "Share", XTextPrimary, onShareSelected),
                        BulkActionSpec(Icons.Default.Lock, "Copy to Vault", SecondaryAccent, onEncryptSelected),
                        BulkActionSpec(Icons.Default.Delete, "Delete", XRedDanger, onDeleteSelected)
                    )
                )
            }
            inVaultSelection -> {
                BulkActionDock(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 16.dp),
                    actions = listOf(
                        BulkActionSpec(Icons.Default.LockOpen, "Unhide", XGreenSuccess, {
                            confirmExport = state.vaultVideos.filter { it.id in state.selectedVaultIds }
                        }),
                        BulkActionSpec(Icons.Default.DeleteForever, "Delete", XRedDanger) { confirmBulkVaultDelete = true }
                    )
                )
            }
            else -> {
                FloatingVeloDock(
                    activeTab = state.activeTab,
                    onSelectTab = onSelectTab,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 16.dp)
                )
            }
        }
    }

    if (state.isVaultUnlocked && confirmExport.isNotEmpty()) {
        val approved = confirmExport
        val destinations = if (Build.VERSION.SDK_INT < 29) {
            "your phone’s Gallery"
        } else {
            listOfNotNull("Pictures/Velo Restored".takeIf { approved.any { it.isImage } },
                "Movies/Velo Restored".takeIf { approved.any { !it.isImage } }).joinToString(" and ")
        }
        AlertDialog(
            onDismissRequest = { confirmExport = emptyList() },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            containerColor = colors.surface,
            title = { Text("Export to Gallery?", color = XTextPrimary) },
            text = {
                Text("Export ${approved.size} private file(s) to $destinations? They will be visible outside Vault. " +
                    "Encrypted copies move to Vault trash only after export is verified.", color = XTextSecondary)
            },
            confirmButton = {
                Button(onClick = {
                    confirmExport = emptyList()
                    if (Build.VERSION.SDK_INT < 29 && ContextCompat.checkSelfPermission(
                            context, Manifest.permission.WRITE_EXTERNAL_STORAGE
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        awaitingExportPermission = approved
                        exportPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    } else {
                        onRestoreVault(approved)
                    }
                }) { Text("Export to Gallery") }
            },
            dismissButton = { TextButton(onClick = { confirmExport = emptyList() }) { Text("Cancel") } }
        )
    }
    exportPermissionError?.let { error ->
        AlertDialog(
            onDismissRequest = { exportPermissionError = null },
            title = { Text("Gallery export not started") },
            text = { Text(error) },
            confirmButton = { TextButton(onClick = { exportPermissionError = null }) { Text("Done") } }
        )
    }
    state.importNotice?.takeIf {
        state.vaultBusyMessage == null && !state.showPinSetupModal && exportPermissionError == null && !settingsOpen
    }?.let { notice ->
        AlertDialog(
            onDismissRequest = { onAcknowledgeImportResult(notice.id) },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            containerColor = colors.surface,
            title = { Text("Vault file operation", color = XTextPrimary) },
            text = { Text(notice.message, color = XTextSecondary) },
            confirmButton = { TextButton(onClick = { onAcknowledgeImportResult(notice.id) }) { Text("Done") } }
        )
    }

    // Encryption / Decryption Progress Modal
    state.vaultBusyMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = {},
            containerColor = colors.surface,
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false,
                securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text("Velo Vault", color = XTextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    CircularProgressIndicator(color = AccentText, strokeWidth = 2.5.dp, modifier = Modifier.size(24.dp))
                    Text(msg, color = XTextSecondary, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            },
            confirmButton = {
                if (msg.startsWith("Copying") || msg.startsWith("Verifying backup for")) {
                    TextButton(onClick = onCancelVaultImport) { Text("Cancel this batch") }
                }
            }
        )
    }

    // First-time Vault PIN Setup Modal (triggered if encrypting before setting a PIN)
    if (state.showPinSetupModal) {
        VaultPinSetupDialog(
            onDismiss = onDismissPinSetupModal,
            onSetupPin = onSetupVaultPin
        )
    }

    // Confirm Permanent Bulk Delete inside Vault
    if (confirmBulkVaultDelete) {
        AlertDialog(
            onDismissRequest = { confirmBulkVaultDelete = false },
            containerColor = colors.surface,
            title = { Text("Move ${state.selectedVaultIds.size} items to trash?", color = XTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Items stay encrypted in Vault trash until you restore or erase them. Backups are kept.",
                    color = XTextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmBulkVaultDelete = false
                        onDeleteVaultSelected()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = XRedDanger)
                ) {
                    Text("Move to trash", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmBulkVaultDelete = false }) {
                    Text("Cancel", color = XTextSecondary)
                }
            }
        )
    }

    if (settingsOpen) {
        SettingsDialog(
            settings = state.settings,
            onPickSubtitleFolder = onPickSubtitleFolder,
            onDismiss = { settingsOpen = false },
            onSave = onSaveSettings
        )
    }
}

private data class BulkActionSpec(
    val icon: ImageVector,
    val label: String,
    val tint: Color,
    val onClick: () -> Unit
)

@Composable
private fun SelectionHeader(
    count: Int,
    onCancel: () -> Unit,
    onSelectAll: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            HeaderIconPill(onClick = onCancel) {
                Icon(Icons.Default.Close, contentDescription = "Cancel Selection", tint = XTextPrimary, modifier = Modifier.size(19.dp))
            }
            Text(
                text = "$count selected",
                color = XTextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
        }
        HeaderIconPill(onClick = onSelectAll) {
            Icon(Icons.Default.DoneAll, contentDescription = "Select All", tint = AccentText, modifier = Modifier.size(19.dp))
        }
    }
}

@Composable
private fun BulkActionDock(
    actions: List<BulkActionSpec>,
    modifier: Modifier = Modifier
) {
    val colors = LocalXColors.current
    Surface(
        modifier = modifier,
        shape = ChipShape,
        color = colors.surfaceElevated.copy(alpha = 0.96f),
        border = BorderStroke(0.75.dp, XGlassBorder),
        shadowElevation = 14.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            actions.forEach { act ->
                Row(
                    modifier = Modifier
                        .clip(ChipShape)
                        .clickable(onClick = act.onClick)
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(act.icon, contentDescription = act.label, tint = act.tint, modifier = Modifier.size(18.dp))
                    Text(act.label, color = act.tint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun VeloHeader(
    state: LibraryUiState,
    sortMenuOpen: Boolean,
    onSortMenuChange: (Boolean) -> Unit,
    onCloseFolder: () -> Unit,
    onPlayFolder: (() -> Unit)?,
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
                placeholder = {
                    Text(state.selectedFolder?.let { "Search in ${it.name}" } ?: "Search your videos",
                        color = XTextMuted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                singleLine = true,
                modifier = Modifier.weight(1f),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AccentFill,
                    unfocusedBorderColor = colors.border,
                    focusedTextColor = XTextPrimary,
                    unfocusedTextColor = XTextPrimary,
                    cursorColor = AccentText,
                    focusedContainerColor = colors.surface,
                    unfocusedContainerColor = colors.surface
                ),
                shape = ChipShape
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
            if (onPlayFolder != null) {
                HeaderIconPill(onClick = onPlayFolder) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Play all in episode order",
                        tint = AccentText, modifier = Modifier.size(21.dp))
                }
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
                        .background(AccentFill)
                )
            }

            if (state.activeTab == LibraryTab.FOLDERS || state.activeTab == LibraryTab.ALL_VIDEOS) {
                HeaderIconPill(onClick = { onToggleSearch(true) }) {
                    Icon(Icons.Default.Search, contentDescription = "Search", tint = XTextPrimary, modifier = Modifier.size(18.dp))
                }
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
                                        color = if (order == state.settings.sortOrder) AccentText else XTextPrimary,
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
        shape = ChipShape,
        color = colors.surfaceElevated.copy(alpha = 0.95f),
        border = BorderStroke(0.75.dp, XGlassBorder),
        shadowElevation = 12.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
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
                icon = Icons.Default.Lock,
                label = "Vault",
                selected = activeTab == LibraryTab.VAULT,
                onClick = { onSelectTab(LibraryTab.VAULT) }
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
            .clip(ChipShape)
            .background(if (selected) AccentFill else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = if (selected) 14.dp else 13.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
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

@Composable
private fun FolderCollectionView(
    folders: List<VideoFolder>,
    isGrid: Boolean,
    recentlyWatched: List<PlaybackStateEntity>,
    continueWatching: List<PlaybackStateEntity>,
    thumbnailRevisions: Map<String, String?>,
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
            if (continueWatching.isNotEmpty() || recentlyWatched.isNotEmpty()) {
                item(key = "continue_watching_section", contentType = "continue") {
                    ExpandableContinueWatchingSection(
                        recentlyWatched = recentlyWatched,
                        resumable = continueWatching,
                    thumbnailRevisions = thumbnailRevisions,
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
                                FastThumbImage(uri = folder.coverUri, contentDescription = folder.name, revision = folder.coverRevision)
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(0x45000000))
                            )
                            Icon(
                                imageVector = Icons.Default.Folder,
                                contentDescription = null,
                                tint = AccentText,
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
                                            .background(AccentText)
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
        if (continueWatching.isNotEmpty() || recentlyWatched.isNotEmpty()) {
            item(key = "continue_watching_section", span = { GridItemSpan(2) }, contentType = "continue") {
                ExpandableContinueWatchingSection(
                    recentlyWatched = recentlyWatched,
                    resumable = continueWatching,
                    thumbnailRevisions = thumbnailRevisions,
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
                        FastThumbImage(uri = folder.coverUri, contentDescription = folder.name, revision = folder.coverRevision)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color(0x18000000), Color(0x55000000), Color(0xEC000000))
                                )
                            )
                    )
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .background(XGlassPill, ChipShape)
                            .border(0.5.dp, XGlassBorder, ChipShape)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (folder.unwatchedCount > 0) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(AccentText)
                            )
                        }
                        Text(
                            text = "${folder.videoCount}",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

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
    resumable: List<PlaybackStateEntity>,
    thumbnailRevisions: Map<String, String?>,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onResumeWatched: (PlaybackStateEntity) -> Unit,
    onRemoveHistoryItem: (String) -> Unit
) {
    val colors = LocalXColors.current
    val latest = resumable.firstOrNull()
    val visibleResume = resumable.mapTo(HashSet()) { it.uriString }
    val previousItems = recentlyWatched.filterNot { it.uriString in visibleResume }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (latest != null) "CONTINUE WATCHING" else "WATCH HISTORY",
                color = XTextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp
            )
            if (previousItems.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .clip(ChipShape)
                        .background(colors.surface)
                        .border(0.75.dp, colors.border, ChipShape)
                        .clickable(onClick = onToggleExpanded)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.History,
                        contentDescription = null,
                        tint = AccentText,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = if (expanded) "Collapse" else "History (${previousItems.size})",
                        color = AccentText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (expanded) "Collapse History" else "Expand History",
                        tint = AccentText,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }

        if (latest != null) {
            val heroProgress = if (latest.durationMs > 0) {
                (latest.positionMs.toFloat() / latest.durationMs.toFloat()).coerceIn(0f, 1f)
            } else 0f
            val heroUri = remember(latest.uriString) { Uri.parse(latest.uriString) }
            val heroTitle = historyTitle(latest)

            Surface(
                onClick = { onResumeWatched(latest) },
                color = colors.surface,
                shape = CardShape,
                border = BorderStroke(0.75.dp, AccentFill.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(148.dp)
                ) {
                    if (heroUri.scheme == "content" || heroUri.scheme == "file") {
                        FastThumbImage(uri = heroUri, contentDescription = heroTitle,
                            revision = thumbnailRevisions[latest.uriString], large = true)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color(0x22000000), Color(0x66000000), Color(0xEE000000))
                                )
                            )
                    )

                    if (latest.externalSubtitlePath?.takeUnless { it == "track:-1" } != null) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(10.dp)
                                .background(XGlassPill, ChipShape)
                                .border(0.5.dp, XGlassBorder, ChipShape)
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Default.ClosedCaption, contentDescription = null, tint = SecondaryAccent, modifier = Modifier.size(13.dp))
                            Text("CC", color = SecondaryAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    IconButton(
                        onClick = { onRemoveHistoryItem(latest.uriString) },
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
                            .background(Color(0x99000000), CircleShape)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Hide from watch history", tint = Color.White)
                    }

                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = heroTitle,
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
                                .background(AccentFill),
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
        }

        resumable.drop(1).forEach { item ->
            PreviouslyWatchedRow(item = item, revision = thumbnailRevisions[item.uriString],
                onClick = { onResumeWatched(item) }, onRemove = { onRemoveHistoryItem(item.uriString) })
        }

        AnimatedVisibility(
            visible = expanded && previousItems.isNotEmpty(),
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                previousItems.forEach { item ->
                    PreviouslyWatchedRow(
                        item = item,
                        revision = thumbnailRevisions[item.uriString],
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
    revision: String?,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    val colors = LocalXColors.current
    val progress = if (item.completed) 1f else if (item.durationMs > 0) {
        (item.positionMs.toFloat() / item.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val thumbUri = remember(item.uriString) { Uri.parse(item.uriString) }

    Surface(
        onClick = onClick,
        color = colors.surface,
        shape = RoundedCornerShape(8.dp),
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
                    .clip(RoundedCornerShape(5.dp))
                    .background(colors.surfaceElevated)
            ) {
                if (thumbUri.scheme == "content" || thumbUri.scheme == "file") {
                    FastThumbImage(uri = thumbUri, contentDescription = historyTitle(item), revision = revision)
                }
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
                    text = historyTitle(item),
                    color = XTextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = if (item.completed) "Completed" else
                        "${Formatters.formatDuration(item.positionMs)} / ${Formatters.formatDuration(item.durationMs)}",
                    color = XTextSecondary,
                    fontSize = 11.sp
                )
            }
            IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Hide from watch history", tint = XTextMuted, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun VideoCollectionView(
    rows: List<VideoRowUiModel>,
    isGrid: Boolean,
    selectedIds: Set<Long>,
    onToggleSelect: (Long) -> Unit,
    onVideoClick: (VideoItem) -> Unit,
    onShareSingle: (VideoItem) -> Unit,
    onEncryptSingle: (VideoItem) -> Unit,
    onDeleteSingle: (VideoItem) -> Unit
) {
    val inSelectionMode = selectedIds.isNotEmpty()
    if (isGrid) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(rows, key = { it.video.id }, contentType = { "video_grid" }) { row ->
                val isSelected = row.video.id in selectedIds
                VideoGridCard(
                    row = row,
                    isSelected = isSelected,
                    inSelectionMode = inSelectionMode,
                    onClick = {
                        if (inSelectionMode) onToggleSelect(row.video.id) else onVideoClick(row.video)
                    },
                    onLongClick = { onToggleSelect(row.video.id) },
                    onShare = { onShareSingle(row.video) },
                    onEncrypt = { onEncryptSingle(row.video) },
                    onDelete = { onDeleteSingle(row.video) }
                )
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(rows, key = { it.video.id }, contentType = { "video_list" }) { row ->
                val isSelected = row.video.id in selectedIds
                VideoListCard(
                    row = row,
                    isSelected = isSelected,
                    inSelectionMode = inSelectionMode,
                    onClick = {
                        if (inSelectionMode) onToggleSelect(row.video.id) else onVideoClick(row.video)
                    },
                    onLongClick = { onToggleSelect(row.video.id) },
                    onShare = { onShareSingle(row.video) },
                    onEncrypt = { onEncryptSingle(row.video) },
                    onDelete = { onDeleteSingle(row.video) }
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VideoListCard(
    row: VideoRowUiModel,
    isSelected: Boolean,
    inSelectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onShare: () -> Unit,
    onEncrypt: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = LocalXColors.current
    val cardBorder = remember(colors.border) { BorderStroke(0.75.dp, colors.border) }
    var menuOpen by remember { mutableStateOf(false) }

    Surface(
        color = if (isSelected) AccentTint else colors.surface,
        shape = CardShape,
        border = if (isSelected) BorderStroke(1.2.dp, AccentFill) else cardBorder,
        modifier = Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            VideoThumbnailBox(
                row = row,
                isSelected = isSelected,
                modifier = Modifier
                    .width(124.dp)
                    .height(72.dp)
            )
            Spacer(Modifier.width(12.dp))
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
                            color = AccentText,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            if (!inSelectionMode) {
                Box {
                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Video options", tint = XTextSecondary, modifier = Modifier.size(18.dp))
                    }
                    VideoOverflowMenu(
                        expanded = menuOpen,
                        onDismiss = { menuOpen = false },
                        onShare = { menuOpen = false; onShare() },
                        onEncrypt = { menuOpen = false; onEncrypt() },
                        onSelect = { menuOpen = false; onLongClick() },
                        onDelete = { menuOpen = false; onDelete() }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VideoGridCard(
    row: VideoRowUiModel,
    isSelected: Boolean,
    inSelectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onShare: () -> Unit,
    onEncrypt: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = LocalXColors.current
    val cardBorder = remember(colors.border) { BorderStroke(0.75.dp, colors.border) }
    var menuOpen by remember { mutableStateOf(false) }

    Surface(
        color = if (isSelected) AccentTint else colors.surface,
        shape = CardShape,
        border = if (isSelected) BorderStroke(1.2.dp, AccentFill) else cardBorder,
        modifier = Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Column {
            VideoThumbnailBox(
                row = row,
                isSelected = isSelected,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 10f)
            )
            Row(
                modifier = Modifier.padding(start = 10.dp, top = 8.dp, bottom = 10.dp, end = 2.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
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
                if (!inSelectionMode) {
                    Box {
                        IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Options", tint = XTextSecondary, modifier = Modifier.size(16.dp))
                        }
                        VideoOverflowMenu(
                            expanded = menuOpen,
                            onDismiss = { menuOpen = false },
                            onShare = { menuOpen = false; onShare() },
                            onEncrypt = { menuOpen = false; onEncrypt() },
                            onSelect = { menuOpen = false; onLongClick() },
                            onDelete = { menuOpen = false; onDelete() }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoOverflowMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onEncrypt: () -> Unit,
    onSelect: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = LocalXColors.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.background(colors.surfaceElevated)
    ) {
        DropdownMenuItem(
            text = { Text("Share", color = XTextPrimary) },
            leadingIcon = { Icon(Icons.Default.Share, null, tint = XTextPrimary, modifier = Modifier.size(18.dp)) },
            onClick = onShare
        )
        DropdownMenuItem(
            text = { Text("Copy to Vault", color = SecondaryAccent) },
            leadingIcon = { Icon(Icons.Default.Lock, null, tint = SecondaryAccent, modifier = Modifier.size(18.dp)) },
            onClick = onEncrypt
        )
        DropdownMenuItem(
            text = { Text("Select Multiple", color = XTextSecondary) },
            leadingIcon = { Icon(Icons.Default.CheckCircle, null, tint = XTextSecondary, modifier = Modifier.size(18.dp)) },
            onClick = onSelect
        )
        DropdownMenuItem(
            text = { Text("Delete", color = XRedDanger) },
            leadingIcon = { Icon(Icons.Default.Delete, null, tint = XRedDanger, modifier = Modifier.size(18.dp)) },
            onClick = onDelete
        )
    }
}

@Composable
private fun VideoThumbnailBox(
    row: VideoRowUiModel,
    isSelected: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = LocalXColors.current
    Box(
        modifier = modifier
            .clip(ThumbShape)
            .background(colors.surfaceElevated)
    ) {
        FastThumbImage(uri = row.video.uri, contentDescription = row.video.title, revision = row.video.thumbnailRevision)

        row.resolutionBadge?.let { badge ->
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(5.dp)
                    .background(if (badge == "4K") AccentFill else XBadgeBg, BadgeShape)
                    .padding(horizontal = 5.dp, vertical = 1.5.dp)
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
                    .padding(horizontal = 5.dp, vertical = 1.5.dp)
            ) {
                Text("SRT", color = SecondaryAccent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(5.dp)
                .background(XBadgeBg, BadgeShape)
                .padding(horizontal = 6.dp, vertical = 1.5.dp)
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
        if (isSelected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(AccentFill.copy(alpha = 0.35f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.CheckCircle, contentDescription = "Selected", tint = Color.White, modifier = Modifier.size(28.dp))
            }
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
                .background(AccentFill)
        )
    }
}

@Composable
private fun FastThumbImage(uri: Uri, contentDescription: String, revision: String? = null, large: Boolean = false) {
    val context = LocalContext.current
    val request = remember(context, uri, revision, large) {
        ImageRequest.Builder(context)
            .data(VideoThumbRequest(uri, revision))
            .apply {
                if (revision == null) memoryCachePolicy(CachePolicy.DISABLED)
                else memoryCacheKey("$uri\n$revision\n$large")
            }
            .size(if (large) 640 else 320, if (large) 360 else 192)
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

private fun historyTitle(item: PlaybackStateEntity): String =
    if (Uri.parse(item.uriString).scheme in setOf("content", "file", null)) item.title
    else StreamAddress.redactedLabel(item.uriString)

@Composable
private fun NetworkStreamTab(
    streams: List<StreamHistoryEntity>,
    onPlayStream: (String, String, Boolean) -> Unit,
    onDeleteStream: (String) -> Unit,
    onPickSingleVideo: () -> Unit
) {
    val colors = LocalXColors.current
    var urlInput by remember { mutableStateOf("") }
    var titleInput by remember { mutableStateOf("") }
    var rememberStream by remember { mutableStateOf(false) }
    var invalidInput by remember { mutableStateOf(false) }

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
                        Icon(Icons.Default.AddLink, contentDescription = null, tint = AccentText)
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
                        onValueChange = { urlInput = it; invalidInput = false },
                        isError = invalidInput,
                        supportingText = if (invalidInput) {
                            { Text("Enter a valid HTTP, HTTPS or RTSP URL with a host.") }
                        } else null,
                        label = { Text("Stream URL") },
                        placeholder = { Text("https://example.com/video.m3u8", color = XTextMuted) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AccentFill,
                            unfocusedBorderColor = colors.border,
                            focusedTextColor = XTextPrimary,
                            unfocusedTextColor = XTextPrimary,
                            focusedLabelColor = AccentText,
                            unfocusedLabelColor = XTextSecondary,
                            cursorColor = AccentText,
                            focusedContainerColor = colors.bg,
                            unfocusedContainerColor = colors.bg
                        ),
                        shape = RoundedCornerShape(6.dp)
                    )
                    OutlinedTextField(
                        value = titleInput,
                        onValueChange = { titleInput = it },
                        label = { Text("Title (optional, helps subtitle search)") },
                        placeholder = { Text("Inception 2010", color = XTextMuted) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AccentFill,
                            unfocusedBorderColor = colors.border,
                            focusedTextColor = XTextPrimary,
                            unfocusedTextColor = XTextPrimary,
                            focusedLabelColor = AccentText,
                            unfocusedLabelColor = XTextSecondary,
                            cursorColor = AccentText,
                            focusedContainerColor = colors.bg,
                            unfocusedContainerColor = colors.bg
                        ),
                        shape = RoundedCornerShape(6.dp)
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Remember after playback starts", color = XTextPrimary, fontSize = 13.sp)
                            Text("Leave off for private or temporary links.", color = XTextSecondary, fontSize = 11.sp)
                        }
                        Switch(checked = rememberStream, onCheckedChange = { rememberStream = it })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            enabled = urlInput.isNotBlank(),
                            onClick = {
                                val address = StreamAddress.parse(urlInput)
                                invalidInput = address == null
                                if (address != null) {
                                    onPlayStream(address.url, titleInput.trim(), rememberStream)
                                    urlInput = ""
                                    titleInput = ""
                                    rememberStream = false
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Stream", fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(onClick = onPickSingleVideo, shape = RoundedCornerShape(6.dp)) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = AccentText)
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
                    onClick = { onPlayStream(stream.url, StreamAddress.redactedLabel(stream.url), true) },
                    color = colors.surface,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(0.75.dp, colors.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Wifi, contentDescription = null, tint = SecondaryAccent)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(StreamAddress.redactedLabel(stream.url), color = XTextPrimary,
                                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { onDeleteStream(stream.url) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Forget stream and playback history", tint = XTextMuted)
                        }
                    }
                }
            }
        }
    }
}

private fun naturalPlaylist(videos: List<VideoItem>): List<VideoItem> =
    videos.sortedWith { a, b ->
        compareEpisodeNames(a.displayName, b.displayName).takeIf { it != 0 } ?: a.id.compareTo(b.id)
    }

@Composable
private fun PartialMediaBanner(onSelectVideos: () -> Unit, onOpenSettings: () -> Unit) {
    val colors = LocalXColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
        .background(colors.surfaceElevated, CardShape).padding(horizontal = 12.dp, vertical = 7.dp)) {
        Text("Showing only videos you selected", color = XTextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        Text("Choose more or grant full access in Android settings.", color = XTextSecondary, fontSize = 12.sp)
        Row {
            TextButton(onClick = onSelectVideos) { Text("Select videos", color = AccentText) }
            TextButton(onClick = onOpenSettings) { Text("Settings", color = AccentText) }
        }
    }
}

@Composable
private fun EmptySearchView(query: String, folder: String?, onClear: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Text("No matching videos", color = XTextPrimary, fontWeight = FontWeight.Bold)
        val scope = folder?.let { " in $it" }.orEmpty()
        Text("No results for “$query”$scope.", color = XTextSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
        TextButton(onClick = onClear) { Text("Clear search", color = AccentText) }
    }
}

@Composable
private fun PermissionRequiredCard(
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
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
                .background(AccentTint),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.VideoFile, contentDescription = null, tint = AccentText, modifier = Modifier.size(34.dp))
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
            colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Grant Video Permission", color = Color.White, fontWeight = FontWeight.SemiBold)
        }
        TextButton(onClick = onOpenSettings) { Text("Open Android settings", color = AccentText) }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onPickSingleVideo,
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = AccentText)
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
            Button(onClick = onRefresh, colors = ButtonDefaults.buttonColors(containerColor = AccentFill), shape = RoundedCornerShape(6.dp)) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Rescan")
            }
            OutlinedButton(onClick = onPickSingleVideo, shape = RoundedCornerShape(6.dp)) {
                Text("Open File", color = XTextPrimary)
            }
        }
    }
}
