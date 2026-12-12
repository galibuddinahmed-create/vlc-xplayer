package com.vlcxplayer.app.ui.library

import androidx.compose.foundation.background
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
import com.vlcxplayer.app.ui.theme.LocalXColors
import com.vlcxplayer.app.ui.theme.XGreenSuccess
import com.vlcxplayer.app.ui.theme.XOrange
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
    onSave: (
        oledDarkMode: Boolean,
        autoMatchLocalSubs: Boolean,
        lang: String,
        osKey: String,
        subDlKey: String,
        autoSync: Boolean,
        hwAccel: Boolean
    ) -> Unit
) {
    val colors = LocalXColors.current
    var oledDarkMode by remember { mutableStateOf(settings.oledDarkMode) }
    var autoMatchLocal by remember { mutableStateOf(settings.autoMatchLocalSubtitles) }
    var selectedLang by remember { mutableStateOf(settings.subtitleLanguage) }
    var osApiKey by remember { mutableStateOf(settings.openSubtitlesApiKey) }
    var subDlKey by remember { mutableStateOf(settings.subDlApiKey) }
    var autoSync by remember { mutableStateOf(settings.autoSyncOnDownload) }
    var hwAccel by remember { mutableStateOf(settings.hardwareAcceleration) }
    var langExpanded by remember { mutableStateOf(false) }

    val selectedLangLabel = SUPPORTED_SUBTITLE_LANGUAGES.firstOrNull { it.first == selectedLang }?.second ?: "English"

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        shape = RoundedCornerShape(20.dp),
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
                SettingsSwitchRow(
                    title = "OLED Pure Black Mode",
                    subtitle = "True #000000 black background for AMOLED battery & contrast",
                    checked = oledDarkMode,
                    onCheckedChange = { oledDarkMode = it }
                )

                HorizontalDivider(color = colors.border)

                SettingsSwitchRow(
                    title = "Auto-Match Subtitles on Phone",
                    subtitle = "Automatically attach matching local .srt/.ass/.vtt files when a video opens",
                    checked = autoMatchLocal,
                    onCheckedChange = { autoMatchLocal = it }
                )

                // Optional SAF folder grant for scanning Downloads / Movies subtitles on Android 13-16
                OutlinedButton(
                    onClick = onPickSubtitleFolder,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, tint = XOrange, modifier = Modifier.size(18.dp))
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
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surfaceElevated)
                            .border(0.75.dp, colors.border, RoundedCornerShape(10.dp))
                            .clickable { langExpanded = true }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(selectedLangLabel, color = XTextPrimary, fontSize = 14.sp)
                        Text(selectedLang.uppercase(), color = XOrange, fontSize = 12.sp, fontWeight = FontWeight.Bold)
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
                    title = "Auto-Calibrate on Download",
                    subtitle = "Align downloaded SRT timing with video FPS & audio speech automatically",
                    checked = autoSync,
                    onCheckedChange = { autoSync = it }
                )

                SettingsSwitchRow(
                    title = "LibVLC Hardware Decoding",
                    subtitle = "MediaCodec HW acceleration with automatic software fallback",
                    checked = hwAccel,
                    onCheckedChange = { hwAccel = it }
                )

                HorizontalDivider(color = colors.border)

                Text(
                    text = "Optional Subtitle API Keys",
                    color = XOrange,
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
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    onValueChange = { osApiKey = it },
                    label = { Text("OpenSubtitles.com API Key", fontSize = 12.sp) },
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
                    value = subDlKey,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    onValueChange = { subDlKey = it },
                    label = { Text("SubDL API Key", fontSize = 12.sp) },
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
                Spacer(Modifier.height(2.dp))
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(oledDarkMode, autoMatchLocal, selectedLang, osApiKey, subDlKey, autoSync, hwAccel)
                },
                colors = ButtonDefaults.buttonColors(containerColor = XOrange),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("Save", color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = XTextSecondary)
            }
        }
    )
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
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
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = XOrange)
        )
    }
}
