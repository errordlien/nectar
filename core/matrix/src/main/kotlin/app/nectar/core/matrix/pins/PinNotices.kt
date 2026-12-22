package app.nectar.core.matrix.pins

import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.contacts.splitUserId
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.TextStyle
import app.nectar.core.matrix.timeline.TimelineEntry

/**
 * Reads pins made in WhatsApp and Signal. Their mautrix bridges don't set the
 * room's pinned messages; they post an `m.notice` saying "Pinned a message" or
 * "Unpinned a message", as a reply to the message it's about (WhatsApp's since
 * v26.11). It doesn't say how long the pin lasts.
 *
 * Other bridges say nothing Nectar could use: Meta's and Google Messages' don't
 * report which message was pinned.
 */
object PinNotices {

    /** Networks whose bridge reports pins this way. */
    val NETWORKS: Set<Network> = setOf(Network.WhatsApp, Network.Signal)

    fun read(entries: List<TimelineEntry>, ownUserId: String): PinRecords {
        val ownServer = splitUserId(ownUserId)?.second
        var records = PinRecords()
        for (entry in entries) {
            if (entry !is TimelineEntry.Message) continue
            val body = entry.body as? MessageBody.Text ?: continue
            // People can't send notices from those apps, only the bridge can.
            if (body.style != TextStyle.Notice) continue
            val pinned = when (body.body) {
                "Pinned a message" -> true
                "Unpinned a message" -> false
                else -> continue
            }
            val target = entry.inReplyTo?.eventId ?: continue
            // Your own come from you when the bridge double-puppets, else from your ghost.
            if (entry.senderId != ownUserId && Network.fromUserId(entry.senderId, ownServer) !in NETWORKS) continue
            records = records.merge(PinRecords(mapOf(target to PinRecord(pinned, entry.timestampMillis))))
        }
        return records
    }
}
