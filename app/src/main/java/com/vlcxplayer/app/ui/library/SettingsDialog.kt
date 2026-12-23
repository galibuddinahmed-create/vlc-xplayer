package com.vlcxplayer.app.ui.library

import com.vlcxplayer.app.ui.theme.AccentText
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.filled.Check
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.saveable.rememberSaveable
import com.vlcxplayer.app.ui.theme.VeloPalette
import com.vlcxplayer.app.ui.theme.VlcXPlayerTheme
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vlcxplayer.app.data.local.AppSettings
import com.vlcxplayer.app.data.local.SubtitleAppearance
import com.vlcxplayer.app.data.local.SubtitleTextColor
import kotlin.math.roundToInt
import java.util.Locale
import com.vlcxplayer.app.ui.theme.LocalXColors
import com.vlcxplayer.app.ui.theme.XGreenSuccess
import com.vlcxplayer.app.ui.theme.AccentFill
import com.vlcxplayer.app.ui.theme.XTextMuted
import com.vlcxplayer.app.ui.theme.XTextPrimary
import com.vlcxplayer.app.ui.theme.XTextSecondary

val SUPPORTED_SUBTITLE_LANGUAGES = listOf(
    "eng" to "English",
    "spa" to "Spanish",
    "fre" to "French",
    "ger" to "German",
    "ara" to "Arabic",
    "por" to "Portuguese",
    "ita" to "Italian",
    "rus" to "Russian",
    "jpn" to "Japanese",
    "kor" to "Korean",
    "chi" to "Chinese",
    "hin" to "Hindi",
    "tur" to "Turkish",
    "dut" to "Dutch",
    "pol" to "Polish",
    "ind" to "Indonesian"
)

@Composable
fun SettingsDialog(
    settings: AppSettings,
    onPickSubtitleFolder: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (AppSettings, (Boolean) -> Unit) -> Unit,
    backupActions: (@Composable (enabled: Boolean, onBusy: (Boolean) -> Unit, onRestored: () -> Unit) -> Unit)? = null
) {
    var paletteId by rememberSaveable { mutableStateOf(settings.paletteId) }
    var oledDarkMode by rememberSaveable { mutableStateOf(settings.oledDarkMode) }
    var autoMatchLocal by rememberSaveable { mutableStateOf(settings.autoMatchLocalSubtitles) }
    var selectedLang by rememberSaveable { mutableStateOf(settings.subtitleLanguage) }
    var osApiKey by rememberSaveable { mutableStateOf(settings.openSubtitlesApiKey) }
    var subDlKey by rememberSaveable { mutableStateOf(settings.subDlApiKey) }
    var autoSync by rememberSaveable { mutableStateOf(settings.autoSyncOnDownload) }
    var autoFetch by rememberSaveable { mutableStateOf(settings.autoFetchOnlineSubtitles) }
    var titleFallback by rememberSaveable { mutableStateOf(settings.autoFetchTitleFallback) }
    var useSeriesDefaults by rememberSaveable { mutableStateOf(settings.useSeriesPlaybackDefaults) }
    var subtitleColor by rememberSaveable { mutableStateOf(settings.subtitleAppearance.textColor.name) }
    var subtitleColorMenu by remember { mutableStateOf(false) }
    var subtitleScale by rememberSaveable { mutableStateOf(settings.subtitleAppearance.textScalePct) }
    var subtitleBackground by rememberSaveable { mutableStateOf(settings.subtitleAppearance.backgroundOpacityPct) }
    var subtitleMargin by rememberSaveable { mutableStateOf(settings.subtitleAppearance.bottomMarginPx) }
    var hwAccel by rememberSaveable { mutableStateOf(settings.hardwareAcceleration) }
    var langExpanded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var backupBusy by remember { mutableStateOf(false) }
    val controlsEnabled = !saving && !backupBusy

    val selectedLangLabel = SUPPORTED_SUBTITLE_LANGUAGES.firstOrNull { it.first == selectedLang }?.second
        ?: selectedLang.uppercase(Locale.ROOT)

    VlcXPlayerTheme(oledDarkMode, paletteId) {
        val colors = LocalXColors.current
        AlertDialog(
            onDismissRequest = { if (!saving && !backupBusy) onDismiss() },
            containerColor = colors.surface,
            shape = RoundedCornerShape(10.dp),
            title = {
                Text(
                    text = "Settings",
                    color = XTextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    PalettePicker(VeloPalette.resolve(paletteId), enabled = controlsEnabled) { paletteId = it.name }
                    SettingsSwitchRow(
                        title = "Pure black background",
                        subtitle = "Turn off for a softly tinted background",
                        checked = oledDarkMode,
                        enabled = controlsEnabled,
                        onCheckedChange = { oledDarkMode = it }
                    )

                    HorizontalDivider(color = colors.border)

                    SettingsSwitchRow(
                        title = "Auto-Match Subtitles on Phone",
                        subtitle = "Automatically attach matching local .srt/.ass/.vtt files when a video opens",
                        checked = autoMatchLocal,
                        enabled = controlsEnabled,
                        onCheckedChange = { autoMatchLocal = it }
                    )

                    // Optional SAF folder grant for scanning Downloads / Movies subtitles on Android 13-16
                    OutlinedButton(
                        onClick = onPickSubtitleFolder,
                        enabled = controlsEnabled,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(5.dp)
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, tint = AccentText, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (settings.localSubtitleFolderUri.isBlank()) {
                                "Grant Downloads/Subs Folder Access"
                            } else {
                                "Change Local Subtitles Folder"
                            },
                            color = XTextPrimary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (settings.localSubtitleFolderUri.isNotBlank()) {
                        Text(
                            text = "Folder access linked for deep .srt auto-matching",
                            color = XGreenSuccess,
                            fontSize = 11.sp
                        )
                    }

                    HorizontalDivider(color = colors.border)

                    Text(
                        text = "Default Subtitle Language",
                        color = XTextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(5.dp))
                                .background(colors.surfaceElevated)
                                .border(0.75.dp, colors.border, RoundedCornerShape(5.dp))
                                .clickable(enabled = controlsEnabled) { langExpanded = true }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(selectedLangLabel, color = XTextPrimary, fontSize = 14.sp)
                            Text(selectedLang.uppercase(Locale.ROOT), color = AccentText, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        DropdownMenu(
                            expanded = langExpanded,
                            onDismissRequest = { langExpanded = false },
                            modifier = Modifier.background(colors.surfaceElevated)
                        ) {
                            SUPPORTED_SUBTITLE_LANGUAGES.forEach { (code, name) ->
                                DropdownMenuItem(
                                    text = { Text("$name ($code)", color = XTextPrimary) },
                                    onClick = {
                                        selectedLang = code
                                        langExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    SettingsSwitchRow(
                        title = "Find Missing Subtitles Online",
                        subtitle = "Uses only the video's fingerprint and language when no local or embedded track is available. Requires an OpenSubtitles API key.",
                        checked = autoFetch,
                        enabled = controlsEnabled,
                        onCheckedChange = { autoFetch = it }
                    )

                    if (autoFetch) SettingsSwitchRow(
                        title = "Try clear title matches too",
                        subtitle = "If the fingerprint is inconclusive, sends the title and, for shows, its season and episode to OpenSubtitles. Ambiguous releases still stay manual.",
                        checked = titleFallback,
                        enabled = controlsEnabled,
                        onCheckedChange = { titleFallback = it }
                    )
                    SettingsSwitchRow(
                        title = "Remember defaults for each series",
                        subtitle = "New episodes inherit subtitle language, delay, speed and audio choice from the same numbered season. Saved file choices win.",
                        checked = useSeriesDefaults,
                        enabled = controlsEnabled,
                        onCheckedChange = { useSeriesDefaults = it }
                    )
                    Text("Subtitle Appearance", color = AccentText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("Applies when the player opens a video. Bitmap tracks and some styled subtitles can keep their original appearance.",
                        color = XTextSecondary, fontSize = 11.sp)
                    SubtitleAppearanceSlider("Text size", "$subtitleScale%", subtitleScale, 75..160, 5, controlsEnabled) { subtitleScale = it }
                    SubtitleAppearanceSlider("Black background", "$subtitleBackground%", subtitleBackground, 0..100, 10, controlsEnabled) { subtitleBackground = it }
                    SubtitleAppearanceSlider("Raise above bottom", "$subtitleMargin px", subtitleMargin, 0..160, 10, controlsEnabled) { subtitleMargin = it }
                    Box {
                        val color = SubtitleTextColor.entries.firstOrNull { it.name == subtitleColor } ?: SubtitleTextColor.WHITE
                        OutlinedButton(enabled = controlsEnabled, onClick = { subtitleColorMenu = true }) { Text("Text color: ${color.label}") }
                        DropdownMenu(expanded = subtitleColorMenu, onDismissRequest = { subtitleColorMenu = false }) {
                            SubtitleTextColor.entries.forEach { option ->
                                DropdownMenuItem(text = { Text(option.label) }, onClick = {
                                    subtitleColor = option.name
                                    subtitleColorMenu = false
                                })
                            }
                        }
                    }


                    Box(
                        modifier = Modifier.fillMaxWidth().height(80.dp).background(Color(0xFF252132))
                            .padding(bottom = (subtitleMargin / 8).dp),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        val currentColor = SubtitleTextColor.entries.firstOrNull { it.name == subtitleColor } ?: SubtitleTextColor.WHITE
                        Text("Subtitle appearance preview", color = Color(currentColor.rgb or (0xFF shl 24)),
                            fontSize = (16f * subtitleScale / 100f).sp,
                            modifier = Modifier.background(Color.Black.copy(alpha = subtitleBackground / 100f)).padding(horizontal = 4.dp))
                    }

                    SettingsSwitchRow(
                        title = "Auto-Calibrate on Download",
                        subtitle = "Align downloaded SRT timing with video FPS & audio speech automatically",
                        checked = autoSync,
                        enabled = controlsEnabled,
                        onCheckedChange = { autoSync = it }
                    )

                    SettingsSwitchRow(
                        title = "LibVLC Hardware Decoding",
                        subtitle = "MediaCodec HW acceleration with automatic software fallback",
                        checked = hwAccel,
                        enabled = controlsEnabled,
                        onCheckedChange = { hwAccel = it }
                    )

                    HorizontalDivider(color = colors.border)

                    Text(
                        text = "Optional Subtitle API Keys",
                        color = AccentText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "OpenSubtitles v3 & YIFY Subs work with no key. Add optional keys below for extra providers.",
                        color = XTextMuted,
                        fontSize = 11.sp
                    )

                    OutlinedTextField(
                        value = osApiKey,
                        enabled = controlsEnabled,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        onValueChange = { osApiKey = it },
                        label = { Text("OpenSubtitles.com API Key", fontSize = 12.sp) },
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
                        )
                    )

                    OutlinedTextField(
                        value = subDlKey,
                        enabled = controlsEnabled,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        onValueChange = { subDlKey = it },
                        label = { Text("SubDL API Key", fontSize = 12.sp) },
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
                        )
                    )
                    if (saveFailed) Text("Could not save settings. Your previous settings are unchanged.",
                        color = XTextPrimary, fontSize = 12.sp)
                    HorizontalDivider(color = colors.border)
                    if (backupActions != null) {
                        backupActions(controlsEnabled, { backupBusy = it }, onDismiss)
                    } else {
                        PortableBackupActions(
                            enabled = controlsEnabled,
                            onBusy = { backupBusy = it },
                            onRestored = onDismiss
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                }
            },
            confirmButton = {
                Button(
                    enabled = !saving && !backupBusy,
                    onClick = {
                        saving = true
                        saveFailed = false
                        onSave(settings.copy(
                            oledDarkMode = oledDarkMode,
                            paletteId = paletteId,
                            autoMatchLocalSubtitles = autoMatchLocal,
                            subtitleLanguage = selectedLang,
                            openSubtitlesApiKey = osApiKey,
                            subDlApiKey = subDlKey,
                            autoSyncOnDownload = autoSync,
                            autoFetchOnlineSubtitles = autoFetch,
                            autoFetchTitleFallback = titleFallback,
                            useSeriesPlaybackDefaults = useSeriesDefaults,
                            subtitleAppearance = SubtitleAppearance(subtitleScale, subtitleBackground, subtitleMargin,
                                SubtitleTextColor.entries.firstOrNull { it.name == subtitleColor } ?: SubtitleTextColor.WHITE),
                            hardwareAcceleration = hwAccel
                        )) { saved ->
                            saving = false
                            saveFailed = !saved
                            if (saved) onDismiss()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
                    shape = RoundedCornerShape(5.dp)
                ) {
                    Text(if (saving) "Saving…" else if (saveFailed) "Retry save" else "Save",
                        color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss, enabled = !saving && !backupBusy) {
                    Text("Cancel", color = XTextSecondary)
                }
            }
        )
    }
}

@Composable
private fun SubtitleAppearanceSlider(
    label: String, valueLabel: String, value: Int, range: IntRange, step: Int, enabled: Boolean, onChange: (Int) -> Unit
) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = XTextPrimary, fontSize = 12.sp)
            Text(valueLabel, color = AccentText, fontSize = 12.sp)
        }
        Slider(
            value = value.coerceIn(range).toFloat(),
            enabled = enabled,
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = (range.last - range.first) / step - 1,
            onValueChange = { onChange(it.roundToInt()) }
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = XTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = XTextSecondary, fontSize = 11.sp, lineHeight = 15.sp)
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = AccentFill)
        )
    }
}

@Composable
private fun PalettePicker(selected: VeloPalette, enabled: Boolean, onSelect: (VeloPalette) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Color theme", color = XTextPrimary, fontWeight = FontWeight.Medium)
            Text(selected.label, color = selected.bright)
        }
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            VeloPalette.entries.forEach { option ->
                val active = selected == option
                val shape = RoundedCornerShape(6.dp)
                Box(
                    Modifier.weight(1f).height(48.dp)
                        .selectable(selected = active, enabled = enabled, role = Role.RadioButton) { onSelect(option) }
                        .padding(3.dp).clip(shape).background(option.fill)
                        .border(if (active) 2.dp else 0.dp, if (active) option.bright else Color.Transparent, shape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Check, contentDescription = option.label,
                        tint = if (active) Color.White else Color.Transparent)
                }
            }
        }
    }
}
