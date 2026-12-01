package com.example.ui.player

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.CaptionOption
import com.example.subtitles.SubtitleManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubtitleSettingsSheet(
    availableCaptions: List<CaptionOption> = emptyList(),
    selectedCaption: CaptionOption? = null,
    onSelectCaption: (CaptionOption?) -> Unit = {},
    onDismiss: () -> Unit
) {
    val currentSubMode by GlobalPlayerManager.subtitleMode.collectAsState()
    val discoveredSubtitles by SubtitleManager.discoveredSubtitles.collectAsState()
    val activeSubItem by SubtitleManager.activeSubtitleItem.collectAsState()
    val isSearchingSubs by SubtitleManager.isSearching.collectAsState()
    val selectedLanguage by SubtitleManager.selectedLanguage.collectAsState()
    val subtitleDelayMs by SubtitleManager.subtitleDelayMs.collectAsState()
    val lastSearchQuery by SubtitleManager.lastSearchQueryText.collectAsState()
    val manualStatusMessage by SubtitleManager.manualStatusMessage.collectAsState()
    val activeStreamData by GlobalPlayerManager.activeStreamData.collectAsState()
    val context = LocalContext.current

    var customSearchInput by remember(lastSearchQuery) {
        mutableStateOf(
            lastSearchQuery.ifBlank {
                activeStreamData?.title?.let {
                    com.example.subtitles.plugin.plugins.SubtitleCatPlugin.extractPrimaryJavCode(it) ?: it
                } ?: ""
            }
        )
    }
    var showPasteUrlOrSrtDialog by remember { mutableStateOf(false) }
    var pasteInputText by remember { mutableStateOf("") }

    // Automatically trigger discovery if sheet is opened and no subtitles have been searched yet
    LaunchedEffect(activeStreamData?.videoId) {
        if (discoveredSubtitles.isEmpty() && !isSearchingSubs && activeStreamData != null) {
            SubtitleManager.resolveSubtitlesForPlayback(
                context = context,
                streamData = activeStreamData
            )
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            SubtitleManager.loadManualSubtitleFromUri(context, uri) { loadedItem ->
                SubtitleManager.selectSubtitle(context, loadedItem)
                GlobalPlayerManager.setSubtitleMode(GlobalPlayerManager.SubtitleMode.EXTERNAL_PROVIDER)
            }
        }
    }

    val supportedLanguages = remember {
        listOf(
            "en" to "English",
            "hi" to "Hindi",
            "ja" to "Japanese",
            "es" to "Spanish",
            "zh" to "Chinese",
            "ko" to "Korean",
            "id" to "Indonesian",
            "ru" to "Russian"
        )
    }

    if (showPasteUrlOrSrtDialog) {
        AlertDialog(
            onDismissRequest = { showPasteUrlOrSrtDialog = false },
            title = {
                Text(
                    text = "Add Subtitle via URL or SRT Text",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column {
                    Text(
                        text = "Paste a direct .srt/.vtt link, a SubtitleCat page URL, or raw SRT subtitle text:",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = pasteInputText,
                        onValueChange = { pasteInputText = it },
                        placeholder = { Text("https://www.subtitlecat.com/subs/... or SRT cues") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 110.dp, max = 220.dp)
                            .testTag("manual_subtitle_url_input"),
                        maxLines = 8
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (pasteInputText.isNotBlank()) {
                            SubtitleManager.loadManualSubtitleFromUrlOrText(context, pasteInputText) { loadedItem ->
                                SubtitleManager.selectSubtitle(context, loadedItem)
                                GlobalPlayerManager.setSubtitleMode(GlobalPlayerManager.SubtitleMode.EXTERNAL_PROVIDER)
                            }
                            showPasteUrlOrSrtDialog = false
                            pasteInputText = ""
                        }
                    },
                    modifier = Modifier.testTag("manual_subtitle_confirm_btn")
                ) {
                    Text("Load Subtitle")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPasteUrlOrSrtDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState())
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.ClosedCaption,
                        contentDescription = "Subtitles",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Subtitles & Captions",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Target Language Selector Chips
            Text(
                text = "Subtitle Language & Auto-Translate",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                supportedLanguages.forEach { (code, label) ->
                    val isSelected = selectedLanguage.equals(code, ignoreCase = true)
                    FilterChip(
                        selected = isSelected,
                        onClick = {
                            GlobalPlayerManager.setTargetCaptionLanguage(code)
                            if (customSearchInput.isNotBlank() && discoveredSubtitles.isEmpty()) {
                                SubtitleManager.searchCustomQuery(context, customSearchInput)
                            }
                        },
                        label = { Text(label, fontSize = 12.sp) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Manual Search Box (Search SubtitleCat / OpenSubtitles by JAV Code or Movie Title)
            Text(
                text = "Search SubtitleCat & Online Sources",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = customSearchInput,
                    onValueChange = { customSearchInput = it },
                    placeholder = { Text("Enter JAV code (e.g. DDHZ-007) or title", fontSize = 13.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            if (customSearchInput.isNotBlank()) {
                                SubtitleManager.searchCustomQuery(context, customSearchInput) { firstSub ->
                                    SubtitleManager.selectSubtitle(context, firstSub)
                                    GlobalPlayerManager.setSubtitleMode(GlobalPlayerManager.SubtitleMode.EXTERNAL_PROVIDER)
                                }
                            }
                        }
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("subtitle_custom_search_input"),
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                FilledIconButton(
                    onClick = {
                        if (customSearchInput.isNotBlank()) {
                            SubtitleManager.searchCustomQuery(context, customSearchInput) { firstSub ->
                                SubtitleManager.selectSubtitle(context, firstSub)
                                GlobalPlayerManager.setSubtitleMode(GlobalPlayerManager.SubtitleMode.EXTERNAL_PROVIDER)
                            }
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("subtitle_custom_search_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Search subtitles"
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Manual Subtitle Import Buttons (Local File + URL / SRT Text)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        filePickerLauncher.launch(arrayOf("*/*"))
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("load_local_subtitle_file_btn"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.UploadFile,
                        contentDescription = "Load local subtitle file",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Load .SRT / .VTT", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }

                OutlinedButton(
                    onClick = { showPasteUrlOrSrtDialog = true },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("paste_subtitle_url_btn"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Link,
                        contentDescription = "Paste subtitle URL or SRT",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Paste URL / SRT", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            if (!manualStatusMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = manualStatusMessage ?: "",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium
                )
            }

            // Subtitle Sync / Timing Offset Controls when a subtitle is active
            if (currentSubMode != GlobalPlayerManager.SubtitleMode.OFF) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Sync Offset: ${"%+.1fs".format(subtitleDelayMs / 1000f)}",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { SubtitleManager.adjustSubtitleDelayMs(-500L) }) {
                                Text("-0.5s", fontSize = 12.sp)
                            }
                            if (subtitleDelayMs != 0L) {
                                TextButton(onClick = { SubtitleManager.resetSubtitleDelayMs() }) {
                                    Text("Reset", fontSize = 12.sp)
                                }
                            }
                            TextButton(onClick = { SubtitleManager.adjustSubtitleDelayMs(500L) }) {
                                Text("+0.5s", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Option 1: Off
            SubtitleOptionRow(
                title = "Subtitles Off",
                subtitle = "Turn off all captions and subtitles",
                icon = Icons.Default.ClosedCaptionDisabled,
                isSelected = currentSubMode == GlobalPlayerManager.SubtitleMode.OFF && selectedCaption == null && activeSubItem == null,
                onClick = {
                    SubtitleManager.selectSubtitle(context, null)
                    GlobalPlayerManager.selectCaptionOption(null)
                    GlobalPlayerManager.setSubtitleMode(GlobalPlayerManager.SubtitleMode.OFF)
                    onSelectCaption(null)
                    onDismiss()
                }
            )

            // Available Embedded / Video Captions
            if (availableCaptions.isNotEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Video Captions (${availableCaptions.size})",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(6.dp))

                availableCaptions.forEach { caption ->
                    val isThisSelected = (selectedCaption?.languageCode == caption.languageCode || selectedCaption?.languageName == caption.languageName) &&
                        currentSubMode != GlobalPlayerManager.SubtitleMode.OFF &&
                        currentSubMode != GlobalPlayerManager.SubtitleMode.EXTERNAL_PROVIDER
                    SubtitleOptionRow(
                        title = caption.languageName.ifBlank { "English Subtitle" },
                        subtitle = if (caption.languageCode.contains("auto", ignoreCase = true)) "Auto-generated" else "Official Caption (${caption.format.uppercase()})",
                        icon = Icons.Default.Subtitles,
                        isSelected = isThisSelected,
                        onClick = {
                            SubtitleManager.selectSubtitle(context, null)
                            GlobalPlayerManager.selectCaptionOption(caption)
                            onSelectCaption(caption)
                            onDismiss()
                        }
                    )
                }
            }

            // Loading state while searching SubtitleCat & plugins
            if (isSearchingSubs) {
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Searching SubtitleCat & subtitle sources...",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Discovered Online & Manual Subtitles
            if (discoveredSubtitles.isNotEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Available Subtitles (${discoveredSubtitles.size})",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(6.dp))

                discoveredSubtitles.take(15).forEach { subItem ->
                    val isThisSelected = activeSubItem?.id == subItem.id && currentSubMode == GlobalPlayerManager.SubtitleMode.EXTERNAL_PROVIDER
                    SubtitleOptionRow(
                        title = "${subItem.languageName} (${subItem.languageCode.uppercase()}) • ${subItem.providerName}",
                        subtitle = subItem.title,
                        icon = Icons.Default.Subtitles,
                        isSelected = isThisSelected,
                        onClick = {
                            SubtitleManager.selectSubtitle(context, subItem)
                            GlobalPlayerManager.setSubtitleMode(GlobalPlayerManager.SubtitleMode.EXTERNAL_PROVIDER)
                            onDismiss()
                        }
                    )
                }
            } else if (!isSearchingSubs) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Tip: Enter the video code (e.g. DDHZ-007) above to search SubtitleCat, or load a local .SRT/.VTT file.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SubtitleOptionRow(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    isSelected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick),
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (enabled) 0.35f else 0.15f),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isSelected) MaterialTheme.colorScheme.primary
                       else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.4f),
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 15.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.45f)
                )
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.4f)
                )
            }
            if (isSelected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
