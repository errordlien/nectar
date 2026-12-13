package app.nectar.core.matrix.timeline

import app.nectar.core.matrix.media.MediaRef
import app.nectar.core.matrix.util.ListDiff
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.EventSendState
import org.matrix.rustcomponents.sdk.EventTimelineItem
import org.matrix.rustcomponents.sdk.MembershipChange
import org.matrix.rustcomponents.sdk.MessageContent
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.ProfileDetails
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import org.matrix.rustcomponents.sdk.TimelineItemContent
import org.matrix.rustcomponents.sdk.VirtualTimelineItem

/** Converts FFI timeline types to Nectar's [TimelineEntry] model. */
internal object TimelineMapper {

    fun diff(diff: TimelineDiff, ownUserId: String): ListDiff<TimelineEntry> = when (diff) {
        is TimelineDiff.Append -> ListDiff.Append(diff.values.map { entry(it, ownUserId) })
        is TimelineDiff.Clear -> ListDiff.Clear
        is TimelineDiff.PushFront -> ListDiff.PushFront(entry(diff.value, ownUserId))
        is TimelineDiff.PushBack -> ListDiff.PushBack(entry(diff.value, ownUserId))
        is TimelineDiff.PopFront -> ListDiff.PopFront
        is TimelineDiff.PopBack -> ListDiff.PopBack
        is TimelineDiff.Insert -> ListDiff.Insert(diff.index.toInt(), entry(diff.value, ownUserId))
        is TimelineDiff.Set -> ListDiff.Set(diff.index.toInt(), entry(diff.value, ownUserId))
        is TimelineDiff.Remove -> ListDiff.Remove(diff.index.toInt())
        is TimelineDiff.Truncate -> ListDiff.Truncate(diff.length.toInt())
        is TimelineDiff.Reset -> ListDiff.Reset(diff.values.map { entry(it, ownUserId) })
    }

    fun entry(item: TimelineItem, ownUserId: String): TimelineEntry {
        val key = item.uniqueId().id
        item.asEvent()?.let { return event(key, it, ownUserId) }
        return when (val virtual = item.asVirtual()) {
            is VirtualTimelineItem.DateDivider -> TimelineEntry.DayDivider(key, virtual.ts.toLong())
            is VirtualTimelineItem.ReadMarker -> TimelineEntry.ReadMarker(key)
            is VirtualTimelineItem.TimelineStart -> TimelineEntry.TimelineStart(key)
            null -> TimelineEntry.Notice(key, 0, "")
        }
    }

    private fun event(key: String, event: EventTimelineItem, ownUserId: String): TimelineEntry {
        val timestamp = event.timestamp.toLong()
        val senderName = event.senderProfile.displayName()
        val content = event.content
        if (content !is TimelineItemContent.MsgLike) {
            return TimelineEntry.Notice(key, timestamp, noticeText(content, senderName ?: event.sender))
        }
        val msgLike = content.content
        val (body, edited) = when (val kind = msgLike.kind) {
            is MsgLikeKind.Message -> messageBody(kind.content) to kind.content.isEdited
            is MsgLikeKind.Sticker -> MessageBody.Attachment(
                kind = AttachmentKind.Sticker,
                filename = kind.body,
                caption = null,
                media = MediaRef.fromSourceJson(kind.source.toJson()),
                thumbnail = kind.info.thumbnailSource?.let { MediaRef.fromSourceJson(it.toJson()) },
                mimetype = kind.info.mimetype,
                sizeBytes = kind.info.size?.toLong(),
                width = kind.info.width?.toInt(),
                height = kind.info.height?.toInt(),
            ) to false
            is MsgLikeKind.Poll -> MessageBody.Unsupported("Poll: ${kind.question}") to kind.hasBeenEdited
            is MsgLikeKind.Redacted -> MessageBody.Redacted to false
            is MsgLikeKind.UnableToDecrypt -> MessageBody.UnableToDecrypt(utdReason(kind.msg)) to false
            else -> MessageBody.Unsupported("Unsupported message") to false
        }
        return TimelineEntry.Message(
            key = key,
            id = when (val id = event.eventOrTransactionId) {
                is EventOrTransactionId.EventId -> EventRef.Remote(id.eventId)
                is EventOrTransactionId.TransactionId -> EventRef.Local(id.transactionId)
            },
            senderId = event.sender,
            senderName = senderName,
            senderAvatarUrl = (event.senderProfile as? ProfileDetails.Ready)?.avatarUrl,
            isOwn = event.isOwn,
            timestampMillis = timestamp,
            body = body,
            isEdited = edited,
            reactions = event.reactions.map { reaction ->
                ReactionGroup(
                    key = reaction.key,
                    count = reaction.senders.size,
                    reactedByMe = reaction.senders.any { it.senderId == ownUserId },
                )
            },
            sendState = when (event.localSendState) {
                null, is EventSendState.Sent -> SendState.Sent
                is EventSendState.NotSentYet -> SendState.Sending
                is EventSendState.SendingFailed -> SendState.Failed
            },
        )
    }

    private fun messageBody(content: MessageContent): MessageBody = when (val type = content.msgType) {
        is MessageType.Text -> MessageBody.Text(type.content.body)
        is MessageType.Notice -> MessageBody.Text(type.content.body, TextStyle.Notice)
        is MessageType.Emote -> MessageBody.Text(type.content.body, TextStyle.Emote)
        is MessageType.Image -> type.content.let {
            MessageBody.Attachment(
                kind = AttachmentKind.Image,
                filename = it.filename,
                caption = it.caption,
                media = MediaRef.fromSourceJson(it.source.toJson()),
                thumbnail = it.info?.thumbnailSource?.let { s -> MediaRef.fromSourceJson(s.toJson()) },
                mimetype = it.info?.mimetype,
                sizeBytes = it.info?.size?.toLong(),
                width = it.info?.width?.toInt(),
                height = it.info?.height?.toInt(),
            )
        }
        is MessageType.Video -> type.content.let {
            MessageBody.Attachment(
                kind = AttachmentKind.Video,
                filename = it.filename,
                caption = it.caption,
                media = MediaRef.fromSourceJson(it.source.toJson()),
                thumbnail = it.info?.thumbnailSource?.let { s -> MediaRef.fromSourceJson(s.toJson()) },
                mimetype = it.info?.mimetype,
                sizeBytes = it.info?.size?.toLong(),
                width = it.info?.width?.toInt(),
                height = it.info?.height?.toInt(),
            )
        }
        is MessageType.Audio -> type.content.let {
            MessageBody.Attachment(
                kind = AttachmentKind.Audio,
                filename = it.filename,
                caption = it.caption,
                media = MediaRef.fromSourceJson(it.source.toJson()),
                thumbnail = null,
                mimetype = it.info?.mimetype,
                sizeBytes = it.info?.size?.toLong(),
                width = null,
                height = null,
            )
        }
        is MessageType.File -> type.content.let {
            MessageBody.Attachment(
                kind = AttachmentKind.File,
                filename = it.filename,
                caption = it.caption,
                media = MediaRef.fromSourceJson(it.source.toJson()),
                thumbnail = it.info?.thumbnailSource?.let { s -> MediaRef.fromSourceJson(s.toJson()) },
                mimetype = it.info?.mimetype,
                sizeBytes = it.info?.size?.toLong(),
                width = null,
                height = null,
            )
        }
        // Location, galleries and custom msgtypes: show the fallback body.
        else -> MessageBody.Text(content.body)
    }

    /** Short text for a room-list preview line. */
    fun previewText(content: TimelineItemContent): String? = when (content) {
        is TimelineItemContent.MsgLike -> when (val kind = content.content.kind) {
            is MsgLikeKind.Message -> when (val type = kind.content.msgType) {
                is MessageType.Image -> "📷 ${type.content.caption ?: "Photo"}"
                is MessageType.Video -> "🎬 ${type.content.caption ?: "Video"}"
                is MessageType.Audio -> "🎵 ${type.content.caption ?: "Audio"}"
                is MessageType.File -> "📎 ${type.content.filename}"
                else -> kind.content.body
            }
            is MsgLikeKind.Sticker -> "Sticker"
            is MsgLikeKind.Poll -> "Poll: ${kind.question}"
            is MsgLikeKind.Redacted -> "Message deleted"
            is MsgLikeKind.UnableToDecrypt -> "Waiting for this message"
            else -> null
        }
        else -> null
    }

    private fun noticeText(content: TimelineItemContent, sender: String): String = when (content) {
        is TimelineItemContent.RoomMembership -> {
            val who = content.userDisplayName ?: content.userId
            when (content.change) {
                MembershipChange.JOINED, MembershipChange.INVITATION_ACCEPTED -> "$who joined"
                MembershipChange.LEFT -> "$who left"
                MembershipChange.INVITED -> "$sender invited $who"
                MembershipChange.KICKED -> "$sender removed $who"
                MembershipChange.BANNED, MembershipChange.KICKED_AND_BANNED -> "$sender banned $who"
                MembershipChange.UNBANNED -> "$sender unbanned $who"
                MembershipChange.INVITATION_REJECTED -> "$who declined the invite"
                MembershipChange.INVITATION_REVOKED -> "$sender withdrew $who's invite"
                MembershipChange.KNOCKED -> "$who asked to join"
                else -> "Membership changed for $who"
            }
        }
        is TimelineItemContent.ProfileChange -> when {
            content.displayName != content.prevDisplayName ->
                "${content.prevDisplayName ?: sender} is now ${content.displayName ?: sender}"
            else -> "$sender changed their avatar"
        }
        is TimelineItemContent.CallInvite -> "$sender started a call"
        is TimelineItemContent.RtcNotification -> "$sender started a call"
        is TimelineItemContent.State -> "$sender changed the room settings"
        else -> "Unsupported event"
    }

    private fun ProfileDetails.displayName(): String? = (this as? ProfileDetails.Ready)?.displayName
}
