package et.alpha.nchat.ui.peers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import et.alpha.nchat.data.db.BROADCAST_CONVERSATION_ID
import et.alpha.nchat.data.db.ConversationSummary
import et.alpha.nchat.data.db.PeerEntity
import et.alpha.nchat.data.db.directConversationId
import et.alpha.nchat.data.db.isKept
import et.alpha.nchat.data.db.preferredName
import et.alpha.nchat.data.db.toHexId
import et.alpha.nchat.data.repo.MessageRepository
import et.alpha.nchat.data.repo.PeerRepository
import et.alpha.nchat.data.settings.DisplayNameStore
import et.alpha.nchat.data.settings.MeshEnabledStore
import et.alpha.nchat.mesh.MeshCoordinator
import et.alpha.nchat.mesh.protocol.Quote
import et.alpha.nchat.mesh.transport.NearbyTransport
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn

/** One row in the peer list. */
data class PeerRow(
    /** Hex peer id, or null for the broadcast row. */
    val peerId: String?,
    val label: String,
    /** Reachable this instant, as opposed to merely known about. */
    val isOnline: Boolean,
    val lastMessage: String?,
    val unreadCount: Int,
    /**
     * Whether the user has confirmed this peer's key out of band, by QR.
     *
     * False covers two very different situations that the UI deliberately does
     * not distinguish: a peer whose key arrived over the radio and was accepted
     * on trust, and one whose key we do not have at all. Neither has been
     * checked by a human, and telling them apart would invite the user to treat
     * the first as safe.
     */
    val isVerified: Boolean = false,
    /**
     * Links between here and this peer — 1 for a direct neighbour — or null when
     * we have no idea, which is the honest answer for a peer we have only ever
     * read out of the database.
     *
     * Certain for a connected peer and a guess for everyone else, because a
     * multi-hop reading comes from `ttl`, which the packet signature deliberately
     * skips so relays can spend a hop. Anything drawing rings from this is
     * drawing an unauthenticated hint. See `MeshCoordinator.observedHops`.
     */
    val hops: Int? = null,
    /**
     * When a packet last crossed the link between this device and this peer, as
     * epoch millis, or null if none has this session.
     *
     * Reads "traffic passed between us just now", and nothing wider. This device
     * can only see its own links: peer B relaying for peer C somewhere out in the
     * mesh is invisible from here, so an idle-looking node may be the busiest one
     * in the room.
     */
    val lastRelayAt: Long? = null,
    /** When this phone last heard from the peer, by its own clock; 0 if never. */
    val lastSeenAt: Long = 0L,
    /** [lastMessage] is a picture, so it has no text to show. */
    val lastMessageIsImage: Boolean = false,
) {
    val isBroadcast: Boolean get() = peerId == null

    /**
     * Bars to light for this peer.
     *
     * Full or none, because full or none is all this device actually knows.
     * Nearby Connections reports no RSSI — a peer is either connected or it is
     * not — and inventing three intermediate levels from nothing would be exactly
     * the kind of confident lie the state-honesty rule exists to prevent. When a
     * transport starts reporting link quality (`BleTransport` gets
     * `ScanResult.rssi`), this property is the only place that has to change.
     *
     * It lives on the row rather than on the list screen so that the radar and
     * the list cannot end up disagreeing about how strong a link is. Deliberately
     * not a `Transport` member: `NearbyTransport` would implement it as "no idea"
     * forever, and an interface method with one honest answer is dead weight.
     *
     * On the broadcast row the same rule reads as "is the mesh reachable at all",
     * since that row is online exactly when at least one peer is.
     */
    val signalLevel: Int get() = if (isOnline) SIGNAL_BARS else 0
}

/** Bars a reachable peer lights, matching `SignalBars`' own default. */
private const val SIGNAL_BARS = 4

/** A peer the transport has a live link to is, by definition, one hop away. */
private const val DIRECT_HOPS = 1

data class PeerListState(
    val rows: List<PeerRow> = emptyList(),
    val onlineCount: Int = 0,
    val selfId: String = "",
    /** The name this device announces, or null when it has none. */
    val selfName: String? = null,
)

/**
 * How a peer is named in the list: the user's nickname for them or their
 * chosen name, with the short id beside it, or the short id alone.
 *
 * The id stays even when a name is known. A name is whatever the peer typed,
 * and two strangers can both be "Maya"; eight hex characters derived from the
 * key are the part nobody can pick for themselves.
 */
private const val SHORT_ID_CHARS = 8

/**
 * How long an unkept stranger stays listed after it was last heard.
 *
 * An hour keeps everyone around you this afternoon reachable from the list,
 * while a festival's worth of passers-by drops off by evening instead of
 * burying the contacts. The rows are not deleted; see `PeerDao.pruneStrangers`
 * for that.
 */
internal const val STRANGER_LISTED_MS: Long = 60 * 60 * 1000L

/**
 * Whether [peer] gets a row: kept (see [isKept]), on a proven link this
 * instant, or heard within [STRANGER_LISTED_MS] of [now].
 */
internal fun isListed(peer: PeerEntity, hasThread: Boolean, isOnline: Boolean, now: Long): Boolean =
    peer.isKept(hasThread) || isOnline || peer.lastSeenAt >= now - STRANGER_LISTED_MS

/**
 * The order of the peer rows: reachable peers first, then the rest by who was
 * heard from most recently. Someone standing next to you matters more than
 * someone you spoke to yesterday, and yesterday more than last month.
 *
 * Reachable peers sort by label among themselves, not by last seen: they all
 * announce every few seconds, and rows that swapped places on each announcement
 * would move under the user's finger. The label also breaks ties, so the order
 * never depends on what order the database returned.
 */
internal val peerRowOrder: Comparator<PeerRow> =
    compareByDescending<PeerRow> { it.isOnline }
        .thenByDescending { if (it.isOnline) 0L else it.lastSeenAt }
        .thenBy { it.label }

internal fun peerLabel(displayName: String?, peerId: String): String {
    val shortId = peerId.take(SHORT_ID_CHARS)
    return if (displayName.isNullOrBlank()) shortId else "$displayName · $shortId"
}

/**
 * Which contact a relay over [endpointId] is shown against, or null when the
 * link has not proved who is on the other end. Kept separate so the rule is
 * tested without a transport.
 */
internal fun pulsePeerId(
    endpointId: String,
    isBound: (String) -> Boolean,
    peerIdFor: (String) -> String?,
): String? = if (isBound(endpointId)) peerIdFor(endpointId) else null

@HiltViewModel
class PeerListViewModel @Inject constructor(
    peers: PeerRepository,
    messages: MessageRepository,
    private val transport: NearbyTransport,
    coordinator: MeshCoordinator,
    displayNames: DisplayNameStore,
    private val mesh: MeshEnabledStore,
) : ViewModel() {

    val selfId: String = coordinator.selfId

    /** False while the user has the mesh turned off; the list says so. */
    val meshEnabled: StateFlow<Boolean> = mesh.enabled

    fun turnMeshOn() {
        mesh.setEnabled(true)
    }

    /**
     * Relay pulses folded into "when did a packet last cross this peer's link".
     *
     * The router speaks link-layer endpoint ids and the rows are keyed by
     * protocol peer ids; the two namespaces are resolved here, which is the first
     * point that holds both the transport and the roster. Only a link that
     * proved its peer id is credited: the advertised name is the other phone's
     * own claim, so a stranger advertising a contact's id would otherwise make
     * that contact's node pulse. Anything else is dropped rather than guessed at.
     *
     * Cold, so it accumulates only while the screen is watching. Restarting empty
     * costs nothing: these timestamps drive a momentary animation, and a pulse
     * that happened while the list was closed is not one anybody missed.
     */
    private val relayActivity: Flow<Map<String, Long>> = coordinator.relayActivity
        .mapNotNull { event ->
            pulsePeerId(event.endpointId, coordinator::isLinkBound) { transport.peerIdFor(it)?.toHexId() }
        }
        .runningFold(emptyMap<String, Long>()) { active, peerId ->
            active + (peerId to System.currentTimeMillis())
        }

    /**
     * Online status comes from the transport, not from
     * `PeerRepository.observeActivePeers`.
     *
     * That method takes `now` as a parameter, evaluated once when the flow is
     * built — a long-lived subscription would freeze its freshness window and
     * keep showing peers as present long after they walked away. So the database
     * supplies the roster and the coordinator's bound links who is actually
     * reachable.
     */
    val state: StateFlow<PeerListState> = combine(
        peers.observePeers(),
        messages.observeConversations(),
        transport.connectedPeers.combine(coordinator.boundPeers, ::Pair),
        coordinator.observedHops,
        relayActivity,
    ) { knownPeers, conversations, (endpoints, online), observedHops, relayedAt ->
        // Any named link counts for the broadcast thread, since a stranger
        // relays broadcasts as well as anyone. A contact is online, and one hop
        // away, only on a link that proved it: `boundPeers`.
        val nearby = endpoints.count { transport.peerIdFor(it) != null }
        val byConversation = conversations.associateBy { it.conversation.id }

        val broadcastRow = byConversation[BROADCAST_CONVERSATION_ID].toBroadcastRow(nearby)
        // Read per emission, not frozen when the flow was built; a stranger
        // goes off the list at the next change of anything above.
        val now = System.currentTimeMillis()
        val peerRows = knownPeers.mapNotNull { peer ->
            val summary = byConversation[directConversationId(peer.id)]
            if (!isListed(peer, summary != null, peer.id in online, now)) return@mapNotNull null
            PeerRow(
                peerId = peer.id,
                label = peerLabel(peer.preferredName, peer.id),
                isOnline = peer.id in online,
                lastMessage = summary?.lastMessageBody?.let(Quote::replyText),
                unreadCount = summary?.unreadCount ?: 0,
                isVerified = peer.isVerified,
                // A live link is the one distance this device actually knows, so
                // it wins outright over anything read off a ttl. The observed map
                // only ever answers for peers we cannot reach directly.
                hops = if (peer.id in online) DIRECT_HOPS else observedHops[peer.id],
                lastRelayAt = relayedAt[peer.id],
                lastSeenAt = peer.lastSeenAt,
                lastMessageIsImage = summary?.lastMessageIsImage ?: false,
            )
        }.sortedWith(peerRowOrder)

        PeerListState(
            rows = listOf(broadcastRow) + peerRows,
            onlineCount = nearby,
            selfId = selfId,
        )
    }.combine(displayNames.displayName) { list, name -> list.copy(selfName = name) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = PeerListState(selfId = selfId, selfName = displayNames.displayName.value),
        )

    private fun ConversationSummary?.toBroadcastRow(onlineCount: Int) = PeerRow(
        peerId = null,
        label = "Everyone",
        isOnline = onlineCount > 0,
        lastMessage = this?.lastMessageBody?.let(Quote::replyText),
        unreadCount = this?.unreadCount ?: 0,
        lastMessageIsImage = this?.lastMessageIsImage ?: false,
    )

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
