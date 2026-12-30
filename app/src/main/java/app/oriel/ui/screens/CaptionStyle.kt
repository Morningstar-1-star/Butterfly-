package app.oriel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.oriel.data.CaptionColor
import app.oriel.data.CaptionLook
import app.oriel.data.CaptionSize
import app.oriel.ui.components.ChipFlow
import app.oriel.ui.components.ChoiceChip
import app.oriel.ui.components.SheetUnfold
import app.oriel.ui.player.CaptionText

/** How captions look, chosen under one that looks it, on a picture with light and dark in it. */
@Composable
internal fun CaptionStyle(p: SettingsPage) {
    val s = p.s
    val plain = s.captionSize == CaptionSize.NORMAL && s.captionLook == CaptionLook.PLATE && s.captionColor == CaptionColor.WHITE
    SheetUnfold("Caption style", if (plain) "Standard" else listOf(s.captionSize.label, s.captionLook.label, s.captionColor.label).joinToString(", ")) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(18.dp)).background(PICTURE), contentAlignment = Alignment.BottomCenter) {
                CaptionText("This is how captions look", s.captionSize, s.captionLook, s.captionColor, Modifier.padding(horizontal = 16.dp, vertical = 14.dp))
            }
            ChipFlow { CaptionSize.entries.forEach { o -> ChoiceChip(o.label, o == s.captionSize) { p.set { it.copy(captionSize = o) } } } }
            ChipFlow { CaptionLook.entries.forEach { o -> ChoiceChip(o.label, o == s.captionLook) { p.set { it.copy(captionLook = o) } } } }
            ChipFlow { CaptionColor.entries.forEach { o -> ChoiceChip(o.label, o == s.captionColor) { p.set { it.copy(captionColor = o) } } } }
        }
    }
}

private val PICTURE = Brush.linearGradient(listOf(Color(0xFF24344D), Color(0xFF9C6B4E), Color(0xFFF1D9B0)))
