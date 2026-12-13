package app.nectar.core.matrix

import app.nectar.core.matrix.media.MediaLoader
import app.nectar.core.matrix.rooms.RoomListRepository
import app.nectar.core.matrix.scheduling.DeviceScheduler
import app.nectar.core.matrix.scheduling.MessageScheduler
import app.nectar.core.matrix.timeline.ConversationTimeline
import java.io.File
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.SyncService

/**
 * Everything the signed-in UI needs from one account: the chat list, opening
 * conversations, and media. Built once sync has been set up, closed on logout.
 *
 * This is the seam the UI depends on, so the FFI types stay in :core:matrix.
 */
class MatrixSession private constructor(
    private val client: Client,
    val rooms: RoomListRepository,
    /** Send-later queue for this account. */
    val scheduler: MessageScheduler,
) : AutoCloseable {

    val userId: String = client.userId()
    val media = MediaLoader(client)

    // Closed with the session so no timeline outlives a logout.
    private val conversations = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<ConversationTimeline, Boolean>(),
    )

    /** Opens the live timeline for [roomId]. The caller must close it. */
    suspend fun openConversation(roomId: String): ConversationTimeline {
        rooms.subscribe(listOf(roomId))
        val room = rooms.room(roomId)
        val conversation = ConversationTimeline(room, room.timeline(), userId) { conversations.remove(it) }
        conversations += conversation
        conversation.start()
        return conversation
    }

    override fun close() {
        conversations.toList().forEach { it.close() }
        scheduler.close()
        rooms.close()
    }

    companion object {
        /**
         * @param scheduledDir where send-later keeps its queue (one file per account)
         * @param deviceScheduler wakes the app for messages the server can't hold
         */
        suspend fun start(
            client: Client,
            syncService: SyncService,
            scheduledDir: File,
            deviceScheduler: DeviceScheduler,
        ): MatrixSession {
            val rooms = RoomListRepository(syncService.roomListService())
            rooms.start()
            return MatrixSession(client, rooms, MessageScheduler(client, scheduledDir, deviceScheduler))
        }
    }
}
