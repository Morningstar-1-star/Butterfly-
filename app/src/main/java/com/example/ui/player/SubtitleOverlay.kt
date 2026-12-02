package com.example.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.subtitle.LiveSubtitleEngine

@Composable
fun SubtitleOverlay(modifier: Modifier = Modifier) {
    val subtitleMode by GlobalPlayerManager.subtitleMode.collectAsState()
    val bilibiliOrigText by GlobalPlayerManager.currentActiveSubtitleText.collectAsState()
    val bilibiliTransText by GlobalPlayerManager.currentActiveTranslatedText.collectAsState()
    val extOrigText by com.example.subtitles.SubtitleManager.currentActiveOriginalText.collectAsState()
    val extTransText by com.example.subtitles.SubtitleManager.currentActiveTranslatedText.collectAsState()

    val isLiveAiEnabled by LiveSubtitleEngine.isEnabled.collectAsState()
    val liveAiCue by LiveSubtitleEngine.currentCue.collectAsState()
    val liveAiStatus by LiveSubtitleEngine.engineStatusText.collectAsState()
    val liveDisplayMode by LiveSubtitleEngine.displayMode.collectAsState()
    val fontSize by LiveSubtitleEngine.fontSizeSp.collectAsState()
    val bgOpacity by LiveSubtitleEngine.bgOpacity.collectAsState()

    if (subtitleMode == GlobalPlayerManager.SubtitleMode.OFF && !isLiveAiEnabled) return

    val isLiveModeActive = subtitleMode == GlobalPlayerManager.SubtitleMode.AI_LIVE_CAPTIONS ||
            (isLiveAiEnabled && extOrigText.isBlank() && bilibiliOrigText.isBlank())

    val (origText, transText) = when {
        isLiveModeActive -> {
            if (liveAiCue.originalText.isNotBlank() || liveAiCue.translatedText.isNotBlank()) {
                Pair(liveAiCue.originalText, liveAiCue.translatedText)
            } else if (liveAiStatus.isNotBlank()) {
                Pair("", liveAiStatus)
            } else {
                Pair("", "")
            }
        }
        subtitleMode == GlobalPlayerManager.SubtitleMode.BILIBILI_ORIGINAL -> Pair(bilibiliOrigText, "")
        subtitleMode == GlobalPlayerManager.SubtitleMode.BILIBILI_TRANSLATED -> Pair(bilibiliOrigText, bilibiliTransText)
        subtitleMode == GlobalPlayerManager.SubtitleMode.EXTERNAL_PROVIDER -> Pair(
            extOrigText.ifBlank { bilibiliOrigText },
            extTransText.ifBlank { bilibiliTransText }
        )
        else -> Pair("", "")
    }

    val hasContent = origText.isNotBlank() || transText.isNotBlank()
    val isPositionTop = false
    val showDual = liveDisplayMode == LiveSubtitleEngine.DisplayMode.DUAL
    val showOriginalOnly = subtitleMode == GlobalPlayerManager.SubtitleMode.BILIBILI_ORIGINAL ||
            liveDisplayMode == LiveSubtitleEngine.DisplayMode.ORIGINAL_ONLY

    AnimatedVisibility(
        visible = hasContent,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = if (isPositionTop) 60.dp else 36.dp),
            contentAlignment = if (isPositionTop) Alignment.TopCenter else Alignment.BottomCenter
        ) {
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black.copy(alpha = bgOpacity))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val isDualTextDifferent = origText.isNotBlank() &&
                        transText.isNotBlank() &&
                        !origText.trim().equals(transText.trim(), ignoreCase = true)

                if (transText.isNotBlank() && !showOriginalOnly) {
                    OutlinedSubtitleText(
                        text = transText,
                        fontSize = fontSize
                    )
                }
                if (origText.isNotBlank() && (showOriginalOnly || (showDual && isDualTextDifferent) || transText.isBlank())) {
                    if (transText.isNotBlank() && !showOriginalOnly && isDualTextDifferent) {
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                    OutlinedSubtitleText(
                        text = origText,
                        fontSize = fontSize * 0.88f,
                        fontWeight = FontWeight.SemiBold,
                        textColor = if (showDual && isDualTextDifferent) Color(0xFFE0E0E0) else Color.White
                    )
                }
            }
        }
    }
}

@Composable
private fun OutlinedSubtitleText(
    text: String,
    fontSize: Float,
    fontWeight: FontWeight = FontWeight.Bold,
    textColor: Color = Color.White,
    modifier: Modifier = Modifier
) {
    Box(contentAlignment = Alignment.Center, modifier = modifier) {
        Text(
            text = text,
            style = androidx.compose.ui.text.TextStyle(
                fontSize = fontSize.sp,
                fontWeight = fontWeight,
                textAlign = TextAlign.Center,
                lineHeight = (fontSize * 1.25f).sp,
                color = Color.Black,
                drawStyle = androidx.compose.ui.graphics.drawscope.Stroke(
                    width = 4.5f,
                    join = androidx.compose.ui.graphics.StrokeJoin.Round
                )
            )
        )
        Text(
            text = text,
            style = androidx.compose.ui.text.TextStyle(
                fontSize = fontSize.sp,
                fontWeight = fontWeight,
                textAlign = TextAlign.Center,
                lineHeight = (fontSize * 1.25f).sp,
                color = textColor
            )
        )
    }
}
