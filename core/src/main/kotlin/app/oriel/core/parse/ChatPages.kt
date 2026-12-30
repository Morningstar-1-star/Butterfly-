package app.oriel.core.parse

import app.oriel.core.json.arr
import app.oriel.core.json.at
import app.oriel.core.json.bool
import app.oriel.core.json.get
import app.oriel.core.json.long
import app.oriel.core.json.renderer
import app.oriel.core.json.rendererKey
import app.oriel.core.json.string
import app.oriel.core.json.text
import app.oriel.core.model.ChatMessage
import app.oriel.core.model.ChatPage
import kotlinx.serialization.json.JsonElement

/** The chat beside a live stream, as youtube.com asks for it: a page at a time, each naming the next and when to ask. */
object ChatPages {
    /** What opens the chat [bar] shows, or null for a replay of one that's over. */
    internal fun token(bar: JsonElement?): String? = if (bar["isReplay"].bool == true) null else bar["continuations"][0].renderer["continuation"].string

    fun page(root: JsonElement): ChatPage {
        val chat = root.at("continuationContents", "liveChatContinuation")
        val actions = chat["actions"].arr
        val next = chat["continuations"][0].renderer
        return ChatPage(
            messages = actions.mapNotNull { message(it.at("addChatItemAction", "item")) },
            removedIds = actions.mapNotNullTo(HashSet()) { (it["removeChatItemAction"] ?: it["markChatItemAsDeletedAction"])["targetItemId"].string },
            removedAuthors = actions.mapNotNullTo(HashSet()) {
                (it["removeChatItemByAuthorAction"] ?: it["markChatItemsByAuthorAsDeletedAction"])["externalChannelId"].string
            },
            continuation = next["continuation"].string,
            waitMs = (next["timeoutMs"].long ?: 5_000L).coerceIn(1_000L, 15_000L),
        )
    }

    private fun message(item: JsonElement?): ChatMessage? {
        val key = item.rendererKey
        if (key != "liveChatTextMessageRenderer" && key != "liveChatPaidMessageRenderer") return null
        val m = item.renderer
        val badges = m["authorBadges"].arr.map { it["liveChatAuthorBadgeRenderer"] }
        val roles = badges.mapNotNull { it.at("icon", "iconType").string }
        val text = words(m["message"])
        val paid = m["purchaseAmountText"].text
        if (text.isEmpty() && paid == null) return null
        return ChatMessage(
            id = m["id"].string ?: return null,
            author = m["authorName"].text.orEmpty(),
            avatar = m.at("authorPhoto", "thumbnails").arr.lastOrNull()["url"].string,
            channelId = m["authorExternalChannelId"].string,
            text = text,
            paid = paid,
            isOwner = "OWNER" in roles,
            isModerator = "MODERATOR" in roles,
            // A membership's badge is the channel's own picture rather than an icon.
            isMember = badges.any { it["customThumbnail"] != null },
        )
    }

    /** Emoji as themselves; a channel's own, which only it has a picture for, by name. */
    private fun words(message: JsonElement?): String = message["runs"].arr.joinToString("") { run ->
        val emoji = run["emoji"] ?: return@joinToString run["text"].string.orEmpty()
        val name = emoji["shortcuts"][0].string.orEmpty()
        if (emoji["isCustomEmoji"].bool == true) name else emoji["emojiId"].string ?: name
    }.trim()
}
