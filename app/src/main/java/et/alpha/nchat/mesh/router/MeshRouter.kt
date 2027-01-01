package et.alpha.nchat.mesh.router

import et.alpha.nchat.mesh.protocol.FragmentHeader
import et.alpha.nchat.mesh.protocol.LinkTokenProof
import et.alpha.nchat.mesh.protocol.Packet
import et.alpha.nchat.mesh.protocol.PacketCodec
import et.alpha.nchat.mesh.protocol.PacketDecodeException
import et.alpha.nchat.mesh.protocol.PacketSigner
import et.alpha.nchat.mesh.protocol.PacketType
import et.alpha.nchat.mesh.protocol.PacketVerifier
import et.alpha.nchat.mesh.protocol.Verification
import et.alpha.nchat.mesh.protocol.signing
import et.alpha.nchat.mesh.transport.ConnectionEvent
import et.alpha.nchat.mesh.transport.InboundPayload
import et.alpha.nchat.mesh.transport.Transport
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * Flooding with deduplication — no routing tables, no topology knowledge.
 *
 * The whole of the routing policy is the five rules in [onInbound], in order.
 * This class talks to the link layer only through the [Transport] interface and
 * touches no Android framework types, so the entire mesh can be exercised on the
 * JVM against a fake multi-node topology.
 *
 * @param localId this device's 8-byte id (first 8 bytes of SHA-256 of its public key).
 * @param jitter how long to wait before relaying, per routing rule 5. Injected so
 *   tests can pin it; production randomises across [MIN_JITTER_MILLIS]..[MAX_JITTER_MILLIS].
 */
class MeshRouter(
    private val transport: Transport,
    private val localId: ByteArray,
    private val scope: CoroutineScope,
    private val seenCache: SeenCache = SeenCache(),
    /**
     * Which queued packets each neighbour was already handed to carry, keyed by
     * neighbour id plus message id. A [SeenCache] with the queue's own lifetime:
     * nothing in it can outlive the packet it describes. In memory only, so a
     * restart may hand a neighbour the same mail once more, which it drops as a
     * duplicate.
     */
    private val carryLog: SeenCache = SeenCache(
        capacity = CARRY_LOG_CAPACITY,
        expiryMillis = ForwardQueue.DEFAULT_EXPIRY_MILLIS,
    ),
    private val forwardQueue: ForwardQueue? = null,
    private val signer: PacketSigner? = null,
    private val verifier: PacketVerifier = PacketVerifier.AcceptAll,
    private val jitter: () -> Long = {
        Random.nextLong(MIN_JITTER_MILLIS, MAX_JITTER_MILLIS + 1)
    },
    private val rateLimiter: LinkRateLimiter = LinkRateLimiter(),
) {

    init {
        require(localId.size == Packet.PEER_ID_SIZE) {
            "localId must be ${Packet.PEER_ID_SIZE} bytes, was ${localId.size}"
        }
    }

    /**
     * Buffered rather than broadcast, because delivery must not be lossy: a
     * `MutableSharedFlow` with no subscriber attached discards what it is handed,
     * and a discarded packet here is a chat message the user never receives.
     * An unbounded channel holds messages that arrive before the consumer is
     * ready, which is exactly what happens during service startup.
     *
     * The corollary is that this has a *single* consumer — the repository that
     * persists messages. The UI observes Room, not the router.
     */
    private val deliveries = Channel<Packet>(Channel.UNLIMITED)

    /**
     * Packets addressed to this device (or broadcast to everyone), in arrival order.
     *
     * Payloads are still ciphertext. Decryption belongs to `mesh/crypto`'s
     * SessionCipher, which does not exist yet; the router deliberately stops at
     * the routing boundary rather than growing a crypto stub.
     */
    val delivered: Flow<Packet> = deliveries.receiveAsFlow()

    /**
     * Buffered and single-consumer for the same reason as [deliveries]: a lost
     * proof leaves a real contact's link unbound, and its queued messages wait
     * until it reconnects.
     */
    private val proofs = Channel<LinkProof>(Channel.UNLIMITED)

    /**
     * Verified ANNOUNCEs and LINK_PROOFs, each tagged with the link it arrived on. See
     * [LinkBindings] for why the coordinator needs the link and not just the
     * sender.
     */
    val linkProofs: Flow<LinkProof> = proofs.receiveAsFlow()

    /**
     * Message ids the forward queue's cap pushed out; see [ForwardQueue.evictions].
     * Empty when there is no queue.
     */
    val queueEvictions: Flow<ByteArray> = forwardQueue?.evictions ?: emptyFlow()

    /**
     * Ids of our own fragmented messages, one per piece that reached nobody.
     * A picture with a hole in it cannot be put together, however much of it
     * arrived, so the message has failed.
     */
    private val fragmentsLost = Channel<ByteArray>(Channel.UNLIMITED)

    /** See [fragmentsLost]. Meant for a single collector. */
    val brokenTransfers: Flow<ByteArray> = fragmentsLost.receiveAsFlow()

    /**
     * Deliberately the opposite contract to [deliveries], field for field.
     *
     * Delivery is a buffered channel because losing one costs the user a chat
     * message. Losing one of these costs a frame of a pulse animation, so it
     * replays nothing, buffers almost nothing, and drops the oldest event rather
     * than slowing a relay down to keep it. Making this lossless would put an
     * unbounded queue behind a UI that is usually not even on screen.
     */
    private val _relayActivity = MutableSharedFlow<RelayEvent>(
        replay = 0,
        extraBufferCapacity = RELAY_ACTIVITY_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Traffic crossing this device's own links. Lossy on purpose — see the backing field. */
    val relayActivity: SharedFlow<RelayEvent> = _relayActivity.asSharedFlow()

    /** Directly reachable peers, as reported by the transport. */
    private val peers = linkedSetOf<String>()

    private val _droppedMalformed = AtomicLong()
    private val _droppedUnverified = AtomicLong()
    private val _failedForwards = AtomicLong()
    private val _droppedRateLimited = AtomicLong()

    /**
     * Packets discarded because their link was over its [LinkRateLimiter]
     * budget. Above zero means a neighbour sent far more than any normal phone.
     */
    val droppedRateLimited: Long get() = _droppedRateLimited.get()

    /** Packets discarded because they did not parse. Useful as a health signal. */
    val droppedMalformed: Long get() = _droppedMalformed.get()

    /**
     * Packets discarded because they were signed by the wrong key.
     *
     * Counts only outright failures — a packet from a sender whose key we do not
     * hold is not counted here, because nothing was disproved about it.
     * A number above zero means someone is forging sender ids.
     */
    val droppedUnverified: Long get() = _droppedUnverified.get()

    /**
     * Relay attempts that failed because the peer had gone by the time we sent.
     *
     * Still counted now that [forwardQueue] recovers them, because a rising
     * count is a useful health signal even when nothing is lost: it means the
     * transport's view of who is reachable is running ahead of reality.
     */
    val failedForwards: Long get() = _failedForwards.get()

    private val started = AtomicBoolean(false)

    /**
     * Begins routing. Returns the supervising job so a foreground service can
     * cancel the whole router in one call.
     *
     * Guarded against a second call: a service restarted in place would otherwise
     * attach a duplicate set of collectors to the same transport.
     *
     * @throws IllegalStateException if called twice.
     */
    fun start(): Job {
        check(started.compareAndSet(false, true)) { "MeshRouter.start() called twice" }
        return scope.launch {
            launch { transport.connectionEvents.collect(::onConnectionEvent) }
            launch { transport.incoming.collect(::onInbound) }
            launch { transport.undelivered.collect(::onUndelivered) }
        }
    }

    /**
     * Injects a locally-composed packet into the mesh.
     *
     * The id is marked seen first, so that when the packet floods back from a
     * neighbour it is dropped as a duplicate rather than delivered to our own UI
     * or relayed a second time.
     *
     * @return true if at least one peer took the packet. False means the mesh is
     *   currently empty — the packet is not lost, it simply never left, and the
     *   caller decides whether to retry.
     */
    suspend fun originate(packet: Packet): Boolean {
        // Signed here rather than where the packet is built, because this is the
        // one point every outgoing packet passes through. A packet the queue
        // replays is already signed and is re-sent verbatim, so nothing is
        // signed twice and a replay stays byte-identical to the original.
        val signed = signer?.signing(packet) ?: packet

        seenCache.markSeen(signed.messageId)
        if (transport.broadcast(PacketCodec.encode(signed)) > 0) return true

        // Nobody was in range. Hold it rather than lose it — the queue is what
        // makes composing a message with the mesh empty a delay instead of a
        // silent failure.
        enqueueForLater(signed)
        return false
    }

    /**
     * Signs [packet] and hands it to one link only, never to the queue.
     *
     * For what is about the link itself (a LINK_PROOF): it means nothing to
     * anyone else and nothing an hour later. Also for a copy of a recent
     * greeting, which keeps its id so that peers who already heard it drop it
     * (see `GreetingCache`).
     *
     * @return false if the link was already gone.
     */
    suspend fun sendOnLink(endpointId: String, packet: Packet): Boolean {
        val signed = signer?.signing(packet) ?: packet
        seenCache.markSeen(signed.messageId)
        return transport.send(endpointId, PacketCodec.encode(signed))
    }

    /**
     * Hands a peer everything the queue was holding for it, plus anything queued
     * for broadcast, plus up to [CARRY_LIMIT] packets it could carry towards
     * someone else.
     *
     * Called when a peer connects — routing rule "on each new peer connection,
     * offer queued messages addressed to that peer". The two ids are different
     * namespaces and both are needed: [recipientId] is the 8-byte protocol id
     * the queue is keyed by, [endpointId] is the link-layer address to send to.
     * Resolving one to the other is `NearbyTransport`'s job, not the router's,
     * which is why the caller passes both.
     *
     * The carried packets are why a chain of phones can deliver. Without them,
     * mail composed with nobody in range waits for its recipient in person, and
     * a friend who walks from here to where the recipient is cannot take it
     * along. They are copies: each stays queued here until its recipient turns
     * up or it expires. The neighbour treats one like any relayed packet, so it
     * pays a hop and is queued there in turn; ttl bounds the chain.
     *
     * @return the packets the peer actually took. The caller needs the identity
     *   of each one, not just a count, to advance the matching database rows.
     *   Carried packets are included: one of our own leaving this phone in a
     *   neighbour's hands is `sent`, as when flooding hands it to a relay.
     */
    suspend fun offerQueued(recipientId: ByteArray, endpointId: String): List<Packet> {
        val queue = forwardQueue ?: return emptyList()

        val entries = queue.takeFor(recipientId)
        val delivered = ArrayList<Packet>()
        val undelivered = ArrayList<QueuedPacket>()
        for (entry in entries) {
            // Sent as stored, with whatever ttl it was queued at. Re-decrementing
            // here would charge the packet a hop it never travelled.
            if (transport.send(endpointId, PacketCodec.encode(entry.packet))) {
                delivered.add(entry.packet)
            } else {
                undelivered.add(entry)
            }
        }
        queue.restore(undelivered)

        val carriable = queue.carriableBy(recipientId, CARRY_LIMIT) { entry ->
            carryLog.contains(carryKey(recipientId, entry.packet))
        }
        for (entry in carriable) {
            if (transport.send(endpointId, PacketCodec.encode(entry.packet))) {
                carryLog.markSeen(carryKey(recipientId, entry.packet))
                delivered.add(entry.packet)
            } else {
                _failedForwards.incrementAndGet()
            }
        }
        return delivered
    }

    private fun carryKey(neighbour: ByteArray, packet: Packet): ByteArray = neighbour + packet.messageId

    /**
     * Withdraws queued packets the user no longer wants sent; see
     * [ForwardQueue.cancel]. A packet already handed to a neighbour is out of
     * reach, and nothing here pretends otherwise.
     *
     * @return how many queued packets were dropped.
     */
    suspend fun cancelQueued(messageIds: List<ByteArray>): Int =
        forwardQueue?.cancel(messageIds) ?: 0

    /**
     * Queues a packet that found no route.
     *
     * Only MESSAGE, ACK and TIMER packets are worth holding; a TIMER carries a
     * choice the user made, as lasting as a message. An ANNOUNCE or a
     * KEY_EXCHANGE is only meaningful in the moment it is sent, and replaying a
     * stale one hours later says something untrue about the mesh's current shape.
     *
     * An ACK is held for the same reason its message was: the sender it answers
     * may have walked out of range, and a receipt that arrives hours late still
     * turns "sent" into the truth, "delivered".
     */
    private suspend fun enqueueForLater(packet: Packet) {
        if (packet.type !in STORE_AND_FORWARD_TYPES) return
        forwardQueue?.enqueue(packet)
    }

    /**
     * Takes back a packet the link layer had accepted and then lost, because the
     * neighbour was already walking away.
     *
     * Held like one that found nobody, under the same rules: our own, or a
     * relayed one whose signature checks out. If it did arrive after all, the
     * recipient drops the second copy by its id.
     *
     * A fragment is not held: its siblings are long gone when the recipient is
     * back. Of our own, the message it belonged to is reported instead.
     */
    private fun onUndelivered(bytes: ByteArray) {
        val packet = runCatching { PacketCodec.decode(bytes) }.getOrNull() ?: return
        _failedForwards.incrementAndGet()
        val isOurs = packet.senderId.contentEquals(localId)
        if (packet.type == PacketType.FRAGMENT) {
            if (isOurs) FragmentHeader.parse(packet.payload)?.let { fragmentsLost.trySend(it.messageId) }
            return
        }
        if (!isOurs && verifier.verify(packet) != Verification.VALID) return
        // Its own coroutine: a full phone refuses the write, and that must not end
        // the collector, and routing with it.
        scope.launch { enqueueForLater(packet) }
    }

    private fun onConnectionEvent(event: ConnectionEvent) {
        synchronized(peers) {
            when (event) {
                is ConnectionEvent.Connected -> peers.add(event.peerId)
                is ConnectionEvent.Disconnected -> {
                    peers.remove(event.peerId)
                    rateLimiter.forget(event.peerId)
                }
            }
        }
    }

    /** The five routing rules from the engineering handbook, in order. */
    private fun onInbound(inbound: InboundPayload) {
        // Before anything that costs: decoding, the Ed25519 check and a dedup
        // slot are exactly what a flood is trying to make us spend.
        if (!rateLimiter.tryAcquire(inbound.fromPeer)) {
            _droppedRateLimited.incrementAndGet()
            return
        }

        // A peer that sends us garbage must not take the router down with it, so
        // a parse failure is counted and dropped rather than thrown at the collector.
        val decoded = try {
            PacketCodec.decode(inbound.bytes)
        } catch (e: PacketDecodeException) {
            _droppedMalformed.incrementAndGet()
            return
        }
        // ttl is unsigned, so a hostile relay can raise it. Every build starts
        // packets at DEFAULT_TTL, so anything above it is forged: clamped rather
        // than dropped, because the packet itself may be genuine. Unclamped, a
        // ttl of 255 floods far past the intended radius and reads as -249 hops.
        val packet = if (decoded.ttl > Packet.DEFAULT_TTL) decoded.copy(ttl = Packet.DEFAULT_TTL) else decoded

        // Ahead of both dedup and verification, because the claim being made is
        // only that bytes crossed this link — which a duplicate or a forgery does
        // as much as a message the user ends up reading. Waiting until a packet
        // has earned delivery would leave the busiest links, the ones carrying
        // other people's traffic, looking idle.
        _relayActivity.tryEmit(RelayEvent(inbound.fromPeer, RelayEvent.Direction.IN))

        // Rule 1, early: a copy we already handled is dropped before the
        // Ed25519 check. In a dense cluster most arrivals are duplicates, and
        // verifying each one costs CPU and battery for nothing. contains()
        // only reads, so this claims no slot in the cache.
        if (seenCache.contains(packet.messageId)) return

        // Verified before the dedup cache is written, deliberately. markSeen is
        // what claims a slot in a bounded LRU, so verifying afterwards would let
        // an attacker evict genuine entries with forged ids and get real
        // messages re-relayed or dropped.
        val verification = verifier.verify(packet)
        if (verification == Verification.INVALID) {
            _droppedUnverified.incrementAndGet()
            return
        }

        // Rules 1 and 2 again, atomically: the early check above can race with
        // another transport delivering the same packet. See SeenCache.markSeen.
        if (!seenCache.markSeen(packet.messageId)) return

        // Only a first sighting counts: a duplicate is a copy someone else
        // carried, and a replay inside the seen-cache window is dropped above.
        if (packet.type == PacketType.ANNOUNCE && verification == Verification.VALID) {
            proofs.trySend(LinkProof(inbound.fromPeer, packet.senderId.copyOf()))
        }

        // A link proof is about the link it came in on and nothing else: never
        // delivered, never relayed, whatever its ttl claims (ttl is unsigned).
        if (packet.type == PacketType.LINK_PROOF) {
            val proof = LinkTokenProof.parse(packet.payload)
            if (verification == Verification.VALID && proof != null) {
                proofs.trySend(LinkProof(inbound.fromPeer, packet.senderId.copyOf(), proof.tokenDigest))
            }
            return
        }

        // Rule 3: deliver anything addressed to us or to everyone — but only if
        // we could actually check who sent it.
        //
        // An UNKNOWN_SENDER packet still relays. A relay has usually never met
        // the device that originated what it is carrying, so refusing to forward
        // what it cannot verify would stop multi-hop delivery working at all.
        // The cost is that an unknown sender can still occupy dedup slots; that
        // is inherent to relaying for strangers and bounded by the LRU.
        val isForUs = packet.recipientId.contentEquals(localId)
        if (verification == Verification.VALID && (isForUs || packet.isBroadcast)) {
            deliveries.trySend(packet)
            // A unicast that has arrived is finished travelling. A broadcast is
            // for us *and* for everyone past us, so it falls through to relaying.
            if (isForUs) return
        } else if (isForUs) {
            // Addressed to us but unverifiable: nothing to relay onward, and
            // nothing we are willing to show the user.
            return
        }

        // Rule 4: spend a hop. Null means the budget ran out and this is the last stop.
        val relayed = packet.decrementTtl() ?: return

        // Relayed live for anyone, as above, but held for later only when the
        // signature checked out. Signing needs no registration, so without this
        // one modified phone could send ~500 packets from made-up senders, push
        // every genuine entry out of the bounded queue (our own queued messages
        // included), and have the junk carried to each neighbour we meet. A
        // relay that has met the sender, which is the store-and-forward path the
        // queue exists for, has its announcement and verifies it.
        val holdIfStuck = verification == Verification.VALID

        // Rule 5: jitter before relaying, so neighbours who received the same
        // packet in the same instant do not all transmit on top of each other.
        // Each relay gets its own coroutine; otherwise one packet's jitter would
        // stall every packet queued behind it in the collector.
        scope.launch {
            delay(jitter())
            forward(relayed, arrivedFrom = inbound.fromPeer, holdIfStuck = holdIfStuck)
        }
    }

    /**
     * Sends [packet] to every connected peer except the one it came from.
     *
     * This walks the peer set rather than calling [Transport.broadcast] because
     * broadcast has no way to express the exclusion, and echoing a packet back
     * down the link it arrived on is the cheapest loop in the mesh.
     */
    private suspend fun forward(packet: Packet, arrivedFrom: String, holdIfStuck: Boolean) {
        val targets = synchronized(peers) { peers.filterTo(ArrayList()) { it != arrivedFrom } }
        if (targets.isEmpty()) {
            // A dead end: we are the only device this packet reached. Holding it
            // is what turns a chain of phones that are never all in range at once
            // into a delivery path.
            if (holdIfStuck) enqueueForLater(packet)
            return
        }

        // Re-encoding with a decremented ttl leaves the signature valid: the
        // signed region excludes the ttl byte precisely so a relay can spend a hop
        // without invalidating end-to-end authentication. See PacketCodec.signedBytes.
        val bytes = PacketCodec.encode(packet)
        var delivered = 0
        for (peer in targets) {
            if (transport.send(peer, bytes)) {
                delivered++
                // Only on a send the transport accepted. A failed forward means
                // the peer was already gone, and nothing crossed that link.
                _relayActivity.tryEmit(RelayEvent(peer, RelayEvent.Direction.OUT))
            } else {
                _failedForwards.incrementAndGet()
            }
        }

        // Queued only when every target failed. One peer taking it is enough for
        // flooding to carry it onward, and queuing then would duplicate a packet
        // that is already travelling.
        if (delivered == 0 && holdIfStuck) enqueueForLater(packet)
    }

    companion object {
        /** Packet types the forward queue holds when nobody is in range. */
        private val STORE_AND_FORWARD_TYPES = setOf(PacketType.MESSAGE, PacketType.ACK, PacketType.TIMER)

        /**
         * Most packets handed to one neighbour to carry per connection. Each is
         * at most 180 bytes, so this is a few kilobytes of radio time: enough to
         * matter for a small group, too little to flood a phone that only
         * walked past.
         */
        const val CARRY_LIMIT: Int = 32

        /** Neighbour-and-packet pairs remembered; [CARRY_LIMIT] each for many neighbours. */
        private const val CARRY_LOG_CAPACITY: Int = 2000

        /** Rule 5's jitter window, in milliseconds. */
        const val MIN_JITTER_MILLIS: Long = 50
        const val MAX_JITTER_MILLIS: Long = 500

        /**
         * Room for a short burst — one packet arriving and being fanned out to a
         * handful of neighbours — and no more. A consumer that cannot keep up
         * with a pulse animation is one that should be dropping frames.
         */
        private const val RELAY_ACTIVITY_BUFFER: Int = 16
    }
}

/**
 * A packet crossing one of this device's links, in one direction.
 *
 * [endpointId] is a *link-layer* id, the same namespace as
 * [InboundPayload.fromPeer] and emphatically not the packet's 8-byte protocol
 * `senderId` — resolving one to the other belongs to the transport. Nothing here
 * says anything about traffic elsewhere in the mesh: a relay two hops away
 * carrying a conversation neither party can hear is invisible from this device,
 * and this flow must never be dressed up as a view of the whole network.
 */
data class RelayEvent(val endpointId: String, val direction: Direction) {

    /** Which way the bytes went across the link. */
    enum class Direction {

        /** A peer handed us a packet. */
        IN,

        /** We handed a peer a packet to carry onward. */
        OUT,
    }
}
