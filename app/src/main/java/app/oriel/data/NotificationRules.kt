package app.oriel.data

import app.oriel.core.YouTube
import app.oriel.core.model.Channel
import app.oriel.core.model.InboxNotification
import app.oriel.util.AppJson
import app.oriel.util.AtomicJson
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What a channel may notify about. */
@Serializable
enum class Bell(val label: String) {
    @SerialName("ALL") ALL("All"),
    @SerialName("UPLOADS") UPLOADS("Uploads only"),
    @SerialName("LIVE") LIVE("Live only"),
    @SerialName("OFF") OFF("Off"),
}

/** A channel's own choice. Its name and picture are how its notifications are told: they carry no channel id. */
@Serializable
data class ChannelBell(val id: String, val name: String, val avatar: String? = null, val bell: Bell)

enum class NotificationKind { UPLOAD, LIVE, REPLY, OTHER }

/** Which of YouTube's notifications Oriel shows. Kept on this phone alone, for each account by itself. */
@Serializable
data class NotificationRules(
    val on: Boolean = true,
    val uploads: Boolean = true,
    val live: Boolean = true,
    val replies: Boolean = true,
    val channels: List<ChannelBell> = emptyList(),
    /** Notifications the badge counts, already fetched to see whether they're wanted. */
    val waiting: Set<String> = emptySet(),
) {
    /** Whether anything at all is held back. */
    val mutes: Boolean get() = !(on && uploads && live && replies) || channels.any { it.bell != Bell.ALL }

    /** What a channel without a choice of its own gets. */
    val usual: Bell get() = when {
        uploads && live -> Bell.ALL
        uploads -> Bell.UPLOADS
        live -> Bell.LIVE
        else -> Bell.OFF
    }

    fun bellOf(channelId: String): Bell = channels.firstOrNull { it.id == channelId }?.bell ?: usual

    /** [channel] set to [bell], or back to the usual when null. */
    fun with(channel: Channel, bell: Bell?): NotificationRules {
        val at = channels.indexOfFirst { it.id == channel.id }
        val own = bell?.let { ChannelBell(channel.id, channel.title, channel.avatar, it) }
        return copy(
            channels = when {
                own == null -> channels.filter { it.id != channel.id }
                at < 0 -> channels + own
                else -> channels.toMutableList().also { it[at] = own }
            },
        )
    }

    fun allows(n: InboxNotification): Boolean {
        if (!on) return false
        val kind = n.kind()
        if (kind == NotificationKind.REPLY) return replies
        val bell = channels.firstOrNull { it.sent(n) }?.bell
        return when (kind) {
            NotificationKind.UPLOAD -> (bell ?: usual).let { it == Bell.ALL || it == Bell.UPLOADS }
            NotificationKind.LIVE -> (bell ?: usual).let { it == Bell.ALL || it == Bell.LIVE }
            // Not known to be one or the other: held back only from a channel that's off altogether.
            else -> bell != Bell.OFF
        }
    }
}

private const val UPLOADED = " uploaded: "
private const val WENT_LIVE = " is live: "
private const val REPLIED = " replied: "
private val LIKED_COMMENT = Regex("""(liked your comment|liked your reply|hearted your comment|mentioned you|replied to your|commented on your)""", RegexOption.IGNORE_CASE)
private val COMMENT_LINK = Regex("[?&]lc=")

/** Where [phrase] ends the sender's name. The first phrase wins: a title after it can say anything. */
private fun InboxNotification.phrase(): String? = listOf(UPLOADED, WENT_LIVE, REPLIED)
    .filter { it in message }.minByOrNull { message.indexOf(it) }

/**
 * YouTube says what a notification is only in its words, so uploads and live streams are told apart
 * in English alone; replies/likes on your comments also link with `lc=` in any language.
 */
internal fun InboxNotification.kind(): NotificationKind = when {
    url?.let(COMMENT_LINK::containsMatchIn) == true -> NotificationKind.REPLY
    LIKED_COMMENT.containsMatchIn(message) -> NotificationKind.REPLY
    else -> when (phrase()) {
        UPLOADED -> NotificationKind.UPLOAD
        WENT_LIVE -> NotificationKind.LIVE
        REPLIED -> NotificationKind.REPLY
        else -> NotificationKind.OTHER
    }
}

private fun ChannelBell.sent(n: InboxNotification): Boolean {
    val picture = pictureKey(avatar)
    if (picture != null && picture == pictureKey(n.avatar)) return true
    return n.phrase()?.let { n.message.substringBefore(it) } == name
}

/** A picture's address without its host and size, which differ from page to page. */
private fun pictureKey(url: String?): String? =
    url?.substringAfter("//")?.substringAfter('/', "")?.substringBefore('=')?.takeIf { it.isNotEmpty() }

/** The active profile's [NotificationRules], in a file beside its library so it goes when the profile does. */
class Notifications(
    private val profile: StateFlow<Profile>,
    private val dir: (profileId: String) -> File,
    private val yt: () -> YouTube,
    private val scope: CoroutineScope,
    private val report: (String, Throwable) -> Unit = { _, _ -> },
) {
    private val lock = Any()
    private var held: String? = null
    private val _rules = MutableStateFlow(NotificationRules())
    val rules: StateFlow<NotificationRules> = _rules.asStateFlow()

    /** What each profile's file should hold, for a write that's tried again later. */
    private val latest = ConcurrentHashMap<String, NotificationRules>()

    /** One at a time, so the last change is the one left on disk. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val writer = Dispatchers.IO.limitedParallelism(1)

    init {
        scope.launch(writer) { profile.distinctUntilChangedBy { it.id }.collect { synchronized(lock) { hold(it.id) } } }
    }

    private fun file(id: String) = File(dir(id), "notifications.json")

    private fun hold(id: String) {
        if (held == id) return
        _rules.value = try {
            AtomicJson.read(file(id))?.let { AppJson.decodeFromString(NotificationRules.serializer(), it) } ?: NotificationRules()
        } catch (e: Exception) {
            report("Notification settings read", e)
            NotificationRules()
        }
        held = id
    }

    fun update(change: (NotificationRules) -> NotificationRules) = update(profile.value.id, change)

    private fun update(id: String, change: (NotificationRules) -> NotificationRules) {
        synchronized(lock) {
            if (profile.value.id != id) return
            hold(id)
            val next = change(_rules.value)
            if (next == _rules.value) return
            _rules.value = next
            latest[id] = next
        }
        scope.launch(writer) {
            AtomicJson.persist(scope, "Notification settings write", report) {
                dir(id).mkdirs()
                AtomicJson.write(file(id), AppJson.encodeToString(NotificationRules.serializer(), latest.getValue(id)))
            }
        }
    }

    /**
     * How many new notifications to show on the bell. YouTube only gives a total, so with something
     * muted the inbox is read to see which are wanted. Reading it sets that total back to none, so
     * the wanted ones are kept as [NotificationRules.waiting] until the inbox is opened here.
     */
    suspend fun unseen(): Int {
        val id = profile.value.id
        val now = synchronized(lock) { hold(id); _rules.value }
        if (!now.on) return 0
        val total = yt().unseenNotifications()
        if (!now.mutes) return total + now.waiting.size
        if (total > 0) {
            val new = yt().inbox().items.take(total).filter(now::allows).map { it.id }
            update(id) { it.copy(waiting = it.waiting + new) }
        }
        return if (profile.value.id == id) _rules.value.waiting.size else 0
    }

    fun opened() = update { it.copy(waiting = emptySet()) }
}
