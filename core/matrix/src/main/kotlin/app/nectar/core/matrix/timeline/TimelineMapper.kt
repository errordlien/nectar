package app.nectar.core.matrix.timeline

import app.nectar.core.matrix.media.MediaRef
import app.nectar.core.matrix.mentions.Mentions
import app.nectar.core.matrix.util.GifVideos
import app.nectar.core.matrix.util.ListDiff
import app.nectar.core.matrix.util.ReceivedFiles
import org.matrix.rustcomponents.sdk.AssetType
import org.matrix.rustcomponents.sdk.AudioMessageContent
import org.matrix.rustcomponents.sdk.EmbeddedEventDetails
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.FormattedBody
import org.matrix.rustcomponents.sdk.InReplyToDetails
import org.matrix.rustcomponents.sdk.MessageFormat
import org.matrix.rustcomponents.sdk.EventSendState
import org.matrix.rustcomponents.sdk.EventTimelineItem
import org.matrix.rustcomponents.sdk.MembershipChange
import org.matrix.rustcomponents.sdk.MessageContent
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.OtherState
import org.matrix.rustcomponents.sdk.PollKind
import org.matrix.rustcomponents.sdk.ProfileDetails
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import org.matrix.rustcomponents.sdk.TimelineItemContent
import org.matrix.rustcomponents.sdk.VirtualTimelineItem
import uniffi.matrix_sdk_ui.RoomPinnedEventsChange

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
        val reply = msgLike.inReplyTo?.let { replyPreview(it) }
        val (body, edited) = bodyOf(msgLike.kind, ownUserId) { event.lazyProvider.debugInfo().originalJson }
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
                    senders = reaction.senders.sortedBy { it.timestamp }.map { it.senderId },
                )
            },
            sendState = when (event.localSendState) {
                null, is EventSendState.Sent -> SendState.Sent
                is EventSendState.NotSentYet -> SendState.Sending
                is EventSendState.SendingFailed -> SendState.Failed
            },
            inReplyTo = reply,
            isEditable = event.isEditable,
            readBy = event.readReceipts.entries
                .filter { it.key != ownUserId }
                .sortedByDescending { it.value.timestamp?.toLong() ?: 0L }
                .map { it.key },
            threadRoot = msgLike.threadRoot,
            threadReplies = msgLike.threadSummary?.numReplies()?.toInt() ?: 0,
            mentionsMe = !event.isOwn && mentions(msgLike.kind, ownUserId),
        )
    }

    private fun mentions(kind: MsgLikeKind, userId: String): Boolean =
        (kind as? MsgLikeKind.Message)?.content?.mentions?.let { Mentions.include(it.userIds, it.room, userId) } == true

    /** What a message says, and whether it was edited. */
    private fun bodyOf(
        kind: MsgLikeKind,
        ownUserId: String,
        /** The event as it was sent, for what the SDK leaves out. Costly, so only fetched when needed. */
        rawJson: () -> String? = { null },
    ): Pair<MessageBody, Boolean> = when (kind) {
        is MsgLikeKind.Message -> messageBody(kind.content, rawJson) to kind.content.isEdited
        is MsgLikeKind.Sticker -> MessageBody.Attachment(
            kind = AttachmentKind.Sticker,
            filename = ReceivedFiles.displayName(kind.body),
            caption = null,
            media = MediaRef.fromSourceJson(kind.source.toJson()),
            thumbnail = kind.info.thumbnailSource?.let { MediaRef.fromSourceJson(it.toJson()) },
            mimetype = kind.info.mimetype,
            sizeBytes = kind.info.size?.toLong(),
            width = kind.info.width?.toInt(),
            height = kind.info.height?.toInt(),
        ) to false
        is MsgLikeKind.Poll -> pollBody(kind, ownUserId) to kind.hasBeenEdited
        is MsgLikeKind.Redacted -> MessageBody.Redacted to false
        is MsgLikeKind.UnableToDecrypt -> MessageBody.UnableToDecrypt(utdReason(kind.msg)) to false
        else -> MessageBody.Unsupported("Unsupported message") to false
    }

    /** A message fetched by itself, outside the loaded history; null if it's gone or isn't a message. */
    fun single(details: InReplyToDetails, ownUserId: String): TimelineEntry.Message? {
        val event = details.event() as? EmbeddedEventDetails.Ready ?: return null
        val kind = (event.content as? TimelineItemContent.MsgLike)?.content?.kind ?: return null
        val (body, edited) = bodyOf(kind, ownUserId)
        if (body == MessageBody.Redacted) return null
        val eventId = details.eventId()
        return TimelineEntry.Message(
            key = eventId,
            id = EventRef.Remote(eventId),
            senderId = event.sender,
            senderName = event.senderProfile.displayName(),
            senderAvatarUrl = (event.senderProfile as? ProfileDetails.Ready)?.avatarUrl,
            isOwn = event.sender == ownUserId,
            timestampMillis = event.timestamp.toLong(),
            body = body,
            isEdited = edited,
            reactions = emptyList(),
            sendState = SendState.Sent,
            mentionsMe = event.sender != ownUserId && mentions(kind, ownUserId),
        )
    }

    private fun voiceBody(audio: AudioMessageContent) = MessageBody.Voice(
        media = MediaRef.fromSourceJson(audio.source.toJson()),
        filename = ReceivedFiles.displayName(audio.filename),
        mimetype = audio.info?.mimetype,
        sizeBytes = audio.info?.size?.toLong(),
        durationMillis = (audio.audio?.duration ?: audio.info?.duration)?.toMillis(),
        waveform = Waveform.normalise(audio.audio?.waveform?.map { it.toInt() }.orEmpty()),
    )

    private fun pollBody(poll: MsgLikeKind.Poll, ownUserId: String): MessageBody.Poll {
        val voters = poll.votes.values.flatten().toSet()
        return MessageBody.Poll(
            question = poll.question,
            isAnonymous = poll.kind == PollKind.UNDISCLOSED,
            maxSelections = poll.maxSelections.toInt().coerceAtLeast(1),
            options = poll.answers.map { answer ->
                val who = poll.votes[answer.id].orEmpty()
                PollOption(answer.id, answer.text, who.size, ownUserId in who)
            },
            voterCount = voters.size,
            isEnded = poll.endTime != null,
        )
    }

    fun replyPreview(details: InReplyToDetails): ReplyPreview {
        val eventId = details.eventId()
        return when (val event = details.event()) {
            is EmbeddedEventDetails.Ready -> ReplyPreview(
                eventId = eventId,
                senderId = event.sender,
                senderName = event.senderProfile.displayName() ?: event.sender,
                text = previewText(event.content) ?: "Message",
                state = ReplyPreview.State.Ready,
            )
            is EmbeddedEventDetails.Error -> ReplyPreview.unavailable(eventId)
            // "Unavailable" is the SDK's word for "not in the loaded timeline and not
            // asked for yet", not for a failure: see ConversationTimeline.loadReplyDetails.
            is EmbeddedEventDetails.Unavailable, is EmbeddedEventDetails.Pending ->
                ReplyPreview(eventId, null, null, null, ReplyPreview.State.Loading)
        }
    }

    private fun html(formatted: FormattedBody?): String? =
        formatted?.takeIf { it.format is MessageFormat.Html }?.body

    private fun messageBody(content: MessageContent, rawJson: () -> String?): MessageBody = when (val type = content.msgType) {
        is MessageType.Text -> MessageBody.Text(Mentions.readable(type.content.body), html = html(type.content.formatted))
        is MessageType.Notice -> MessageBody.Text(Mentions.readable(type.content.body), TextStyle.Notice, html(type.content.formatted))
        is MessageType.Emote -> MessageBody.Text(Mentions.readable(type.content.body), TextStyle.Emote, html(type.content.formatted))
        is MessageType.Image -> type.content.let {
            MessageBody.Attachment(
                kind = AttachmentKind.Image,
                filename = ReceivedFiles.displayName(it.filename),
                caption = it.caption?.let(Mentions::readable),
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
                filename = ReceivedFiles.displayName(it.filename),
                caption = it.caption?.let(Mentions::readable),
                media = MediaRef.fromSourceJson(it.source.toJson()),
                thumbnail = it.info?.thumbnailSource?.let { s -> MediaRef.fromSourceJson(s.toJson()) },
                mimetype = it.info?.mimetype,
                sizeBytes = it.info?.size?.toLong(),
                width = it.info?.width?.toInt(),
                height = it.info?.height?.toInt(),
                isGif = runCatching { rawJson()?.let(GifVideos::isGif) }.getOrNull() == true,
            )
        }
        is MessageType.Audio -> if (type.content.voice != null) voiceBody(type.content) else type.content.let {
            MessageBody.Attachment(
                kind = AttachmentKind.Audio,
                filename = ReceivedFiles.displayName(it.filename),
                caption = it.caption?.let(Mentions::readable),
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
                filename = ReceivedFiles.displayName(it.filename),
                caption = it.caption?.let(Mentions::readable),
                media = MediaRef.fromSourceJson(it.source.toJson()),
                thumbnail = it.info?.thumbnailSource?.let { s -> MediaRef.fromSourceJson(s.toJson()) },
                mimetype = it.info?.mimetype,
                sizeBytes = it.info?.size?.toLong(),
                width = null,
                height = null,
            )
        }
        is MessageType.Location -> type.content.let {
            MessageBody.Location(
                body = it.body,
                geoUri = it.geoUri,
                point = GeoPoint.parse(it.geoUri),
                description = it.description?.takeIf { d -> d.isNotBlank() },
                isSenderLocation = it.asset == AssetType.SENDER,
            )
        }
        // Galleries and custom msgtypes: show the fallback body.
        else -> MessageBody.Text(Mentions.readable(content.body))
    }

    /** Short text for a room-list preview line. */
    fun previewText(content: TimelineItemContent): String? = when (content) {
        is TimelineItemContent.MsgLike -> when (val kind = content.content.kind) {
            is MsgLikeKind.Message -> when (val type = kind.content.msgType) {
                is MessageType.Image -> "📷 ${type.content.caption?.let(Mentions::readable) ?: "Photo"}"
                is MessageType.Video -> "🎬 ${type.content.caption?.let(Mentions::readable) ?: "Video"}"
                is MessageType.Audio -> if (type.content.voice != null) "🎤 Voice message" else "🎵 ${type.content.caption?.let(Mentions::readable) ?: "Audio"}"
                is MessageType.File -> "📎 ${ReceivedFiles.displayName(type.content.filename)}"
                is MessageType.Location -> "📍 ${type.content.description?.takeIf { it.isNotBlank() } ?: "Location"}"
                else -> Mentions.readable(kind.content.body)
            }
            is MsgLikeKind.Sticker -> "Sticker"
            is MsgLikeKind.Poll -> "📊 ${kind.question}"
            is MsgLikeKind.Redacted -> "Message deleted"
            is MsgLikeKind.UnableToDecrypt -> "Waiting for this message"
            else -> null
        }
        else -> null
    }

    /** What a found message says: its text, or the file name and caption the search matched. */
    fun searchText(content: TimelineItemContent): String? {
        val kind = (content as? TimelineItemContent.MsgLike)?.content?.kind
        val type = (kind as? MsgLikeKind.Message)?.content?.msgType
        fun file(icon: String, filename: String, caption: String?): String {
            val name = ReceivedFiles.displayName(filename)
            return "$icon ${if (caption.isNullOrBlank()) name else "$caption ($name)"}"
        }
        return when {
            type is MessageType.Image -> file("📷", type.content.filename, type.content.caption?.let(Mentions::readable))
            type is MessageType.Video -> file("🎬", type.content.filename, type.content.caption?.let(Mentions::readable))
            type is MessageType.Audio && type.content.voice == null -> file("🎵", type.content.filename, type.content.caption?.let(Mentions::readable))
            type is MessageType.File -> file("📎", type.content.filename, type.content.caption?.let(Mentions::readable))
            kind is MsgLikeKind.Sticker -> kind.body
            kind is MsgLikeKind.Redacted || kind is MsgLikeKind.UnableToDecrypt -> null
            else -> previewText(content)
        }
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
        is TimelineItemContent.State -> when (val state = content.content) {
            is OtherState.RoomPinnedEvents -> when (state.change) {
                RoomPinnedEventsChange.ADDED -> "$sender pinned a message"
                RoomPinnedEventsChange.REMOVED -> "$sender unpinned a message"
                RoomPinnedEventsChange.CHANGED -> "$sender changed the pinned messages"
            }
            else -> "$sender changed the room settings"
        }
        else -> "Unsupported event"
    }

    fun avatarUrl(profile: ProfileDetails): String? = (profile as? ProfileDetails.Ready)?.avatarUrl

    fun nameOf(profile: ProfileDetails): String? = profile.displayName()

    private fun ProfileDetails.displayName(): String? = (this as? ProfileDetails.Ready)?.displayName
}
