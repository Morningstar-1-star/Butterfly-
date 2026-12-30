package app.oriel.core

import app.oriel.core.parse.ChatPages
import app.oriel.core.parse.Pages
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json

/** A live chat's pages, invented in the shape youtube.com sends. */
class LiveChatTest {
    private fun json(text: String) = Json.parseToJsonElement(text)

    private fun chat(actions: String, next: String = """{"invalidationContinuationData":{"timeoutMs":10000,"continuation":"next"}}""") =
        ChatPages.page(json("""{"continuationContents":{"liveChatContinuation":{"continuations":[$next],"actions":[$actions]}}}"""))

    @Test fun readsWordsEmojiAndWhoIsWho() {
        val page = chat(
            """{"addChatItemAction":{"item":{"liveChatTextMessageRenderer":{"id":"m1","authorName":{"simpleText":"@roofer"},"authorExternalChannelId":"UC1",
              "authorPhoto":{"thumbnails":[{"url":"small"},{"url":"large"}]},
              "message":{"runs":[{"text":"Nice "},{"emoji":{"emojiId":"\uD83C\uDFE0","shortcuts":[":house:"]}},{"text":" "},{"emoji":{"emojiId":"UC1/x","isCustomEmoji":true,"shortcuts":[":tile:"]}}]},
              "authorBadges":[{"liveChatAuthorBadgeRenderer":{"icon":{"iconType":"MODERATOR"}}},{"liveChatAuthorBadgeRenderer":{"customThumbnail":{}}}]}}}},
              {"addChatItemAction":{"item":{"liveChatViewerEngagementMessageRenderer":{"id":"welcome"}}}},
              {"addChatItemAction":{"item":{"liveChatPaidMessageRenderer":{"id":"m2","authorName":{"simpleText":"@giver"},"purchaseAmountText":{"simpleText":"€5.00"}}}}}""",
        )
        assertEquals(listOf("m1", "m2"), page.messages.map { it.id })
        val first = page.messages.first()
        assertEquals("Nice \uD83C\uDFE0 :tile:", first.text)
        assertEquals("large", first.avatar)
        assertEquals(listOf(false, true, true), listOf(first.isOwner, first.isModerator, first.isMember))
        assertEquals("€5.00", page.messages.last().paid)
        assertEquals("next" to 10_000L, page.continuation to page.waitMs)
    }

    @Test fun saysWhatWasTakenDown() {
        val page = chat("""{"removeChatItemAction":{"targetItemId":"m1"}},{"markChatItemsByAuthorAsDeletedAction":{"externalChannelId":"UC9"}}""")
        assertEquals(setOf("m1"), page.removedIds)
        assertEquals(setOf("UC9"), page.removedAuthors)
    }

    @Test fun aChatThatIsOverHasNoNext() = assertNull(ChatPages.page(json("{}")).continuation)

    @Test fun onlyALiveStreamsPageOpensAChat() {
        fun page(more: String) = Pages.watch(
            "v", json("""{"contents":{"twoColumnWatchNextResults":{"conversationBar":{"liveChatRenderer":{"continuations":[{"reloadContinuationData":{"continuation":"open"}}]$more}}}}}"""),
        )
        assertEquals("open", page("").chatToken)
        assertNull(page(""","isReplay":true""").chatToken)
    }
}
