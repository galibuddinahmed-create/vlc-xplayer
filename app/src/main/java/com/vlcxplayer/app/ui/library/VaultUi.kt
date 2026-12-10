package com.vlcxplayer.app.ui.library

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteForever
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vlcxplayer.app.data.local.VaultVideoEntity
import com.vlcxplayer.app.data.media.Formatters
import com.vlcxplayer.app.ui.theme.LocalXColors
import com.vlcxplayer.app.ui.theme.XBadgeBg
import com.vlcxplayer.app.ui.theme.XCyanAccent
import com.vlcxplayer.app.ui.theme.XGreenSuccess
import com.vlcxplayer.app.ui.theme.XOrange
import com.vlcxplayer.app.ui.theme.XOrangeBright
import com.vlcxplayer.app.ui.theme.XOrangeGlow
import com.vlcxplayer.app.ui.theme.XRedDanger
import com.vlcxplayer.app.ui.theme.XTextMuted
import com.vlcxplayer.app.ui.theme.XTextPrimary
import com.vlcxplayer.app.ui.theme.XTextSecondary

private const val PIN_LENGTH = 4

@Composable
fun VaultPinPadScreen(
    isSetupMode: Boolean,
    titleOverride: String? = null,
    subtitleOverride: String? = null,
    onSetupPin: (String, (Boolean) -> Unit) -> Unit,
    onUnlockPin: (String, (Boolean) -> Unit) -> Unit
) {
    val colors = LocalXColors.current
    var entered by remember { mutableStateOf("") }
    var firstPin by remember { mutableStateOf<String?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val heading = titleOverride ?: when {
        isSetupMode && firstPin == null -> "Create Vault PIN"
        isSetupMode && firstPin != null -> "Confirm Vault PIN"
        else -> "Private Vault"
    }
    val subtext = subtitleOverride ?: when {
        isSetupMode && firstPin == null -> "Choose a 4-digit passcode to protect your AES-256 encrypted videos."
        isSetupMode && firstPin != null -> "Re-enter your 4-digit passcode to confirm."
        else -> "Enter your 4-digit passcode to unlock hidden videos."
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
                        errorMsg = "Incorrect PIN"
                        entered = ""
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(62.dp)
                .clip(CircleShape)
                .background(XOrangeGlow)
                .border(0.75.dp, XOrange.copy(alpha = 0.5f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isSetupMode) Icons.Default.Security else Icons.Default.Lock,
                contentDescription = null,
                tint = XOrangeBright,
                modifier = Modifier.size(28.dp)
            )
        }

        Spacer(Modifier.height(16.dp))
        Text(heading, color = XTextPrimary, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(subtext, color = XTextSecondary, fontSize = 12.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(22.dp))

        // PIN Dots
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            repeat(PIN_LENGTH) { i ->
                val filled = i < entered.length
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(if (filled) XOrange else Color.Transparent)
                        .border(1.5.dp, if (filled) XOrangeBright else colors.border, CircleShape)
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        Box(modifier = Modifier.height(20.dp), contentAlignment = Alignment.Center) {
            when {
                busy -> CircularProgressIndicator(color = XOrange, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                errorMsg != null -> Text(errorMsg!!, color = XRedDanger, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                else -> Text("AES-256-CTR • Hardware Keystore", color = XTextMuted, fontSize = 10.sp)
            }
        }

        Spacer(Modifier.height(18.dp))

        // Clean OLED Keypad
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
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VaultUnlockedGallery(
    items: List<VaultVideoEntity>,
    selectedIds: Set<String>,
    onToggleSelect: (String) -> Unit,
    onPlayVaultVideo: (VaultVideoEntity) -> Unit,
    onRestoreSingle: (VaultVideoEntity) -> Unit,
    onDeleteSingle: (VaultVideoEntity) -> Unit,
    onLoadThumb: suspend (VaultVideoEntity) -> Bitmap?,
    onLockNow: () -> Unit,
    onAddFromLibrary: () -> Unit,
    onChangePin: (currentPin: String, newPin: String, onResult: (Boolean) -> Unit) -> Unit
) {
    val colors = LocalXColors.current
    val cardBorder = remember(colors.border) { BorderStroke(0.75.dp, colors.border) }
    val inSelectionMode = selectedIds.isNotEmpty()
    var confirmDeleteItem by remember { mutableStateOf<VaultVideoEntity?>(null) }
    var showChangePinDialog by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        // Vault Security Status Strip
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
                Icon(Icons.Default.Security, contentDescription = null, tint = XCyanAccent, modifier = Modifier.size(15.dp))
                Text(
                    text = "AES-256 Vault  •  ${items.size} hidden",
                    color = XTextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(colors.surface)
                        .border(0.75.dp, colors.border, RoundedCornerShape(999.dp))
                        .clickable { showChangePinDialog = true }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Default.Key, contentDescription = null, tint = XTextSecondary, modifier = Modifier.size(13.dp))
                        Text("PIN", color = XTextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(XOrangeGlow)
                        .border(0.75.dp, XOrange.copy(alpha = 0.5f), RoundedCornerShape(999.dp))
                        .clickable(onClick = onLockNow)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Default.Lock, contentDescription = null, tint = XOrangeBright, modifier = Modifier.size(13.dp))
                        Text("Lock", color = XOrangeBright, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        if (items.isEmpty()) {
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
                        .background(XOrangeGlow),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, tint = XOrangeBright, modifier = Modifier.size(30.dp))
                }
                Spacer(Modifier.height(16.dp))
                Text("Your Vault is empty", color = XTextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Encrypt private videos with AES-256 so they disappear from Gallery & File Managers and play directly in Velo.",
                    color = XTextSecondary,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = onAddFromLibrary,
                    colors = ButtonDefaults.buttonColors(containerColor = XOrange),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Select Videos to Encrypt", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(70.dp))
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 100.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(items, key = { it.id }, contentType = { "vault_row" }) { item ->
                    val isSelected = item.id in selectedIds
                    var menuOpen by remember { mutableStateOf(false) }

                    Surface(
                        color = if (isSelected) XOrangeGlow else colors.surface,
                        shape = RoundedCornerShape(16.dp),
                        border = if (isSelected) BorderStroke(1.2.dp, XOrange) else cardBorder,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .combinedClickable(
                                onClick = {
                                    if (inSelectionMode) onToggleSelect(item.id)
                                    else onPlayVaultVideo(item)
                                },
                                onLongClick = { onToggleSelect(item.id) }
                            )
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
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
                                    text = "${Formatters.formatFileSize(item.sizeBytes)}  •  Encrypted",
                                    color = XCyanAccent,
                                    fontSize = 11.sp
                                )
                            }
                            if (!inSelectionMode) {
                                Box {
                                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(34.dp)) {
                                        Icon(Icons.Default.MoreVert, contentDescription = "Options", tint = XTextSecondary, modifier = Modifier.size(18.dp))
                                    }
                                    DropdownMenu(
                                        expanded = menuOpen,
                                        onDismissRequest = { menuOpen = false },
                                        modifier = Modifier.background(colors.surfaceElevated)
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Play", color = XTextPrimary) },
                                            leadingIcon = { Icon(Icons.Default.PlayArrow, null, tint = XOrangeBright) },
                                            onClick = {
                                                menuOpen = false
                                                onPlayVaultVideo(item)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Restore to Gallery", color = XGreenSuccess) },
                                            leadingIcon = { Icon(Icons.Default.LockOpen, null, tint = XGreenSuccess) },
                                            onClick = {
                                                menuOpen = false
                                                onRestoreSingle(item)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Delete Permanently", color = XRedDanger) },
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

    confirmDeleteItem?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmDeleteItem = null },
            containerColor = colors.surface,
            title = { Text("Delete Permanently?", color = XTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "\"${target.displayName}\" will be permanently erased from your encrypted Vault and cannot be recovered.",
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
                    Text("Delete", color = Color.White, fontWeight = FontWeight.SemiBold)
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
            onSubmit = { oldPin, newPin, cb ->
                onChangePin(oldPin, newPin) { ok ->
                    cb(ok)
                    if (ok) showChangePinDialog = false
                }
            }
        )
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
            .width(120.dp)
            .height(70.dp)
            .clip(RoundedCornerShape(11.dp))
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
            Icon(Icons.Default.Lock, contentDescription = null, tint = XTextMuted, modifier = Modifier.size(22.dp))
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(5.dp)
                .background(XBadgeBg, RoundedCornerShape(5.dp))
                .padding(horizontal = 4.dp, vertical = 2.dp)
        ) {
            Icon(Icons.Default.Lock, contentDescription = null, tint = XCyanAccent, modifier = Modifier.size(11.dp))
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(5.dp)
                .background(XBadgeBg, RoundedCornerShape(5.dp))
                .padding(horizontal = 5.dp, vertical = 1.dp)
        ) {
            Text(
                text = Formatters.formatDuration(item.durationMs),
                color = Color.White,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        if (isSelected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x557C6BFF)),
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
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        title = { Text("Set Up Private Vault PIN", color = XTextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Before encrypting videos into Velo Vault, set a 4-digit PIN passcode.",
                    color = XTextSecondary,
                    fontSize = 13.sp
                )
                InlinePinSetupWidget(onSetupPin = onSetupPin)
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = XTextSecondary)
            }
        }
    )
}

@Composable
private fun InlinePinSetupWidget(onSetupPin: (String, (Boolean) -> Unit) -> Unit) {
    val colors = LocalXColors.current
    var pin1 by remember { mutableStateOf("") }
    var pin2 by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.OutlinedTextField(
            value = pin1,
            onValueChange = { pin1 = it.filter { c -> c.isDigit() }.take(4); err = null },
            label = { Text("4-digit PIN") },
            singleLine = true,
            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                focusedBorderColor = XOrange,
                unfocusedBorderColor = colors.border,
                focusedTextColor = XTextPrimary,
                unfocusedTextColor = XTextPrimary,
                cursorColor = XOrange
            )
        )
        androidx.compose.material3.OutlinedTextField(
            value = pin2,
            onValueChange = { pin2 = it.filter { c -> c.isDigit() }.take(4); err = null },
            label = { Text("Confirm 4-digit PIN") },
            singleLine = true,
            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                focusedBorderColor = XOrange,
                unfocusedBorderColor = colors.border,
                focusedTextColor = XTextPrimary,
                unfocusedTextColor = XTextPrimary,
                cursorColor = XOrange
            )
        )
        err?.let { Text(it, color = XRedDanger, fontSize = 12.sp) }
        Button(
            onClick = {
                when {
                    pin1.length < 4 -> err = "Enter 4 digits"
                    pin1 != pin2 -> err = "PINs do not match"
                    else -> {
                        busy = true
                        onSetupPin(pin1) { ok ->
                            busy = false
                            if (!ok) err = "Failed to save PIN"
                        }
                    }
                }
            },
            enabled = !busy,
            colors = ButtonDefaults.buttonColors(containerColor = XOrange),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (busy) "Securing Vault..." else "Set PIN & Encrypt", color = Color.White, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ChangePinDialog(
    onDismiss: () -> Unit,
    onSubmit: (currentPin: String, newPin: String, onResult: (Boolean) -> Unit) -> Unit
) {
    val colors = LocalXColors.current
    var currentPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        title = { Text("Change Vault PIN", color = XTextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.OutlinedTextField(
                    value = currentPin,
                    onValueChange = { currentPin = it.filter { c -> c.isDigit() }.take(4); err = null },
                    label = { Text("Current 4-digit PIN") },
                    singleLine = true
                )
                androidx.compose.material3.OutlinedTextField(
                    value = newPin,
                    onValueChange = { newPin = it.filter { c -> c.isDigit() }.take(4); err = null },
                    label = { Text("New 4-digit PIN") },
                    singleLine = true
                )
                err?.let { Text(it, color = XRedDanger, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (currentPin.length < 4 || newPin.length < 4) {
                        err = "Enter 4 digits for both fields"
                    } else {
                        onSubmit(currentPin, newPin) { ok ->
                            if (!ok) err = "Current PIN is incorrect"
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = XOrange)
            ) {
                Text("Update", color = Color.White)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = XTextSecondary) }
        }
    )
}
