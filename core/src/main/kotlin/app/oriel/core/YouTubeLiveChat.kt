package app.oriel.core

import app.oriel.core.model.ChatPage
import app.oriel.core.parse.ChatPages
import kotlinx.serialization.json.put

/** What was said in a live chat since [token] was given. */
suspend fun YouTube.liveChat(token: String): ChatPage = ChatPages.page(raw("live_chat/get_live_chat") { put("continuation", token) })
