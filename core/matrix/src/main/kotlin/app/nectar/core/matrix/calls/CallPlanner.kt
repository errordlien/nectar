package app.nectar.core.matrix.calls

import app.nectar.core.matrix.contacts.Identity
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.contacts.Person

/**
 * One way to call the person (or group) in a chat. Bridges can't carry call
 * audio, so an [Kind.App] route means "open this network's own app on that
 * contact"; a [Kind.Phone] route is a plain phone call.
 */
data class CallRoute(
    val kind: Kind,
    /** Null for [Kind.Phone]. */
    val network: Network?,
    /** The account on that network (a bridge ghost or a Matrix user); null for groups. */
    val userId: String?,
    /** A chat with them on that network, if any. */
    val roomId: String?,
    /** E.164 (`+61…`) when known. For [Kind.Phone] it's the number to dial. */
    val phoneNumber: String?,
    /** This is the network of the chat that's open. */
    val isCurrentChat: Boolean,
    /** Their name, to find them in the phone's contacts when there's no number. */
    val displayName: String? = null,
    /**
     * Numbers the person's other linked accounts revealed (say, their WhatsApp
     * number on a Signal route). Usually the same phone, so they're good hints
     * for finding them in the phone's contacts or the app, but not proof.
     */
    val otherNumbers: List<String> = emptyList(),
    /** The person's other names (merged name, other networks' names), for the same lookup. */
    val otherNames: List<String> = emptyList(),
) {
    enum class Kind { App, Phone }
}

/**
 * Works out how a chat's person can be called. Pure, so it's tested without
 * Android; the app turns routes into intents.
 *
 * A linked contact gives one route per network they're on, with the open
 * chat's network first, then any phone numbers the bridges revealed.
 */
object CallPlanner {

    /**
     * @param person the linked contact for this chat, if it's a one-to-one chat.
     * @param partnerId the other person in a one-to-one chat that isn't linked to anyone.
     * @param chatNetwork which network the open chat is on; null or [Network.Matrix] for plain Matrix.
     * @param partnerName the unlinked partner's display name.
     */
    fun routes(
        roomId: String,
        person: Person?,
        partnerId: String?,
        chatNetwork: Network?,
        partnerName: String? = null,
    ): List<CallRoute> {
        val current = chatNetwork ?: Network.Matrix
        val identities: List<Identity> = when {
            person != null -> person.identities
            partnerId != null -> listOf(Identity(partnerId, current, partnerName, null, roomIds = listOf(roomId)))
            // A group: the only option is the group's own network.
            else -> return listOf(CallRoute(CallRoute.Kind.App, current, null, roomId, null, isCurrentChat = true))
        }
        val inThisChat = identities.firstOrNull { roomId in it.roomIds }
            ?: identities.firstOrNull { it.network == current }
        val ordered = listOfNotNull(inThisChat) + identities.filter { it !== inThisChat }

        val allNumbers = ordered.mapNotNull { it.phoneNumber() }.distinct()
        val allNames = (listOfNotNull(person?.networkName, partnerName) + ordered.mapNotNull { it.displayName }).distinct()

        val routes = mutableListOf<CallRoute>()
        val seen = mutableSetOf<Network>()
        ordered.forEach { identity ->
            // One route per network; several accounts on one network open the same app.
            if (!seen.add(identity.network)) return@forEach
            val isCurrent = identity === inThisChat
            val number = identity.phoneNumber()
            val name = identity.displayName ?: person?.networkName ?: partnerName
            routes += CallRoute(
                kind = CallRoute.Kind.App,
                network = identity.network,
                userId = identity.userId,
                roomId = if (isCurrent) roomId else identity.roomIds.firstOrNull(),
                phoneNumber = number,
                isCurrentChat = isCurrent,
                displayName = name,
                otherNumbers = allNumbers - listOfNotNull(number).toSet(),
                otherNames = allNames - listOfNotNull(name).toSet(),
            )
        }
        allNumbers.forEach { number ->
            routes += CallRoute(CallRoute.Kind.Phone, null, null, null, number, isCurrentChat = false)
        }
        return routes
    }

    // Not every identity went through the contacts directory (an unlinked DM
    // is built from its partner id alone), so also read the ghost id itself.
    private fun Identity.phoneNumber(): String? = NativeLinks.phoneNumber(userId, network, identifiers)
}
