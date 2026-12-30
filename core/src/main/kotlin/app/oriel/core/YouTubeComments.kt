package app.oriel.core

import app.oriel.core.model.Comment
import app.oriel.core.parse.CommentPages
import app.oriel.core.parse.CommentRefused
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** The longest comment YouTube takes. */
const val COMMENT_LIMIT = 10_000

/** Writes [text] under the video whose comments gave [token], in public, as the account signed in. */
suspend fun YouTube.writeComment(token: String, text: String): Comment? =
    CommentPages.written(raw("comment/create_comment") { put("commentText", text); put("createCommentParams", token) })

/** Answers the comment that gave [token]. */
suspend fun YouTube.writeReply(token: String, text: String): Comment? =
    CommentPages.written(raw("comment/create_comment_reply") { put("commentText", text); put("createReplyParams", token) })?.copy(isReply = true)

/** Puts [text] in place of what [comment], the account's own, said. */
suspend fun YouTube.editComment(comment: Comment, text: String) {
    val token = comment.editToken ?: throw CommentRefused(null)
    CommentPages.checkTaken(
        if (comment.isReply) raw("comment/update_comment_reply") { put("replyText", text); put("updateReplyParams", token) }
        else raw("comment/update_comment") { put("commentText", text); put("updateCommentParams", token) },
    )
}

/** Takes down [comment], the account's own. */
suspend fun YouTube.deleteComment(comment: Comment) {
    val token = comment.deleteToken ?: throw CommentRefused(null)
    CommentPages.checkTaken(raw("comment/perform_comment_action") { putJsonArray("actions") { add(token) } })
}
