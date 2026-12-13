package com.vlcxplayer.app.ui.library

import android.graphics.Bitmap
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.vlcxplayer.app.data.local.VaultVideoEntity
import com.vlcxplayer.app.data.media.Formatters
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

private const val PIN_LENGTH = 4

enum class VaultFilter(val label: String) {
    ALL("All"),
    PHOTOS("Photos"),
    VIDEOS("Videos");

    fun includes(item: VaultVideoEntity): Boolean = when (this) {
        ALL -> true
        PHOTOS -> item.isImage
        VIDEOS -> !item.isImage
    }
}

@Composable
fun VaultPinPadScreen(
    isSetupMode: Boolean,
    titleOverride: String? = null,
    subtitleOverride: String? = null,
    onSetupPin: (String, (Boolean) -> Unit) -> Unit,
    onUnlockPin: (String, (Boolean) -> Unit) -> Unit,
    onStartSameDeviceRecovery: (() -> Unit)? = null
) {
    val colors = LocalXColors.current
    var entered by remember { mutableStateOf("") }
    var firstPin by remember { mutableStateOf<String?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var recoveryHelp by remember { mutableStateOf(false) }

    val heading = titleOverride ?: when {
        isSetupMode && firstPin == null -> "Create Vault PIN"
        isSetupMode && firstPin != null -> "Confirm Vault PIN"
        else -> "Private Vault"
    }
    val subtext = subtitleOverride ?: when {
        isSetupMode && firstPin == null -> "Choose a 4-digit passcode to protect your AES-256 encrypted photos & videos."
        isSetupMode && firstPin != null -> "Re-enter your 4-digit passcode to confirm."
        else -> "Enter your 4-digit passcode to unlock hidden photos & videos."
    }

    fun submitDigit(d: String) {
        if (busy || entered.length >= PIN_LENGTH) return
        errorMsg = null
        val next = entered + d
        entered = next
        if (next.length == PIN_LENGTH) {
            if (isSetupMode) {
                if (firstPin == null) {
                    firstPin = next
                    entered = ""
                } else if (firstPin == next) {
                    busy = true
                    onSetupPin(next) { ok ->
                        busy = false
                        if (!ok) {
                            errorMsg = "Could not initialize Keystore vault. Try again."
                            firstPin = null
                            entered = ""
                        }
                    }
                } else {
                    errorMsg = "PINs didn't match. Try again."
                    firstPin = null
                    entered = ""
                }
            } else {
                busy = true
                onUnlockPin(next) { ok ->
                    busy = false
                    if (!ok) {
                        errorMsg = "Unlock failed. After 5 attempts, wait 60 seconds."
                        entered = ""
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(62.dp)
                .clip(CircleShape)
                .background(AccentTint)
                .border(0.75.dp, AccentFill.copy(alpha = 0.5f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isSetupMode) Icons.Default.Security else Icons.Default.Lock,
                contentDescription = null,
                tint = AccentText,
                modifier = Modifier.size(28.dp)
            )
        }

        Spacer(Modifier.height(16.dp))
        Text(heading, color = XTextPrimary, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(subtext, color = XTextSecondary, fontSize = 12.sp, textAlign = TextAlign.Center)
        TextButton(enabled = !busy, onClick = { recoveryHelp = true }) {
            Text("New phone / forgot PIN?", color = AccentText)
        }
        Spacer(Modifier.height(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            repeat(PIN_LENGTH) { i ->
                val filled = i < entered.length
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(if (filled) AccentFill else Color.Transparent)
                        .border(1.5.dp, if (filled) AccentText else colors.border, CircleShape)
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        Box(modifier = Modifier.heightIn(min = 20.dp), contentAlignment = Alignment.Center) {
            when {
                busy -> CircularProgressIndicator(color = AccentText, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                errorMsg != null -> Text(errorMsg!!, color = XRedDanger, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                else -> Text("AES-256-CTR • Hardware Keystore", color = XTextMuted, fontSize = 10.sp)
            }
        }

        Spacer(Modifier.height(18.dp))

        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("", "0", "DEL")
        )
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            rows.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    row.forEach { key ->
                        when (key) {
                            "" -> Spacer(Modifier.size(68.dp))
                            "DEL" -> Box(
                                modifier = Modifier
                                    .size(68.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        if (entered.isNotEmpty()) entered = entered.dropLast(1)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Backspace, contentDescription = "Backspace", tint = XTextSecondary)
                            }
                            else -> Box(
                                modifier = Modifier
                                    .size(68.dp)
                                    .clip(CircleShape)
                                    .background(colors.surface)
                                    .border(0.75.dp, colors.border, CircleShape)
                                    .clickable { submitDigit(key) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(key, color = XTextPrimary, fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(72.dp))
    }
    if (recoveryHelp) RecoveryHelpDialog(isSetupMode, onStartSameDeviceRecovery) { recoveryHelp = false }

}

@Composable
private fun RecoveryHelpDialog(setup: Boolean, onStartSameDeviceRecovery: (() -> Unit)?, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (setup) "Restore to a new Vault" else "What a recovery code can do") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("The recovery code opens encrypted backup files. It cannot reset your PIN or unlock the existing Vault.")
                Text(if (setup)
                    "Create a new Vault PIN here. Then open Backup & recovery → Recover from folder and select the folder containing your .velo files. Enter that folder’s recovery code."
                else
                    "If you have the backup folder and its saved code, set up Velo on another device with a new PIN. Then choose Backup & recovery → Recover from folder. Keep this installation and its local data intact.")
                Text("Your storage account gets you to the files; entering the saved recovery code opens them. Velo has no account and cannot reset this code.")
                Text("Do not uninstall Velo or clear its storage to try to recover a forgotten PIN.")
            }
        },
        confirmButton = {
            if (!setup && onStartSameDeviceRecovery != null) {
                TextButton(onClick = { onClose(); onStartSameDeviceRecovery() }) { Text("Recover on this device") }
            } else TextButton(onClick = onClose) { Text("Got it") }
        },
        dismissButton = {
            if (!setup && onStartSameDeviceRecovery != null) TextButton(onClick = onClose) { Text("Not now") }
        }
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VaultUnlockedGallery(
    activeFilter: VaultFilter,
    onFilter: (VaultFilter) -> Unit,
    items: List<VaultVideoEntity>,
    selectedIds: Set<String>,
    onToggleSelect: (String) -> Unit,
    onPlayVaultVideo: (VaultVideoEntity) -> Unit,
    onRestoreSingle: (VaultVideoEntity) -> Unit,
    onDeleteSingle: (VaultVideoEntity) -> Unit,
    onLoadThumb: suspend (VaultVideoEntity) -> Bitmap?,
    onLoadFullPhoto: suspend (VaultVideoEntity) -> Bitmap?,
    onLockNow: () -> Unit,
    onImportPhotosOrVideos: () -> Unit,
    onChangePin: (currentPin: String, newPin: String, confirmedPin: String, onResult: (Boolean) -> Unit) -> Unit
) {
    val colors = LocalXColors.current
    val cardBorder = remember(colors.border) { BorderStroke(0.75.dp, colors.border) }
    val inSelectionMode = selectedIds.isNotEmpty()
    var confirmDeleteItem by remember { mutableStateOf<VaultVideoEntity?>(null) }
    var showChangePinDialog by remember { mutableStateOf(false) }
    var viewingPhotoId by remember { mutableStateOf<String?>(null) }

    val photos = remember(items) { items.filter { it.isImage } }
    val videos = remember(items) { items.filter { !it.isImage } }
    val displayed = remember(items, activeFilter) {
        when (activeFilter) {
            VaultFilter.ALL -> items
            VaultFilter.PHOTOS -> photos
            VaultFilter.VIDEOS -> videos
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Vault Security Status Strip + Actions
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Default.Security, contentDescription = null, tint = SecondaryAccent, modifier = Modifier.size(15.dp))
                Text(
                    text = "AES-256  •  ${items.size} hidden",
                    color = XTextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.surface)
                        .border(0.75.dp, colors.border, RoundedCornerShape(6.dp))
                        .clickable(onClick = onImportPhotosOrVideos)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(Icons.Default.Add, contentDescription = "Import", tint = SecondaryAccent, modifier = Modifier.size(14.dp))
                        Text("Import", color = SecondaryAccent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.surface)
                        .border(0.75.dp, colors.border, RoundedCornerShape(6.dp))
                        .clickable { showChangePinDialog = true }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Icon(Icons.Default.Key, contentDescription = "Change PIN", tint = XTextSecondary, modifier = Modifier.size(14.dp))
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(AccentTint)
                        .border(0.75.dp, AccentFill.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                        .clickable(onClick = onLockNow)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Default.Lock, contentDescription = null, tint = AccentText, modifier = Modifier.size(13.dp))
                        Text("Lock", color = AccentText, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        VaultRecoveryPanel(items)

        // All / Photos / Videos Filter Pills
        if (items.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VaultFilterChip("All (${items.size})", activeFilter == VaultFilter.ALL) { onFilter(VaultFilter.ALL) }
                VaultFilterChip("Photos (${photos.size})", activeFilter == VaultFilter.PHOTOS) { onFilter(VaultFilter.PHOTOS) }
                VaultFilterChip("Videos (${videos.size})", activeFilter == VaultFilter.VIDEOS) { onFilter(VaultFilter.VIDEOS) }
            }
        }

        if (displayed.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(66.dp)
                        .clip(CircleShape)
                        .background(AccentTint),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, tint = AccentText, modifier = Modifier.size(30.dp))
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    text = if (items.isEmpty()) "Your Private Vault is empty" else "No ${activeFilter.label.lowercase()} in Vault",
                    color = XTextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Share pictures or videos from Gallery/Photos to \"Encrypt to Velo Vault\", or tap Import below.",
                    color = XTextSecondary,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = onImportPhotosOrVideos,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import Photos or Videos", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(70.dp))
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 100.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(displayed, key = { it.id }, contentType = { "vault_row" }) { item ->
                    val isSelected = item.id in selectedIds
                    var menuOpen by remember { mutableStateOf(false) }

                    Surface(
                        color = if (isSelected) AccentTint else colors.surface,
                        shape = RoundedCornerShape(8.dp),
                        border = if (isSelected) BorderStroke(1.2.dp, AccentFill) else cardBorder,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .combinedClickable(
                                onClick = {
                                    if (inSelectionMode) onToggleSelect(item.id)
                                    else if (item.isImage) viewingPhotoId = item.id
                                    else onPlayVaultVideo(item)
                                },
                                onLongClick = { onToggleSelect(item.id) }
                            )
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            VaultThumbBox(
                                item = item,
                                isSelected = isSelected,
                                onLoadThumb = onLoadThumb
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.displayName,
                                    color = XTextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    lineHeight = 18.sp
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "${if (item.isImage) "Photo" else "Video"}  •  ${Formatters.formatFileSize(item.sizeBytes)}",
                                    color = SecondaryAccent,
                                    fontSize = 11.sp
                                )
                            }
                            if (!inSelectionMode) {
                                // LibraryScreen confirms every Gallery export.
                                IconButton(
                                    onClick = { onRestoreSingle(item) },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.LockOpen,
                                        contentDescription = "Unhide / Restore to Gallery",
                                        tint = XGreenSuccess,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Box {
                                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Default.MoreVert, contentDescription = "Options", tint = XTextSecondary, modifier = Modifier.size(18.dp))
                                    }
                                    DropdownMenu(
                                        expanded = menuOpen,
                                        onDismissRequest = { menuOpen = false },
                                        modifier = Modifier.background(colors.surfaceElevated)
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text(if (item.isImage) "View Photo" else "Play Video", color = XTextPrimary) },
                                            leadingIcon = {
                                                Icon(
                                                    if (item.isImage) Icons.Default.Image else Icons.Default.PlayArrow,
                                                    null,
                                                    tint = AccentText
                                                )
                                            },
                                            onClick = {
                                                menuOpen = false
                                                if (item.isImage) viewingPhotoId = item.id else onPlayVaultVideo(item)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Unhide (Make Normal)", color = XGreenSuccess) },
                                            leadingIcon = { Icon(Icons.Default.LockOpen, null, tint = XGreenSuccess) },
                                            onClick = {
                                                menuOpen = false
                                                onRestoreSingle(item)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Move to trash", color = XRedDanger) },
                                            leadingIcon = { Icon(Icons.Default.DeleteForever, null, tint = XRedDanger) },
                                            onClick = {
                                                menuOpen = false
                                                confirmDeleteItem = item
                                            }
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

    // Full-Screen Zoomable Encrypted Photo Viewer
    val activePhotoIndex = viewingPhotoId?.let { id -> photos.indexOfFirst { it.id == id } } ?: -1
    if (activePhotoIndex in photos.indices) {
        VaultPhotoViewerDialog(
            photos = photos,
            currentIndex = activePhotoIndex,
            onNavigate = { newIdx -> viewingPhotoId = photos.getOrNull(newIdx)?.id },
            onLoadFullPhoto = onLoadFullPhoto,
            onUnhide = { item ->
                viewingPhotoId = null
                onRestoreSingle(item)
            },
            onDelete = { item ->
                viewingPhotoId = null
                confirmDeleteItem = item
            },
            onDismiss = { viewingPhotoId = null }
        )
    }

    confirmDeleteItem?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmDeleteItem = null },
            containerColor = colors.surface,
            title = { Text("Move to trash?", color = XTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "\"${target.displayName}\" will stay encrypted in Vault trash until you restore or erase it. Backups are kept.",
                    color = XTextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDeleteItem = null
                        onDeleteSingle(target)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = XRedDanger)
                ) {
                    Text("Move to trash", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteItem = null }) {
                    Text("Cancel", color = XTextSecondary)
                }
            }
        )
    }

    if (showChangePinDialog) {
        ChangePinDialog(
            onDismiss = { showChangePinDialog = false },
            onSubmit = { oldPin, newPin, confirmedPin, cb ->
                onChangePin(oldPin, newPin, confirmedPin) { ok ->
                    cb(ok)
                    if (ok) showChangePinDialog = false
                }
            }
        )
    }
}

@Composable
private fun VaultFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalXColors.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) AccentFill else colors.surface)
            .border(0.75.dp, if (selected) AccentFill else colors.border, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else XTextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun VaultPhotoViewerDialog(
    photos: List<VaultVideoEntity>,
    currentIndex: Int,
    onNavigate: (Int) -> Unit,
    onLoadFullPhoto: suspend (VaultVideoEntity) -> Bitmap?,
    onUnhide: (VaultVideoEntity) -> Unit,
    onDelete: (VaultVideoEntity) -> Unit,
    onDismiss: () -> Unit
) {
    val item = photos[currentIndex]
    var bitmap by remember(item.id) { mutableStateOf<Bitmap?>(null) }
    var loading by remember(item.id) { mutableStateOf(true) }
    var scale by remember(item.id) { mutableFloatStateOf(1f) }
    var offset by remember(item.id) { mutableStateOf(Offset.Zero) }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextScale = (scale * zoomChange).coerceIn(1f, 5f)
        scale = nextScale
        offset = if (nextScale > 1.02f) offset + panChange else Offset.Zero
    }

    LaunchedEffect(item.id) {
        loading = true
        bitmap = onLoadFullPhoto(item)
        loading = false
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .statusBarsPadding()
        ) {
            if (loading) {
                CircularProgressIndicator(color = AccentText, modifier = Modifier.align(Alignment.Center))
            } else {
                val bmp = bitmap
                if (bmp != null && !bmp.isRecycled) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = item.displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(item.id) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        if (scale > 1.1f) {
                                            scale = 1f
                                            offset = Offset.Zero
                                        } else {
                                            scale = 2.5f
                                        }
                                    }
                                )
                            }
                            .transformable(state = transformState)
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y
                            )
                    )
                } else {
                    Text(
                        text = "Unable to decrypt photo",
                        color = XTextSecondary,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
            }

            // Top Frosted Controls Bar
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(XGlassPill)
                        .border(0.75.dp, XGlassBorder, CircleShape)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White, modifier = Modifier.size(20.dp))
                }
                Text(
                    text = item.displayName,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(XGlassPill)
                        .border(0.75.dp, XGreenSuccess.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                        .clickable { onUnhide(item) }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Icon(Icons.Default.LockOpen, contentDescription = null, tint = XGreenSuccess, modifier = Modifier.size(15.dp))
                        Text("Unhide", color = XGreenSuccess, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(XGlassPill)
                        .border(0.75.dp, XGlassBorder, CircleShape)
                        .clickable { onDelete(item) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.DeleteForever, contentDescription = "Delete", tint = XRedDanger, modifier = Modifier.size(20.dp))
                }
            }

            // Prev / Next Photo Navigation Pills
            if (photos.size > 1) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 26.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(XGlassPill)
                            .border(0.75.dp, XGlassBorder, CircleShape)
                            .clickable(enabled = currentIndex > 0) { onNavigate(currentIndex - 1) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            contentDescription = "Previous Photo",
                            tint = if (currentIndex > 0) Color.White else XTextMuted
                        )
                    }
                    Text(
                        text = "${currentIndex + 1} / ${photos.size}",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(XGlassPill)
                            .border(0.75.dp, XGlassBorder, CircleShape)
                            .clickable(enabled = currentIndex < photos.lastIndex) { onNavigate(currentIndex + 1) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "Next Photo",
                            tint = if (currentIndex < photos.lastIndex) Color.White else XTextMuted
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultThumbBox(
    item: VaultVideoEntity,
    isSelected: Boolean,
    onLoadThumb: suspend (VaultVideoEntity) -> Bitmap?
) {
    val colors = LocalXColors.current
    var bitmap by remember(item.id) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(item.id) {
        bitmap = onLoadThumb(item)
    }

    Box(
        modifier = Modifier
            .width(114.dp)
            .height(68.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(colors.surfaceElevated),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = item.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = if (item.isImage) Icons.Default.Image else Icons.Default.Lock,
                contentDescription = null,
                tint = XTextMuted,
                modifier = Modifier.size(22.dp)
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(5.dp)
                .background(XBadgeBg, RoundedCornerShape(3.dp))
                .padding(horizontal = 4.dp, vertical = 2.dp)
        ) {
            Icon(Icons.Default.Lock, contentDescription = null, tint = SecondaryAccent, modifier = Modifier.size(11.dp))
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(5.dp)
                .background(XBadgeBg, RoundedCornerShape(3.dp))
                .padding(horizontal = 5.dp, vertical = 1.dp)
        ) {
            Text(
                text = if (item.isImage) "PHOTO" else Formatters.formatDuration(item.durationMs),
                color = if (item.isImage) SecondaryAccent else Color.White,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold
            )
        }

        if (isSelected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(AccentFill.copy(alpha = 0.33f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.CheckCircle, contentDescription = "Selected", tint = Color.White, modifier = Modifier.size(28.dp))
            }
        }
    }
}

@Composable
fun VaultPinSetupDialog(
    onDismiss: () -> Unit,
    onSetupPin: (String, (Boolean) -> Unit) -> Unit
) {
    val colors = LocalXColors.current
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy,
            securePolicy = SecureFlagPolicy.SecureOn),
        containerColor = colors.surface,
        title = { Text("Set Up Private Vault PIN", color = XTextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Set a 4-digit PIN before copying files into Vault. A backup recovery code cannot reset this PIN.",
                    color = XTextSecondary,
                    fontSize = 13.sp
                )
                InlinePinSetupWidget(busy = busy, setBusy = { busy = it }, onSetupPin = onSetupPin)
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) {
                Text("Cancel", color = XTextSecondary)
            }
        }
    )
}

@Composable
private fun InlinePinSetupWidget(
    busy: Boolean,
    setBusy: (Boolean) -> Unit,
    onSetupPin: (String, (Boolean) -> Unit) -> Unit
) {
    val colors = LocalXColors.current
    var pin1 by remember { mutableStateOf("") }
    var pin2 by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.OutlinedTextField(
            value = pin1,
            onValueChange = { pin1 = it.filter { c -> c in '0'..'9' }.take(PIN_LENGTH); err = null },
            label = { Text("4-digit PIN") },
            singleLine = true,
            enabled = !busy,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                focusedBorderColor = AccentFill,
                unfocusedBorderColor = colors.border,
                focusedTextColor = XTextPrimary,
                unfocusedTextColor = XTextPrimary,
                cursorColor = AccentText
            )
        )
        androidx.compose.material3.OutlinedTextField(
            value = pin2,
            onValueChange = { pin2 = it.filter { c -> c in '0'..'9' }.take(PIN_LENGTH); err = null },
            label = { Text("Confirm 4-digit PIN") },
            singleLine = true,
            enabled = !busy,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                focusedBorderColor = AccentFill,
                unfocusedBorderColor = colors.border,
                focusedTextColor = XTextPrimary,
                unfocusedTextColor = XTextPrimary,
                cursorColor = AccentText
            )
        )
        err?.let { Text(it, color = XRedDanger, fontSize = 12.sp) }
        Button(
            onClick = {
                when {
                    pin1.length < 4 -> err = "Enter 4 digits"
                    pin1 != pin2 -> err = "PINs do not match"
                    else -> {
                        setBusy(true)
                        onSetupPin(pin1) { ok ->
                            setBusy(false)
                            if (!ok) err = "Failed to save PIN"
                        }
                    }
                }
            },
            enabled = !busy,
            colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (busy) "Securing Vault..." else "Set PIN & Copy", color = Color.White, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ChangePinDialog(
    onDismiss: () -> Unit,
    onSubmit: (currentPin: String, newPin: String, confirmedPin: String, onResult: (Boolean) -> Unit) -> Unit
) {
    val colors = LocalXColors.current
    var currentPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirmedPin by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy,
            securePolicy = SecureFlagPolicy.SecureOn),
        containerColor = colors.surface,
        title = { Text("Change Vault PIN", color = XTextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                @Composable
                fun pinField(label: String, value: String, save: (String) -> Unit) {
                    OutlinedTextField(
                        value = value,
                        onValueChange = { save(it.filter { c -> c in '0'..'9' }.take(PIN_LENGTH)); err = null },
                        label = { Text(label) },
                        singleLine = true,
                        enabled = !busy,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                    )
                }
                pinField("Current 4-digit PIN", currentPin) { currentPin = it }
                pinField("New 4-digit PIN", newPin) { newPin = it }
                pinField("Confirm new PIN", confirmedPin) { confirmedPin = it }
                if (confirmedPin.length == PIN_LENGTH && newPin != confirmedPin) {
                    Text("New PINs do not match.", color = XRedDanger, fontSize = 12.sp)
                }
                err?.let { Text(it, color = XRedDanger, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && currentPin.length == PIN_LENGTH && newPin.length == PIN_LENGTH && newPin == confirmedPin,
                onClick = {
                    busy = true
                    onSubmit(currentPin, newPin, confirmedPin) { ok ->
                        busy = false
                        if (!ok) {
                            currentPin = ""
                            err = "Could not update the PIN. Check your current PIN and try again."
                        } else {
                            currentPin = ""
                            newPin = ""
                            confirmedPin = ""
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentFill)
            ) {
                Text(if (busy) "Updating…" else "Update", color = Color.White)
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel", color = XTextSecondary) }
        }
    )
}
