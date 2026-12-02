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
                            if (code == "en" || code == "hi") {
                                com.example.subtitle.LiveSubtitleEngine.setTargetLanguage(code)
                            }
                            if (customSearchInput.isNotBlank() && discoveredSubtitles.isEmpty()) {
                                SubtitleManager.searchCustomQuery(context, customSearchInput)
                            }
                        },
                        label = { Text(label, fontSize = 12.sp) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Real-Time On-Device AI Subtitles (SenseVoiceSmall + Silero VAD + ML Kit Translate)
            LiveAiSubtitlesControlSection(
                isSelectedMode = currentSubMode == GlobalPlayerManager.SubtitleMode.AI_LIVE_CAPTIONS,
                onActivateLiveMode = {
                    SubtitleManager.selectSubtitle(context, null)
                    GlobalPlayerManager.selectCaptionOption(null)
                    GlobalPlayerManager.setSubtitleMode(GlobalPlayerManager.SubtitleMode.AI_LIVE_CAPTIONS)
                }
            )

            Spacer(modifier = Modifier.height(14.dp))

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
                isSelected = currentSubMode == GlobalPlayerManager.SubtitleMode.OFF && selectedCaption == null && activeSubItem == null && !com.example.subtitle.LiveSubtitleEngine.isEnabled.collectAsState().value,
                onClick = {
                    com.example.subtitle.LiveSubtitleEngine.setEnabled(context, false)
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
                        currentSubMode != GlobalPlayerManager.SubtitleMode.EXTERNAL_PROVIDER &&
                        currentSubMode != GlobalPlayerManager.SubtitleMode.AI_LIVE_CAPTIONS
                    SubtitleOptionRow(
                        title = caption.languageName.ifBlank { "English Subtitle" },
                        subtitle = if (caption.languageCode.contains("auto", ignoreCase = true)) "Auto-generated" else "Official Caption (${caption.format.uppercase()})",
                        icon = Icons.Default.Subtitles,
                        isSelected = isThisSelected,
                        onClick = {
                            com.example.subtitle.LiveSubtitleEngine.setEnabled(context, false)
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
                            com.example.subtitle.LiveSubtitleEngine.setEnabled(context, false)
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
private fun LiveAiSubtitlesControlSection(
    isSelectedMode: Boolean,
    onActivateLiveMode: () -> Unit
) {
    val context = LocalContext.current
    val downloadState by com.example.subtitle.ModelManager.downloadState.collectAsState()
    val storageBytes by com.example.subtitle.ModelManager.storageBytesUsed.collectAsState()
    val isLiveEnabled by com.example.subtitle.LiveSubtitleEngine.isEnabled.collectAsState()
    val sourceLang by com.example.subtitle.LiveSubtitleEngine.sourceLanguage.collectAsState()
    val targetLang by com.example.subtitle.LiveSubtitleEngine.targetLanguage.collectAsState()
    val displayMode by com.example.subtitle.LiveSubtitleEngine.displayMode.collectAsState()
    val fontSizeSp by com.example.subtitle.LiveSubtitleEngine.fontSizeSp.collectAsState()

    LaunchedEffect(Unit) {
        com.example.subtitle.ModelManager.refreshStatus(context)
    }

    val sourceOptions = remember {
        listOf(
            "auto" to "Auto",
            "ja" to "Japanese (JP)",
            "zh" to "Chinese (CN)",
            "ko" to "Korean (KR)"
        )
    }
    val targetOptions = remember {
        listOf(
            "en" to "English (EN)",
            "hi" to "Hindi (HI)"
        )
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isLiveEnabled || isSelectedMode)
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        else
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (isLiveEnabled || isSelectedMode)
                MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            else
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("player_live_ai_subtitles_section")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = "Real-Time AI Subtitles",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Live On-Device AI Subtitles",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Real-time JP/CN/KR speech → EN/HI translation (Offline & Uncensored)",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                when (downloadState) {
                    is com.example.subtitle.ModelManager.DownloadState.Installed -> {
                        Switch(
                            checked = isLiveEnabled,
                            onCheckedChange = { enabled ->
                                com.example.subtitle.LiveSubtitleEngine.setEnabled(context, enabled)
                                if (enabled) {
                                    onActivateLiveMode()
                                }
                            },
                            modifier = Modifier.testTag("player_toggle_live_ai_subtitles")
                        )
                    }
                    else -> {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)
                        ) {
                            Text(
                                text = com.example.subtitle.ModelManager.formatBytes(storageBytes),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            when (val state = downloadState) {
                is com.example.subtitle.ModelManager.DownloadState.NotInstalled -> {
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = { com.example.subtitle.ModelManager.startDownloadAllModels(context) },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .testTag("sheet_install_ai_models_btn")
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Install On-Device AI Models (~260 MB)", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                is com.example.subtitle.ModelManager.DownloadState.Downloading -> {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "${state.statusText} (${(state.progressFraction * 100).toInt()}%)",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { state.progressFraction.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                    )
                }

                is com.example.subtitle.ModelManager.DownloadState.Error -> {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = state.message,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { com.example.subtitle.ModelManager.startDownloadAllModels(context) },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Retry Model Download", fontSize = 12.sp)
                    }
                }

                is com.example.subtitle.ModelManager.DownloadState.Installed -> {
                    Spacer(modifier = Modifier.height(10.dp))
                    // Source audio language chips
                    Text(
                        text = "Spoken Video Language:",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        sourceOptions.forEach { (code, label) ->
                            FilterChip(
                                selected = sourceLang == code,
                                onClick = { com.example.subtitle.LiveSubtitleEngine.setSourceLanguage(context, code) },
                                label = { Text(label, fontSize = 11.sp) }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    // Target translation language + display mode
                    Text(
                        text = "Translate To & Display Style:",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        targetOptions.forEach { (code, label) ->
                            FilterChip(
                                selected = targetLang == code,
                                onClick = {
                                    com.example.subtitle.LiveSubtitleEngine.setTargetLanguage(code)
                                    GlobalPlayerManager.setTargetCaptionLanguage(code)
                                },
                                label = { Text(label, fontSize = 11.sp) }
                            )
                        }
                        com.example.subtitle.LiveSubtitleEngine.DisplayMode.entries.forEach { mode ->
                            FilterChip(
                                selected = displayMode == mode,
                                onClick = { com.example.subtitle.LiveSubtitleEngine.setDisplayMode(mode) },
                                label = { Text(mode.label, fontSize = 11.sp) }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Font Size: ${fontSizeSp.toInt()}sp",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = { com.example.subtitle.LiveSubtitleEngine.setFontSizeSp(fontSizeSp - 2f) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("A-", fontSize = 12.sp)
                            }
                            TextButton(
                                onClick = { com.example.subtitle.LiveSubtitleEngine.setFontSizeSp(fontSizeSp + 2f) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("A+", fontSize = 12.sp)
                            }
                            TextButton(
                                onClick = {
                                    com.example.subtitle.ModelManager.deleteAllModels(context)
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "Delete (${com.example.subtitle.ModelManager.formatBytes(state.totalBytesOnDisk)})",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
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
