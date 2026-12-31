package app.oriel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.dp
import app.oriel.core.model.Channel
import app.oriel.data.Bell
import app.oriel.data.NotificationRules
import app.oriel.ui.components.LocalSheetClose
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.OrielSheet
import app.oriel.ui.components.SheetActions
import app.oriel.ui.components.SheetChoice
import app.oriel.ui.components.SheetLabel
import app.oriel.ui.components.SheetNote
import app.oriel.ui.components.SheetRow
import app.oriel.ui.components.SheetSwitch
import app.oriel.ui.components.SheetTitle
import app.oriel.ui.components.veil
import app.oriel.ui.haptics.Haptic
import app.oriel.ui.haptics.rememberHaptics
import app.oriel.ui.theme.TilePress

@Composable
internal fun NotificationSettings(p: SettingsPage) {
    val rules by p.graph.notifications.rules.collectAsState()
    NotificationSettings(rules, english = (p.s.language ?: Locale.current.language).startsWith("en"), p.graph.notifications::update)
}

@Composable
internal fun NotificationSettings(rules: NotificationRules, english: Boolean, change: ((NotificationRules) -> NotificationRules) -> Unit) {
    SheetSwitch("Show notifications", rules.on, { v -> change { it.copy(on = v) } }, detail = "For this account, on this phone", line = false)
    SheetSwitch("New uploads", rules.uploads, { v -> change { it.copy(uploads = v) } }, enabled = rules.on)
    SheetSwitch("Live streams", rules.live, { v -> change { it.copy(live = v) } }, enabled = rules.on)
    SheetSwitch("Replies to you", rules.replies, { v -> change { it.copy(replies = v) } }, enabled = rules.on)
    if (!english) SheetNote("Butterfly can only tell uploads from live streams while its language is English. In others, both keep showing unless a channel is off.")
    SheetLabel("Channels with their own bell")
    rules.channels.forEachIndexed { i, c ->
        SheetChoice(c.name, listOf(null) + Bell.entries, c.bell, { it?.label ?: "As above" }, line = i > 0) { bell ->
            change { it.with(Channel(c.id, c.name, c.avatar), bell) }
        }
    }
    if (rules.channels.isEmpty()) SheetNote("None yet. The bell on a channel's page sets what it can tell you about.")
    else SheetActions(listOf("Reset all" to { change { it.copy(channels = emptyList()) } }))
    SheetNote("You keep following a muted channel, and YouTube's own bell isn't changed.", Modifier.padding(bottom = 6.dp))
}

/** What the settings' tile says of [rules]. */
internal fun bellSummary(rules: NotificationRules): String {
    val own = rules.channels.count { it.bell != rules.usual }
    return when {
        !rules.on -> "Off"
        own > 0 -> "$own ${if (own == 1) "channel" else "channels"} set apart"
        rules.mutes -> "Some kinds"
        else -> "Everything"
    }
}

/** A followed channel's bell, drawn as what it lets through. */
@Composable
internal fun BellButton(bell: Bell, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    Box(
        Modifier.padding(end = 8.dp).size(44.dp).clickable(null, TilePress, role = Role.Button) { haptics.play(Haptic.Tap); onClick() }.background(veil(), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        val icon = when (bell) {
            Bell.ALL -> OrielIcons.Bell
            Bell.UPLOADS, Bell.LIVE -> OrielIcons.BellOutline
            Bell.OFF -> OrielIcons.BellOff
        }
        Icon(icon, "Notifications: ${bell.label}", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(20.dp))
    }
}

@Composable
internal fun ChannelBellSheet(channel: Channel, rules: NotificationRules, change: ((NotificationRules) -> NotificationRules) -> Unit, onDismiss: () -> Unit) {
    OrielSheet(onDismiss) {
        val close = LocalSheetClose.current
        val now = rules.bellOf(channel.id)
        SheetTitle(channel.title)
        Bell.entries.forEachIndexed { i, bell ->
            SheetRow(
                bell.label, { change { it.with(channel, bell) }; close {} }, line = i > 0,
                trailing = if (bell == now) ({ Icon(OrielIcons.Check, "Chosen", Modifier.size(18.dp)) }) else null,
            )
        }
        if (rules.channels.any { it.id == channel.id }) SheetActions(listOf("Use my usual setting" to { change { it.with(channel, null) }; close {} }))
        SheetNote(
            if (rules.on) "What Butterfly shows from this channel, on this phone. You keep following it, and YouTube's own bell isn't changed."
            else "Notifications are off for this account, so nothing shows until they're back on in Settings.",
            Modifier.padding(bottom = 6.dp),
        )
    }
}
