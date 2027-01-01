package et.alpha.nchat.mesh

import et.alpha.nchat.data.db.BROADCAST_CONVERSATION_ID
import et.alpha.nchat.data.db.DeliveryState
import et.alpha.nchat.data.db.MessageEntity
import et.alpha.nchat.data.db.directConversationId
import et.alpha.nchat.data.db.hexIdToBytes
import et.alpha.nchat.data.db.newMessageId
import et.alpha.nchat.data.db.peerIdOfDirect
import et.alpha.nchat.data.db.toHexId
import et.alpha.nchat.data.media.AttachmentStore
import et.alpha.nchat.data.media.ImagePolicy
import et.alpha.nchat.data.repo.MessageRepository
import et.alpha.nchat.mesh.crypto.LocalIdentity
import et.alpha.nchat.mesh.protocol.Attachment
import et.alpha.nchat.mesh.protocol.Fragmenter
import et.alpha.nchat.mesh.protocol.MessagePacket
import et.alpha.nchat.mesh.protocol.Packet
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay

/** What happened to a message the user tried to send. */
sealed interface SendResult {

    /** Stored and handed to at least one peer. */
    data object Sent : SendResult

    /**
     * Stored, but nobody was in range to take it.
     *
     * Not an error: the row stays PENDING and goes out when a peer appears —
     * for as long as the forward queue holds it. After that the row is FAILED
     * and the user can resend it; see [pendingExpiryCutoff].
     */
    data object Pending : SendResult

    /** Rejected before storage: an empty or over-length body, or a resend that cannot happen. */
    data class Rejected(val reason: SendFailure) : SendResult

    /**
     * Stored, but the transfer could not finish; the row is FAILED.
     *
     * Only fragmented messages end up here. They are not store-and-forwarded, so
     * an empty mesh is a real failure the user needs to hear about rather than
     * the quiet "will go out later" of [Pending].
     */
    data class Failed(val reason: SendFailure) : SendResult
}

/**
 * The packet to put on the air for [packet], or null to hold it.
 *
 * Broadcasts go out as they are. A direct message goes out only sealed: when
 * [seal] has no agreement key for the recipient it returns null, and so does
 * this. The old fallback sent such a message in the clear, readable by every
 * relay in the path, after a restart or before the peer had announced. Holding
 * it costs a delay until the key arrives; sending it costs the content.
 */
internal fun sealOrHold(packet: Packet, seal: (Packet) -> ByteArray?): Packet? {
    if (packet.isBroadcast) return packet
    val ciphertext = seal(packet) ?: return null
    return packet.copy(payload = ciphertext)
}

/**
 * Our outgoing rows to [peerHex] that were held for want of its agreement key.
 *
 * Only single-packet text: fragmented messages (long text, images) are never
 * held — they fail at send time, because fragments are not store-and-forwarded
 * and the receiver's reassembly window would long have closed.
 */
internal fun heldFor(peerHex: String, pending: List<MessageEntity>): List<MessageEntity> =
    pending.filter { row ->
        row.isOutgoing &&
            row.deliveryState == DeliveryState.PENDING &&
            row.conversationId == directConversationId(peerHex) &&
            !goesInFragments(row)
    }

/** Whether [row] goes out as FRAGMENT packets, which are never queued or held. */
private fun goesInFragments(row: MessageEntity): Boolean =
    row.attachmentFile != null || !MessagePacket.fits(row.body)

/**
 * The rows of [pending] whose transfer ended with the process: a picture or a
 * long text written before [startedAt], when this process took over the mesh.
 *
 * Android may kill the app at any moment, and then nothing is left to mark the
 * row. It said `queued` for a day, for fragments that wait in no queue, and a
 * queued row offers neither a resend nor a delete.
 */
internal fun interruptedTransfers(pending: List<MessageEntity>, startedAt: Long): List<MessageEntity> =
    pending.filter { row ->
        row.isOutgoing &&
            row.deliveryState == DeliveryState.PENDING &&
            row.timestamp < startedAt &&
            goesInFragments(row)
    }

/**
 * Sends [held] rows in order and moves each to SENT only once [transmit] says
 * it went out.
 *
 * A row [transmit] could not send (still no key, or the router threw) stays
 * PENDING for the next release, and the rows after it still go: one bad row
 * must not strand the rest of the thread behind it.
 *
 * @return how many rows were moved to SENT.
 */
internal suspend fun sendHeld(
    held: List<MessageEntity>,
    transmit: suspend (MessageEntity) -> Boolean,
    markSent: suspend (String) -> Boolean,
): Int {
    var sent = 0
    for (row in held) {
        if (transmit(row) && markSent(row.id)) sent++
    }
    return sent
}

/**
 * Where a resend of [message] goes, or null when it is not ours to resend.
 *
 * Only our own FAILED rows. A PENDING one is still on its way (queued, or held
 * for a key) and a resend would put two copies on the air; a SENT or DELIVERED
 * one has already left. The inner null is the broadcast thread, which is why the
 * answer is wrapped: "to everyone" and "not at all" must not look alike.
 */
internal fun resendTarget(message: MessageEntity): ResendTarget? {
    if (!message.isOutgoing || message.deliveryState != DeliveryState.FAILED) return null
    if (message.conversationId == BROADCAST_CONVERSATION_ID) return ResendTarget(null)
    return peerIdOfDirect(message.conversationId)?.let(::ResendTarget)
}

/** @property recipientHexId the peer to resend to, or null for everyone. */
internal data class ResendTarget(val recipientHexId: String?)

/** The thread a message to [recipientHexId] belongs in; null is everyone. */
internal fun conversationIdFor(recipientHexId: String?): String =
    recipientHexId?.let(::directConversationId) ?: BROADCAST_CONVERSATION_ID

/**
 * The outbound path: what the user sends becomes a row, then packets.
 *
 * Split out of [MeshCoordinator] like [InboundHandler], and for the same
 * reason: the rules here (a row before a packet, nothing in the clear, a failed
 * transfer never shown as queued) can be tested on the JVM with a fake radio.
 *
 * Nothing here chooses a scope. [MeshCoordinator] runs every entry point in the
 * mesh's own, so a send outlives the screen it was started from.
 *
 * @param encrypt seals (peer id, message id, plaintext), or null without the peer's key.
 * @param originate puts a packet on the air and says whether anybody took it.
 */
internal class OutboundSender(
    private val identity: LocalIdentity,
    private val messages: MessageRepository,
    private val attachments: AttachmentStore,
    private val transfers: TransferTracker,
    private val encrypt: (ByteArray, ByteArray, ByteArray) -> ByteArray?,
    private val originate: suspend (Packet) -> Boolean,
    private val log: MeshLog,
) {

    // Lazy: the first read opens the Keystore, which does not belong in a constructor.
    private val selfId: String by lazy { identity.peerId.toHexId() }

    /** Ids of failed rows a [resend] is working on right now. */
    private val resending: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Sends what was held for [peerHex], now that its agreement key is known. */
    suspend fun releaseHeld(peerHex: String) {
        val held = heldFor(peerHex, messages.pendingOutgoingIn(directConversationId(peerHex)))
        if (held.isEmpty()) return
        log.info("key for ${Packet.tag(peerHex.hexIdToBytes())} arrived, sending ${held.size} held message(s)")
        // Same id and timestamp as the first attempt, so a row that had in
        // fact been queued already is deduplicated by the queue and the
        // receiver rather than shown twice.
        sendHeld(
            held,
            transmit = { row -> transmit(row.id, row.body, peerHex, row.timestamp) },
            markSent = messages::markSent,
        )
    }

    /** The rules are on [MeshCoordinator.resend]. */
    suspend fun resend(messageId: String): SendResult {
        if (!resending.add(messageId)) return SendResult.Rejected(SendFailure.ALREADY_RESENDING)
        try {
            val row = messages.findMessage(messageId)
                ?: return SendResult.Rejected(SendFailure.MESSAGE_GONE)
            val target = resendTarget(row)
                ?: return SendResult.Rejected(SendFailure.NOT_FAILED)

            val attachment = row.attachmentFile
                ?: return sendText(row.body, target.recipientHexId, replaces = row.id)

            val jpeg = attachments.read(attachment)
                ?: return SendResult.Rejected(SendFailure.IMAGE_GONE)
            val result = sendImage(jpeg, target.recipientHexId, replaces = row.id)
            // Keyed on the old row being gone rather than on the result: the new
            // row stores its own copy under its own id, and some failures land
            // after the swap has already happened.
            if (messages.findMessage(row.id) == null) attachments.delete(attachment)
            return result
        } finally {
            resending.remove(messageId)
        }
    }

    /** Sends [body]; [replaces] is the failed row a resend takes the place of. */
    suspend fun sendText(body: String, recipientHexId: String?, replaces: String?): SendResult {
        if (body.isBlank()) return SendResult.Rejected(SendFailure.EMPTY)
        if (!MessagePacket.isSendable(body)) {
            return SendResult.Rejected(SendFailure.TEXT_TOO_LONG)
        }
        if (!MessagePacket.fits(body)) return sendLongText(body, recipientHexId, replaces)

        val row = record(body, recipientHexId, replaces)
            ?: return SendResult.Rejected(SendFailure.NOT_SAVED)

        return if (transmit(row.id, row.body, recipientHexId, row.timestamp)) {
            markSent(row.id)
            SendResult.Sent
        } else {
            SendResult.Pending
        }
    }

    /** Sends [jpeg] as fragments; why it is best-effort is on [MeshCoordinator.sendImage]. */
    suspend fun sendImage(
        jpeg: ByteArray,
        recipientHexId: String?,
        replaces: String?,
    ): SendResult {
        if (!ImagePolicy.fits(jpeg.size)) {
            return SendResult.Rejected(SendFailure.IMAGE_TOO_LARGE)
        }

        val messageId = newMessageId()
        // Stored before anything is transmitted, same ordering as text: a crash
        // mid-send leaves a visible row rather than a message that vanished.
        val fileName = attachments.write(messageId, jpeg)
            ?: return SendResult.Rejected(SendFailure.IMAGE_NOT_SAVED)

        val row = record("", recipientHexId, replaces, messageId, fileName)
        if (row == null) {
            attachments.delete(fileName)
            return SendResult.Rejected(SendFailure.NOT_SAVED)
        }

        val fragments = runCatching {
            fragmentsFor(row.id, Attachment.jpeg(jpeg), recipientHexId, row.timestamp)
        }
            .onFailure { log.warn("could not fragment image: ${it.message}") }
            .getOrElse {
                markFailed(row.id)
                return SendResult.Rejected(SendFailure.NOT_PREPARED)
            }
            ?: run {
                markFailed(row.id)
                return SendResult.Failed(SendFailure.NO_KEY)
            }

        return transmitFragments(row.id, fragments)
    }

    /**
     * Sends text too long for one packet as a fragmented TEXT_UTF8 attachment.
     *
     * The row stores the plain body like any other text message, so the thread
     * cannot tell the two apart. On the wire it travels the image path: one
     * encryption, then FRAGMENT packets the receiver reassembles. Like an image
     * it needs a peer in range for the whole transfer; see [sendImage].
     */
    private suspend fun sendLongText(
        body: String,
        recipientHexId: String?,
        replaces: String?,
    ): SendResult {
        val row = record(body, recipientHexId, replaces)
            ?: return SendResult.Rejected(SendFailure.NOT_SAVED)

        val fragments = runCatching {
            fragmentsFor(row.id, Attachment.text(body), recipientHexId, row.timestamp)
        }
            .onFailure { log.warn("could not fragment long text: ${it.message}") }
            .getOrElse {
                markFailed(row.id)
                return SendResult.Failed(SendFailure.NOT_PREPARED)
            }
            ?: run {
                markFailed(row.id)
                return SendResult.Failed(SendFailure.NO_KEY)
            }

        return transmitFragments(row.id, fragments)
    }

    /**
     * Writes the row for a message about to go out, or returns null when the
     * database refused it.
     *
     * A full disk is an ordinary state for a phone, and Room answers it by
     * throwing. That exception used to travel through the send to the screen and
     * close the app, with the text already gone from the box. Nothing has been
     * transmitted at this point, so refusing the send is the whole truth, and a
     * resend's old row is still there: both writes share one transaction.
     */
    private suspend fun record(
        body: String,
        recipientHexId: String?,
        replaces: String?,
        messageId: String = newMessageId(),
        attachmentFile: String? = null,
    ): MessageEntity? = try {
        messages.recordOutgoing(
            conversationId = conversationIdFor(recipientHexId),
            selfId = selfId,
            body = body,
            peerId = recipientHexId,
            messageId = messageId,
            attachmentFile = attachmentFile,
            replaces = replaces,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn("could not store an outgoing message: ${e::class.simpleName}")
        null
    }

    /**
     * Marks a row sent once its message has left. A write that fails here cannot
     * call the message back, so the row keeps saying `queued`, which promises
     * less than what happened, until the expiry sweep or a restart settles it.
     */
    private suspend fun markSent(messageId: String) = settle("sent") { messages.markSent(messageId) }

    /** As [markSent], for a transfer that ended without arriving. */
    private suspend fun markFailed(messageId: String) = settle("failed") { messages.markFailed(messageId) }

    private suspend fun settle(state: String, write: suspend () -> Unit) {
        try {
            write()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("could not mark a message $state: ${e::class.simpleName}")
        }
    }

    /**
     * Wraps, encrypts and splits an attachment into FRAGMENT packets.
     *
     * The whole payload is encrypted **once, before** splitting, rather than each
     * chunk separately. `SessionCipher` derives its nonce from the message id,
     * and every fragment has a different packet id, so per-fragment encryption
     * would need a different nonce per piece and 16 bytes of tag on each — a
     * third of the 51-byte chunk spent on overhead. Encrypting first also means
     * the content-type envelope is inside the sealed region rather than readable
     * by anyone in range.
     *
     * @return null for a direct message whose recipient's agreement key is not
     *   known yet.
     */
    private fun fragmentsFor(
        messageId: String,
        attachment: Attachment,
        recipientHexId: String?,
        timestamp: Long,
    ): List<Packet>? {
        val messageIdBytes = messageId.hexIdToBytes()
        val recipientId = recipientHexId?.hexIdToBytes() ?: Packet.BROADCAST_ID
        val envelope = attachment.encode()

        // A broadcast has no single recipient to agree a key with, so it goes out
        // in the clear — the same trade `sealOrHold` documents for text. A direct
        // one is never sent in the clear: no key means no fragments.
        val payload = if (recipientHexId == null) {
            envelope
        } else {
            encrypt(recipientId, messageIdBytes, envelope) ?: return null
        }

        return Fragmenter.fragment(
            messageId = messageIdBytes,
            senderId = identity.peerId,
            recipientId = recipientId,
            payload = payload,
            timestamp = timestamp,
        )
    }

    /**
     * Pushes every fragment into the mesh, reporting progress as it goes.
     *
     * Paced by [FRAGMENT_SPACING_MILLIS]. Handing Nearby ~280 packets in a tight
     * loop fills its outbound queue faster than a Bluetooth link drains it, and
     * the packets that overflow are simply lost — which for a fragmented message
     * means the whole image fails. The spacing costs a few seconds and stays well
     * inside the receiver's 60 second window.
     *
     * Cancelled partway (the mesh scope itself is going away), the row is
     * marked FAILED: fragments are never queued, so it would otherwise sit as
     * PENDING, shown as `queued`, for a message that can no longer go out.
     */
    private suspend fun transmitFragments(messageId: String, fragments: List<Packet>): SendResult {
        transfers.start(messageId, fragments.size, isOutgoing = true)
        log.info("sending ${fragments.size} fragments")

        return onCancellation(
            onCancel = {
                transfers.fail(messageId)
                markFailed(messageId)
            },
        ) {
            fragments.forEachIndexed { index, fragment ->
                if (!originate(fragment)) {
                    // Nobody in range. Fragments are not queued, so the rest of this
                    // message would be shouting into an empty room.
                    log.warn("transfer stalled at fragment $index/${fragments.size}, no peers")
                    transfers.fail(messageId)
                    markFailed(messageId)
                    return@onCancellation SendResult.Failed(SendFailure.NOBODY_IN_RANGE)
                }
                transfers.advance(messageId, index + 1)
                if (index < fragments.lastIndex) delay(FRAGMENT_SPACING_MILLIS)
            }

            transfers.complete(messageId)
            markSent(messageId)
            SendResult.Sent
        }
    }

    /**
     * Encodes and originates one message. Returns whether a peer took it.
     *
     * Shared by [sendText] and [releaseHeld] so a retried message is built exactly
     * the same way as a first attempt — same id, same timestamp, so the receiver
     * dedups it rather than showing it twice.
     *
     * Returns false without touching the radio when a direct message cannot be
     * sealed yet; the row stays PENDING.
     */
    private suspend fun transmit(
        messageId: String,
        body: String,
        recipientHexId: String?,
        timestamp: Long,
    ): Boolean = runCatching {
        val packet = MessagePacket.build(
            messageId = messageId,
            senderId = identity.peerId,
            recipientHexId = recipientHexId,
            body = body,
            timestamp = timestamp,
        )
        val outgoing = sealOrHold(packet) { encrypt(it.recipientId, it.messageId, it.payload) }
        if (outgoing == null) {
            log.info("no key for ${Packet.tag(packet.recipientId)} yet, holding the message")
            return@runCatching false
        }
        originate(outgoing)
    }.onFailure {
        log.warn("failed to originate message: ${it.message}")
    }.getOrDefault(false)

    private companion object {
        /**
         * Gap between consecutive fragments of one image.
         *
         * Slow enough that Nearby's outbound queue drains between packets, fast
         * enough that ~280 fragments still clear the receiver's 60 second
         * reassembly window with room to spare.
         */
        const val FRAGMENT_SPACING_MILLIS: Long = 20L
    }
}
