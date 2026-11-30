package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.model.VideoItem
import com.example.ui.MainViewModel
import com.example.util.SmartTagExtractor

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: MainViewModel,
    onSelectVideo: (VideoItem) -> Unit,
    modifier: Modifier = Modifier,
    onBackClick: (() -> Unit)? = null,
    topPadding: androidx.compose.ui.unit.Dp = 0.dp,
    bottomPadding: androidx.compose.ui.unit.Dp = 80.dp
) {
    val savedList by viewModel.watchLaterList.collectAsState()
    val userVideoStates by viewModel.userVideoStates.collectAsState()
    val smartSearchState by viewModel.smartSearchState.collectAsState()
    val isAiTaggingInProgress by viewModel.isAiTaggingInProgress.collectAsState()
    val firebaseUser by viewModel.firebaseUser.collectAsState()
    val batchProgress by com.example.util.SavedVideoTagEnricher.batchProgress.collectAsState()
    
    // Resolve real TMDB posters for saved items that have fallback images (Movie/Series only)
    val processedPosterItemIds = remember { mutableSetOf<String>() }
    LaunchedEffect(savedList) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            savedList.forEach { item ->
                val uniqueKey = "${item.providerId}_${item.id}"
                if (!processedPosterItemIds.contains(uniqueKey)) {
                    processedPosterItemIds.add(uniqueKey)
                    if (!com.example.util.TMDBHelper.isWebOrAdultProvider(item.providerId)) {
                        if (item.thumbnailUrl.isNullOrBlank() || item.thumbnailUrl?.contains("unsplash.com") == true) {
                            val realPoster = com.example.util.TMDBHelper.resolveRealPoster(item.title, item.providerId)
                            if (!realPoster.isNullOrBlank() && realPoster != item.thumbnailUrl) {
                                val updated = item.copy(thumbnailUrl = realPoster)
                                viewModel.addToWatchLater(updated)
                            }
                        }
                    }
                }
            }
        }
    }

    var searchQuery by remember { mutableStateOf("") }
    var isAiSearchMode by remember { mutableStateOf(false) }
    var selectedTagKey by remember { mutableStateOf("all") }
    var sortOrder by remember { mutableStateOf("Date added (newest)") }
    var showSortMenu by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }
    var showBottomSheet by remember { mutableStateOf(false) }

    // Feature B: Dynamic Watch-Later Smart Filter Chips computed purely from local cache (0 extra Firestore reads)
    val dynamicFilterChips = remember(savedList, userVideoStates) {
        val result = mutableListOf<Triple<String, String, Int>>() // (key, label, count)
        result.add(Triple("all", "All", savedList.size))

        val quickCount = savedList.count { v ->
            val mins = if (v.durationSeconds > 0) (v.durationSeconds / 60).toInt()
            else userVideoStates[v.id]?.tags?.estimatedMinutes ?: 0
            mins in 1..9
        }
        result.add(Triple("duration:quick", "⚡ Quick (<10m)", quickCount))

        val deepDiveCount = savedList.count { v ->
            val mins = if (v.durationSeconds > 0) (v.durationSeconds / 60).toInt()
            else userVideoStates[v.id]?.tags?.estimatedMinutes ?: 0
            mins >= 20
        }
        result.add(Triple("duration:deep", "🎯 Deep Dives (>20m)", deepDiveCount))

        // Auto-generated Gemini AI category chips
        val categoryCounts = mutableMapOf<String, Int>()
        val subtopicCounts = mutableMapOf<String, Int>()
        savedList.forEach { v ->
            val aiTags = userVideoStates[v.id]?.tags
            if (aiTags != null) {
                if (aiTags.category.isNotBlank()) {
                    categoryCounts[aiTags.category.trim()] = (categoryCounts[aiTags.category.trim()] ?: 0) + 1
                }
                aiTags.subtopics.forEach { sub ->
                    val clean = sub.trim()
                    if (clean.isNotBlank()) {
                        subtopicCounts[clean] = (subtopicCounts[clean] ?: 0) + 1
                    }
                }
            }
        }
        categoryCounts.entries.sortedByDescending { it.value }.take(6).forEach { (cat, count) ->
            result.add(Triple("ai_cat:${cat.lowercase()}", "✨ $cat", count))
        }
        subtopicCounts.entries.sortedByDescending { it.value }.take(5).forEach { (sub, count) ->
            if (categoryCounts.keys.none { it.equals(sub, ignoreCase = true) }) {
                result.add(Triple("ai_sub:${sub.lowercase()}", "#$sub", count))
            }
        }

        // Merge fallback rule-based chips for videos not yet AI-tagged
        SmartTagExtractor.buildSmartTagChips(savedList)
            .filter { it.key != "all" }
            .forEach { chip ->
                if (result.none { it.second.contains(chip.label, ignoreCase = true) }) {
                    result.add(Triple(chip.key, "${chip.emoji} ${chip.label}", chip.count))
                }
            }
        result
    }

    // Filtered & Sorted Video List (Local-first, or Gemini AI Smart Search results when active)
    val filteredList = remember(savedList, userVideoStates, searchQuery, selectedTagKey, sortOrder, isAiSearchMode, smartSearchState) {
        if (isAiSearchMode && searchQuery.isNotBlank() && smartSearchState is com.example.firebase.AiUiState.Success) {
            return@remember (smartSearchState as com.example.firebase.AiUiState.Success<List<VideoItem>>).data
        }

        val list = savedList.filter { video ->
            val aiTags = userVideoStates[video.id]?.tags
            val mins = if (video.durationSeconds > 0) (video.durationSeconds / 60).toInt()
            else aiTags?.estimatedMinutes ?: 0

            val matchesQuery = searchQuery.isBlank() ||
                video.title.contains(searchQuery, ignoreCase = true) ||
                video.uploaderName.contains(searchQuery, ignoreCase = true) ||
                video.tags.any { it.contains(searchQuery, ignoreCase = true) } ||
                (aiTags != null && aiTags.allTagKeys().any { it.contains(searchQuery, ignoreCase = true) }) ||
                SmartTagExtractor.extractTags(video).any {
                    it.displayName.contains(searchQuery, ignoreCase = true) ||
                    it.category.contains(searchQuery, ignoreCase = true)
                }

            val matchesTag = when {
                selectedTagKey == "all" -> true
                selectedTagKey == "duration:quick" -> mins in 1..9
                selectedTagKey == "duration:deep" -> mins >= 20
                selectedTagKey.startsWith("ai_cat:") -> {
                    val target = selectedTagKey.removePrefix("ai_cat:")
                    aiTags?.category?.equals(target, ignoreCase = true) == true
                }
                selectedTagKey.startsWith("ai_sub:") -> {
                    val target = selectedTagKey.removePrefix("ai_sub:")
                    aiTags?.subtopics?.any { it.equals(target, ignoreCase = true) } == true
                }
                else -> SmartTagExtractor.matchesTag(video, selectedTagKey)
            }

            matchesQuery && matchesTag
        }

        when (sortOrder) {
            "Date added (oldest)" -> list.reversed()
            "Title (A-Z)" -> list.sortedBy { it.title.lowercase() }
            "Duration (longest)" -> list.sortedByDescending { it.durationSeconds }
            else -> list // Date added (newest)
        }
    }

    val distinctFilteredList = remember(filteredList) {
        filteredList.distinctBy { "${it.providerId}_${it.id}" }
    }

    val firstVideoThumb = savedList.firstOrNull()?.thumbnailUrl

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0F0F0F))
    ) {
        LazyColumn(
            contentPadding = PaddingValues(bottom = bottomPadding + 32.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            // 1. YOUTUBE QUEUE / WATCH LATER HERO HEADER
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(310.dp)
                ) {
                    // Background Hero Image / Ambient Blur
                    if (!firstVideoThumb.isNullOrBlank()) {
                        val heroContext = androidx.compose.ui.platform.LocalContext.current
                        val heroThumbReq = remember(firstVideoThumb, heroContext) {
                            com.example.util.ThumbnailOptimizer.buildThumbnailRequest(
                                context = heroContext,
                                url = firstVideoThumb,
                                crossfadeMillis = 80,
                                preferCompact = false
                            )
                        }
                        AsyncImage(
                            model = heroThumbReq ?: firstVideoThumb,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    
                    // Dark Gradient Overlay matching YouTube Watch Later
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Black.copy(alpha = 0.35f),
                                        Color.Black.copy(alpha = 0.75f),
                                        Color(0xFF0F0F0F)
                                    )
                                )
                            )
                    )

                    // Hero Content Box
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        // Top Nav Bar inside Header (YouTube style top bar)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (onBackClick != null) {
                                    IconButton(onClick = onBackClick) {
                                        Icon(
                                            imageVector = Icons.Default.ArrowBack,
                                            contentDescription = "Back",
                                            tint = Color.White
                                        )
                                    }
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.WatchLater,
                                        contentDescription = null,
                                        tint = Color(0xFFFF0000),
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Watch later",
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                }
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { /* Cast on TV */ showBottomSheet = true }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Cast,
                                        contentDescription = "Cast",
                                        tint = Color.White
                                    )
                                }
                                IconButton(onClick = { showAddDialog = true }) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = "Add Content",
                                        tint = Color.White
                                    )
                                }
                                IconButton(onClick = { showBottomSheet = true }) {
                                    Icon(
                                        imageVector = Icons.Default.MoreVert,
                                        contentDescription = "Menu",
                                        tint = Color.White
                                    )
                                }
                            }
                        }

                        // Hero Info & Action Buttons
                        Column {
                            // Title
                            Text(
                                text = "Watch later",
                                fontSize = 28.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(4.dp))

                            // Author Name
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFFFFD600)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "L",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.Black
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Lucifer",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                            }

                            Spacer(modifier = Modifier.height(4.dp))

                            // Stats Subtitle
                            Text(
                                text = "${savedList.size} videos • Private • Updated today",
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.7f)
                            )

                            Spacer(modifier = Modifier.height(16.dp))

                            // Action Buttons Row: [ ▶ Play all ]  [ 🔀 Shuffle ]  [ ⬇ ]
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // Play All Button
                                Button(
                                    onClick = {
                                        savedList.firstOrNull()?.let { onSelectVideo(it) }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(42.dp),
                                    shape = RoundedCornerShape(21.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color.White,
                                        contentColor = Color.Black
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PlayArrow,
                                        contentDescription = null,
                                        tint = Color.Black,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Play all",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
                                    )
                                }

                                Spacer(modifier = Modifier.width(10.dp))

                                // Shuffle Button
                                Button(
                                    onClick = {
                                        if (savedList.isNotEmpty()) {
                                            val randomVideo = savedList.shuffled().first()
                                            onSelectVideo(randomVideo)
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(42.dp),
                                    shape = RoundedCornerShape(21.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color.White.copy(alpha = 0.2f),
                                        contentColor = Color.White
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Shuffle,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Shuffle",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        color = Color.White
                                    )
                                }

                                Spacer(modifier = Modifier.width(8.dp))

                                // Download/Add Icon Button
                                IconButton(
                                    onClick = { showAddDialog = true },
                                    modifier = Modifier
                                        .size(42.dp)
                                        .background(Color.White.copy(alpha = 0.15f), CircleShape)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.FileDownload,
                                        contentDescription = "Save",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2. SORT DROPDOWN & SEARCH INPUT BAR
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    // Sort dropdown button
                    Box {
                        Row(
                            modifier = Modifier
                                .clickable { showSortMenu = true }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = sortOrder,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White.copy(alpha = 0.9f)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = "Sort",
                                tint = Color.White.copy(alpha = 0.9f),
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        DropdownMenu(
                            expanded = showSortMenu,
                            onDismissRequest = { showSortMenu = false },
                            modifier = Modifier.background(Color(0xFF212121))
                        ) {
                            listOf(
                                "Date added (newest)",
                                "Date added (oldest)",
                                "Title (A-Z)",
                                "Duration (longest)"
                            ).forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option, color = Color.White) },
                                    onClick = {
                                        sortOrder = option
                                        showSortMenu = false
                                    }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Hybrid Local + Gemini AI Smart Search bar
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                            shape = RoundedCornerShape(21.dp),
                            color = Color(0xFF222222),
                            border = BorderStroke(
                                1.dp,
                                if (isAiSearchMode) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.12f)
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (isAiSearchMode) Icons.Default.AutoAwesome else Icons.Default.Search,
                                    contentDescription = "Search",
                                    tint = if (isAiSearchMode) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.65f),
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Box(
                                    modifier = Modifier.weight(1f),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            text = if (isAiSearchMode) "Ask AI (e.g. short Android tutorial)..." else "Search Watch later...",
                                            fontSize = 13.sp,
                                            color = Color.White.copy(alpha = 0.45f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    androidx.compose.foundation.text.BasicTextField(
                                        value = searchQuery,
                                        onValueChange = {
                                            searchQuery = it
                                            if (it.isBlank()) viewModel.clearSmartLibrarySearch()
                                        },
                                        singleLine = true,
                                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                            imeAction = androidx.compose.ui.text.input.ImeAction.Search
                                        ),
                                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                                            onSearch = {
                                                if (isAiSearchMode && searchQuery.isNotBlank()) {
                                                    viewModel.runSmartLibrarySearch(searchQuery)
                                                }
                                            }
                                        ),
                                        textStyle = androidx.compose.ui.text.TextStyle(
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Normal
                                        ),
                                        cursorBrush = androidx.compose.ui.graphics.SolidColor(Color.White),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (searchQuery.isNotBlank()) {
                                    if (isAiSearchMode) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(MaterialTheme.colorScheme.primary)
                                                .clickable { viewModel.runSmartLibrarySearch(searchQuery) }
                                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Text(
                                                text = "Ask",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimary
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(6.dp))
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape)
                                            .background(Color.White.copy(alpha = 0.12f))
                                            .clickable {
                                                searchQuery = ""
                                                viewModel.clearSmartLibrarySearch()
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Clear",
                                            tint = Color.White.copy(alpha = 0.85f),
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Toggle AI Smart Search across Watch Later + Likes + History
                        Surface(
                            onClick = {
                                isAiSearchMode = !isAiSearchMode
                                if (isAiSearchMode && searchQuery.isNotBlank()) {
                                    viewModel.runSmartLibrarySearch(searchQuery)
                                } else if (!isAiSearchMode) {
                                    viewModel.clearSmartLibrarySearch()
                                }
                            },
                            shape = RoundedCornerShape(21.dp),
                            color = if (isAiSearchMode) MaterialTheme.colorScheme.primary else Color(0xFF242424),
                            border = BorderStroke(
                                1.dp,
                                if (isAiSearchMode) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.16f)
                            ),
                            modifier = Modifier.height(42.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = "Toggle AI Smart Search",
                                    tint = if (isAiSearchMode) MaterialTheme.colorScheme.onPrimary else Color(0xFFFFD600),
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "AI",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isAiSearchMode) MaterialTheme.colorScheme.onPrimary else Color.White
                                )
                            }
                        }
                    }

                    // AI Smart Search Loading / Error / Status Banner
                    if (isAiSearchMode) {
                        when (val sState = smartSearchState) {
                            is com.example.firebase.AiUiState.Loading -> {
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "Searching Watch Later, Likes & History with Gemini AI...",
                                        fontSize = 11.sp,
                                        color = Color.White.copy(alpha = 0.78f)
                                    )
                                }
                            }
                            is com.example.firebase.AiUiState.Error -> {
                                Spacer(modifier = Modifier.height(8.dp))
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = sState.message,
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(onClick = { viewModel.runSmartLibrarySearch(searchQuery) }) {
                                            Text("Retry", fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                            is com.example.firebase.AiUiState.Success -> {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "✨ AI Smart Search • ${sState.data.size} matches across Watch Later, Likes & History",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                )
                            }
                            com.example.firebase.AiUiState.Idle -> {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "✨ AI mode searches Watch Later, Liked videos & History in natural language",
                                    fontSize = 11.sp,
                                    color = Color.White.copy(alpha = 0.6f),
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                )
                            }
                        }
                    }

                    if (isAiTaggingInProgress) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 4.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.5.dp,
                                color = Color(0xFFFFD600)
                            )
                            Text(
                                text = "Gemini AI is auto-tagging your saved videos...",
                                fontSize = 11.sp,
                                color = Color(0xFFFFD600)
                            )
                        }
                    }

                    if (batchProgress.isRunning && batchProgress.totalCount > 0) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFF1E1E1E),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.1f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Tagging ${batchProgress.processedCount}/${batchProgress.totalCount} saved videos...",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFFFFD600)
                                    )
                                    Text(
                                        text = batchProgress.currentTitle.take(24),
                                        fontSize = 10.sp,
                                        color = Color.White.copy(alpha = 0.6f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                LinearProgressIndicator(
                                    progress = {
                                        (batchProgress.processedCount.toFloat() / batchProgress.totalCount.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                                    },
                                    color = Color(0xFFFFD600),
                                    trackColor = Color.White.copy(alpha = 0.12f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                )
                            }
                        }
                    }
                }
            }

            // 3. DYNAMIC WATCH-LATER SMART FILTER CHIPS BAR (All, Quick <10m, Deep Dives >20m, AI Categories & Subtopics)
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(dynamicFilterChips, key = { it.first }) { (chipKey, chipLabel, chipCount) ->
                        val isSelected = selectedTagKey.equals(chipKey, ignoreCase = true)

                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) Color.White else Color(0xFF242424),
                            border = if (isSelected) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                            modifier = Modifier
                                .height(32.dp)
                                .clickable {
                                    selectedTagKey = if (isSelected && chipKey != "all") "all" else chipKey
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = chipLabel,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) Color.Black else Color.White
                                )
                                if (chipKey != "all" && chipCount > 0) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(
                                                if (isSelected) Color.Black.copy(alpha = 0.12f)
                                                else Color.White.copy(alpha = 0.15f)
                                            )
                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                    ) {
                                        Text(
                                            text = "$chipCount",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isSelected) Color.Black else Color.White.copy(alpha = 0.9f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. VIDEO ITEMS LISTING
            if (filteredList.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Outlined.VideoLibrary,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.4f),
                                modifier = Modifier.size(48.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = if (searchQuery.isNotBlank() || selectedTagKey != "all") 
                                    "No videos matching criteria" 
                                else "Your Watch Later list is empty",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Tap '+' to search or add videos to Watch Later.",
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.6f)
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(
                                onClick = { showAddDialog = true },
                                shape = RoundedCornerShape(18.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF0000))
                            ) {
                                Icon(imageVector = Icons.Default.Add, contentDescription = null, tint = Color.White)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Add Video", color = Color.White)
                            }
                        }
                    }
                }
            } else {
                items(
                    items = distinctFilteredList,
                    key = { "${it.providerId}_${it.id}" },
                    contentType = { "library_video_item" }
                ) { video ->
                    val videoState = userVideoStates[video.id]
                    val flowProgress by remember(video.id) {
                        viewModel.watchProgressMap.map { it[video.id] ?: 0f }.distinctUntilChanged()
                    }.collectAsState(initial = viewModel.watchProgressMap.value[video.id] ?: 0f)
                    val progressFrac = maxOf(
                        (videoState?.watchProgress ?: 0) / 100f,
                        flowProgress
                    )
                    YouTubePlaylistListItem(
                        video = video,
                        watchProgressFraction = progressFrac,
                        aiTags = videoState?.tags,
                        onClick = { onSelectVideo(video) },
                        onDelete = { viewModel.removeFromWatchLater(video) },
                        onTagClick = { tagKey ->
                            selectedTagKey = tagKey
                        }
                    )
                }
            }
        }
    }

    // YOUTUBE WATCH LATER OPTIONS BOTTOM SHEET
    if (showBottomSheet) {
        ModalBottomSheet(
            onDismissRequest = { showBottomSheet = false },
            containerColor = Color(0xFF212121),
            contentColor = Color.White
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Re-scan Smart Tags
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            viewModel.rescanSavedVideoTags()
                            showBottomSheet = false
                        }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = Color(0xFFFFD600),
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Text(
                        text = "Re-scan Smart Tags (Enrich Metadata)",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White
                    )
                }

                // Remove watched videos
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            viewModel.removeWatchedFromWatchLater()
                            showBottomSheet = false
                        }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RemoveCircleOutline,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Text(
                        text = "Remove watched videos",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White
                    )
                }

                // Watch on TV
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            showBottomSheet = false
                        }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Cast,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Text(
                        text = "Watch on TV",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White
                    )
                }

                // Help & feedback
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            showBottomSheet = false
                        }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.HelpOutline,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Text(
                        text = "Help & feedback",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }

    // ADD CONTENT TO LIBRARY DIALOG
    if (showAddDialog) {
        AddContentDialog(
            viewModel = viewModel,
            onDismiss = { showAddDialog = false },
            onAddVideo = { video ->
                viewModel.addToWatchLater(video)
                showAddDialog = false
            }
        )
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun YouTubePlaylistListItem(
    video: VideoItem,
    watchProgressFraction: Float = 0f,
    aiTags: com.example.firebase.AiVideoTags? = null,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    onTagClick: ((String) -> Unit)? = null
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val thumbRequest = remember(video.thumbnailUrl) {
        com.example.util.ThumbnailOptimizer.buildThumbnailRequest(context, video.thumbnailUrl, preferCompact = true)
    }

    // Extract smart tags from stored classification for this video
    val tags = remember(video.id, video.primaryCategory, video.subcategory, video.tags) {
        SmartTagExtractor.extractTags(video, maxTags = 4)
    }

    // Duration text calculation
    val durationText = remember(video.durationSeconds) {
        if (video.durationSeconds <= 0) ""
        else {
            val hours = video.durationSeconds / 3600
            val minutes = (video.durationSeconds % 3600) / 60
            val secs = video.durationSeconds % 60
            if (hours > 0) {
                String.format("%d:%02d:%02d", hours, minutes, secs)
            } else {
                String.format("%d:%02d", minutes, secs)
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top
    ) {
        // Thumbnail Box (16:9 format)
        Box(
            modifier = Modifier
                .width(136.dp)
                .height(78.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF212121))
        ) {
            if (thumbRequest != null) {
                AsyncImage(
                    model = thumbRequest,
                    contentDescription = video.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF2A2A2A)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.5f)
                    )
                }
            }

            // Duration Badge bottom right
            if (durationText.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .background(Color.Black.copy(alpha = 0.85f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = durationText,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }

            // Subtle resume progress bar on thumbnail
            if (watchProgressFraction > 0f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.55f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(watchProgressFraction.coerceIn(0.02f, 1f))
                            .background(Color(0xFFFF1744))
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        // Right Info Column: Title, Channel, Smart Tags
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(top = 2.dp)
        ) {
            // Title
            Text(
                text = video.title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 18.sp
            )

            Spacer(modifier = Modifier.height(4.dp))

            // Channel Name / Views / Time
            Text(
                text = video.uploaderName,
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.65f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            // Gemini AI Auto-Tags (category + subtopics + vibe)
            if (aiTags != null && (aiTags.category.isNotBlank() || aiTags.subtopics.isNotEmpty())) {
                Spacer(modifier = Modifier.height(5.dp))
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (aiTags.category.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                            modifier = Modifier.clickable {
                                onTagClick?.invoke("ai_cat:${aiTags.category.lowercase()}")
                            }
                        ) {
                            Text(
                                text = "✨ ${aiTags.category}",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    aiTags.subtopics.take(2).forEach { sub ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.clickable {
                                onTagClick?.invoke("ai_sub:${sub.lowercase()}")
                            }
                        ) {
                            Text(
                                text = sub,
                                fontSize = 10.sp,
                                color = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (aiTags.vibe.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color.White.copy(alpha = 0.08f)
                        ) {
                            Text(
                                text = aiTags.vibe,
                                fontSize = 10.sp,
                                color = Color(0xFFFFD600),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            } else if (tags.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    tags.take(3).forEach { tag ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color(0xFF2B2B2B),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                            modifier = Modifier.clickable { onTagClick?.invoke(tag.category) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${tag.emoji} ${tag.displayName}",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White.copy(alpha = 0.9f)
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3-Dots overflow menu button
        IconButton(
            onClick = onDelete,
            modifier = Modifier
                .size(32.dp)
                .padding(top = 2.dp)
        ) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = "Options",
                tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddContentDialog(
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    onAddVideo: (VideoItem) -> Unit
) {
    var searchTitle by remember { mutableStateOf("") }
    var customPosterUrl by remember { mutableStateOf("") }

    val searchResults by viewModel.searchResults.collectAsState()
    val isSearching by viewModel.isSearching.collectAsState()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null,
                    tint = Color(0xFFFF0000)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Add to Watch Later", fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = searchTitle,
                    onValueChange = {
                        searchTitle = it
                        if (it.length >= 2) {
                            viewModel.performSearch(it)
                        }
                    },
                    label = { Text("Search Video / Title") },
                    placeholder = { Text("e.g. Trump, Tesla, Podcast, Trailer...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (isSearching) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    }
                } else if (searchResults.isNotEmpty() && searchTitle.isNotBlank()) {
                    Text("Search Results:", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(searchResults.take(6), key = { "${it.providerId}_${it.id}" }) { res ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                    .clickable { onAddVideo(res) }
                                    .padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                ) {
                                    if (!res.thumbnailUrl.isNullOrEmpty()) {
                                        val resContext = androidx.compose.ui.platform.LocalContext.current
                                        val resThumbReq = remember(res.thumbnailUrl, resContext) {
                                            com.example.util.ThumbnailOptimizer.buildThumbnailRequest(
                                                context = resContext,
                                                url = res.thumbnailUrl,
                                                crossfadeMillis = 80,
                                                preferCompact = true
                                            )
                                        }
                                        AsyncImage(
                                            model = resThumbReq ?: res.thumbnailUrl,
                                            contentDescription = null,
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Crop
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = res.title,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = res.uploaderName,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = "Add",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                Text("Or custom entry URL/Title:", fontSize = 12.sp, fontWeight = FontWeight.Bold)

                OutlinedTextField(
                    value = customPosterUrl,
                    onValueChange = { customPosterUrl = it },
                    label = { Text("Poster Image URL (Optional)") },
                    placeholder = { Text("https://...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (searchTitle.isNotBlank()) {
                        val customItem = VideoItem(
                            id = "custom_${System.currentTimeMillis()}",
                            title = searchTitle.trim(),
                            uploaderName = "Custom Video",
                            thumbnailUrl = customPosterUrl.trim().ifBlank { "https://images.unsplash.com/photo-1534447677768-be436bb09401?w=600&auto=format&fit=crop&q=80" },
                            providerId = "custom"
                        )
                        onAddVideo(customItem)
                    }
                },
                enabled = searchTitle.isNotBlank()
            ) {
                Text("Add Entry")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
