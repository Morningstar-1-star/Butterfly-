package app.oriel.core

import app.oriel.core.model.ChannelRef
import app.oriel.core.model.SearchFilter
import app.oriel.core.model.ShelfKind
import app.oriel.core.model.SortOption
import app.oriel.core.model.Video
import app.oriel.core.parse.Pages
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class PagesTest {
    @Test fun suggestions() {
        val s = Pages.suggestions("""window.google.ac.h(["mine",[["minecraft",0,[512]],["minecraft song",0,[512]]],{"k":1}])""")
        assertEquals(listOf("minecraft", "minecraft song"), s)
    }

    @Test fun searchKeepsTheOrderAroundAShortsShelf() {
        val root = Json.parseToJsonElement(
            """
            {"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":[
              {"itemSectionRenderer":{"contents":[
                {"videoRenderer":{"videoId":"first","title":{"simpleText":"Cabin"},"lengthText":{"simpleText":"13:40"}}},
                {"reelShelfRenderer":{"items":[{"reelItemRenderer":{"videoId":"short","headline":{"simpleText":"Tour"}}}]}},
                {"videoRenderer":{"videoId":"last","title":{"simpleText":"Workshop"},"lengthText":{"simpleText":"3:38:11"}}}
              ]}},
              {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"more"}}}}
            ]}}}}}
            """,
        )
        val feed = Pages.search(root).feed
        assertEquals(listOf("first", "short", "last"), feed.items.map { it.id })
        assertEquals(820, (feed.items.first() as Video).durationSec)
        assertEquals(13_091, (feed.items.last() as Video).durationSec)
        assertEquals(listOf(ShelfKind.FEED, ShelfKind.SHORTS, ShelfKind.FEED), feed.shelves.map { it.kind })
        assertEquals("more", feed.continuation)
    }

    @Test fun searchDecodesFilterParametersAndPreservesTheirState() {
        val root = Json.parseToJsonElement(
            """
            {"searchFilterGroupRenderer":{"title":{"simpleText":"Type"},"filters":[
              {"searchFilterRenderer":{"label":{"simpleText":"Videos"},"status":"FILTER_STATUS_SELECTED",
                "navigationEndpoint":{"searchEndpoint":{"params":"EgIQAQ%3D%3D"}}}},
              {"searchFilterRenderer":{"label":{"simpleText":"Channels"},"status":"FILTER_STATUS_DISABLED"}}
            ]}}
            """,
        )
        assertEquals(
            listOf(SearchFilter("Type", "Videos", "EgIQAQ==", selected = true), SearchFilter("Type", "Channels", null, disabled = true)),
            Pages.search(root).filters,
        )
    }

    @Test fun watchKeepsTheCommentsPageSeparateFromTheSortChoices() {
        val root = Json.parseToJsonElement(
            """
            {"engagementPanels":[{"engagementPanelSectionListRenderer":{
              "panelIdentifier":"engagement-panel-comments-section",
              "header":{"engagementPanelTitleHeaderRenderer":{"menu":{"sortFilterSubMenuRenderer":{"subMenuItems":[
                {"title":"Top","selected":true,"serviceEndpoint":{"continuationCommand":{"token":"best"}}},
                {"title":"Newest","continuation":{"reloadContinuationData":{"continuation":"recent"}}}
              ]}}}},
              "content":{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"initial"}}}}
            }}]}
            """,
        )
        val page = Pages.watch("fakeVideo01", root)
        assertEquals("initial", page.commentsToken)
        assertEquals(listOf(SortOption("Top", "best", true), SortOption("Newest", "recent", false)), page.commentSort)
    }

    @Test fun theFirstCollaboratorIsTheUploader() {
        val root = Json.parseToJsonElement(
            """
            {"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[
              {"videoSecondaryInfoRenderer":{"owner":{"videoOwnerRenderer":{"dialog":{"items":[
                {"listItemViewModel":{"title":{"content":"Workshop","commandRuns":[
                  {"onTap":{"innertubeCommand":{"browseEndpoint":{"browseId":"UCworkshop"}}}}
                ]}}},
                {"listItemViewModel":{"title":{"content":"Guest"}}}
              ]}}}}}
            ]}}}}}
            """,
        )
        assertEquals(ChannelRef("Workshop", "UCworkshop"), Pages.shortInfo("fakeShort01", root).channel)
    }

    @Test fun shortsAdsAreDropped() {
        val root = Json.parseToJsonElement(
            """
            {"entries":[
              {"command":{"reelWatchEndpoint":{"videoId":"short-one","playerParams":"x"}}},
              {"command":{"reelWatchEndpoint":{"videoId":"advert","adClientParams":{"isAd":true}}}},
              {"command":{"reelWatchEndpoint":{"videoId":"short-two"}}}
            ],"continuationEndpoint":{"continuationCommand":{"token":"next"}}}
            """.trimIndent(),
        )
        val batch = Pages.shortsSequence(root)
        assertEquals(listOf("short-one", "short-two"), batch.ids)
        assertEquals("next", batch.continuation)
    }
}
