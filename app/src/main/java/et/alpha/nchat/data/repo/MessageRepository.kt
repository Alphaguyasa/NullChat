package et.alpha.nchat.data.repo

import androidx.room.withTransaction
import et.alpha.nchat.data.db.ConversationDao
import et.alpha.nchat.data.db.ConversationEntity
import et.alpha.nchat.data.db.ConversationSummary
import et.alpha.nchat.data.db.DeliveryState
import et.alpha.nchat.data.db.MessageDao
import et.alpha.nchat.data.db.MessageEntity
import et.alpha.nchat.data.db.NChatDatabase
import et.alpha.nchat.data.db.TimerChangeDao
import et.alpha.nchat.data.db.TimerChangeEntity
import et.alpha.nchat.data.db.newMessageId
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Read and write path for chat history.
 *
 * Every write that touches more than one table runs in a transaction, so a
 * process death mid-write cannot leave a message pointing at a conversation row
 * that was never committed.
 */
@Singleton
class MessageRepository @Inject constructor(
    private val database: NChatDatabase,
    private val messageDao: MessageDao,
    private val conversationDao: ConversationDao,
    private val timerChangeDao: TimerChangeDao,
) {

    fun observeMessages(conversationId: String): Flow<List<MessageEntity>> =
        messageDao.observeConversation(conversationId)

    fun observeConversations(): Flow<List<ConversationSummary>> =
        conversationDao.observeSummaries()

    fun observeUnreadCount(conversationId: String, since: Long): Flow<Int> =
        messageDao.observeUnreadCount(conversationId, since)

    /** A thread's timer lines, oldest first; see [TimerChangeEntity]. */
    fun observeTimerChanges(conversationId: String): Flow<List<TimerChangeEntity>> =
        timerChangeDao.observeConversation(conversationId)

    suspend fun findMessage(id: String): MessageEntity? = messageDao.findById(id)

    /** Every row in a thread, in no particular order. */
    suspend fun findIn(conversationId: String): List<MessageEntity> = messageDao.findIn(conversationId)

    /** Names of every stored image some message row still points at. */
    suspend fun attachmentFileNames(): Set<String> = messageDao.attachmentFileNames().toSet()

    /**
     * Stores a message this device is sending, in [DeliveryState.PENDING].
     *
     * The returned row carries the id the mesh layer must put in the packet's
     * `messageId` field, so acknowledgements can be matched back to this row.
     *
     * @param replaces id of a failed row this message is a resend of. It is
     *   deleted in the same transaction the new row is inserted in, so the thread
     *   never shows both copies and a crash can never leave neither.
     */
    suspend fun recordOutgoing(
        conversationId: String,
        selfId: String,
        body: String,
        peerId: String? = null,
        messageId: String = newMessageId(),
        now: Long = System.currentTimeMillis(),
        attachmentFile: String? = null,
        replaces: String? = null,
    ): MessageEntity {
        return database.withTransaction {
            ensureConversation(conversationId, peerId, now)
            val message = MessageEntity(
                id = messageId,
                conversationId = conversationId,
                senderId = selfId,
                body = body,
                timestamp = now,
                deliveryState = DeliveryState.PENDING,
                isOutgoing = true,
                attachmentFile = attachmentFile,
                receivedAt = nextMoment(conversationId, now),
                expiresAt = expiresAt(conversationId, now),
            )
            messageDao.insert(message)
            if (replaces != null) messageDao.deleteById(replaces)
            conversationDao.bumpActivity(conversationId, now)
            message
        }
    }

    /**
     * Stores a message received from the mesh.
     *
     * @return true if this was new, false if the same [messageId] is already
     *   stored. Flooding delivers the same message by several routes, so a false
     *   here is routine and means "drop it, do not notify".
     */
    suspend fun recordIncoming(
        messageId: String,
        conversationId: String,
        senderId: String,
        body: String,
        timestamp: Long,
        peerId: String? = senderId,
        now: Long = System.currentTimeMillis(),
        attachmentFile: String? = null,
    ): Boolean = database.withTransaction {
        ensureConversation(conversationId, peerId, now)
        val rowId = messageDao.insert(
            MessageEntity(
                id = messageId,
                conversationId = conversationId,
                senderId = senderId,
                body = body,
                timestamp = timestamp,
                deliveryState = DeliveryState.DELIVERED,
                isOutgoing = false,
                attachmentFile = attachmentFile,
                receivedAt = nextMoment(conversationId, now),
                // From when it arrived here, not from the sender's timestamp:
                // that clock is never synced, and a sender an hour fast would
                // have messages vanish an hour early.
                expiresAt = expiresAt(conversationId, now),
            ),
        )
        val isNew = rowId != -1L
        // Local time, like receivedAt: the sender's clock decides nothing about
        // where the thread sits in the list.
        if (isNew) conversationDao.bumpActivity(conversationId, now)
        isNew
    }

    /** Our messages in [conversationId] that no transport has taken yet, oldest first. */
    suspend fun pendingOutgoingIn(conversationId: String): List<MessageEntity> =
        messageDao.findOutgoingInConversation(conversationId, DeliveryState.PENDING)

    /** Threads with any of our messages not yet taken by a transport. */
    suspend fun conversationsWithPendingOutgoing(): List<String> =
        messageDao.conversationsWithOutgoing(DeliveryState.PENDING)

    /**
     * Marks a message as handed to a transport.
     *
     * Only advances from PENDING: an ACK can arrive before the transport reports
     * its own send completion, and that DELIVERED must not be walked back.
     */
    suspend fun markSent(messageId: String): Boolean =
        messageDao.advanceDeliveryState(messageId, DeliveryState.PENDING, DeliveryState.SENT) > 0

    /**
     * Marks a message delivered, with the hops its receipt reported if known.
     *
     * @param hops links the message crossed, or null when the receipt did not say.
     */
    suspend fun markDelivered(messageId: String, hops: Int? = null): Boolean =
        messageDao.markDelivered(messageId, DeliveryState.DELIVERED, hops) > 0

    suspend fun markFailed(messageId: String): Boolean =
        messageDao.updateDeliveryState(messageId, DeliveryState.FAILED) > 0

    /**
     * Fails our messages still PENDING after being written at or before [cutoff].
     *
     * The forward queue drops an entry after 24 hours, and nothing tells the row
     * — so without this a message the mesh gave up on would read `queued`
     * forever, which is the one lie the delivery label must never tell.
     *
     * @return how many rows were failed.
     */
    suspend fun expirePendingOutgoing(cutoff: Long): Int =
        messageDao.expireOutgoing(cutoff, DeliveryState.PENDING, DeliveryState.FAILED)

    /**
     * Fails those of [messageIds] that are ours and still PENDING, when nothing
     * can send them any more: the packet was evicted from the full forward
     * queue, or the transfer ended with the process. `queued` would be a promise
     * nothing is keeping.
     *
     * @return how many rows were failed.
     */
    suspend fun failOutgoing(messageIds: List<String>): Int =
        if (messageIds.isEmpty()) 0
        else messageDao.moveOutgoing(messageIds, DeliveryState.PENDING, DeliveryState.FAILED)

    /**
     * Fails one of our messages that the link lost a piece of, also when it
     * already reads `sent`: the radio had accepted the piece and only said
     * later that nobody got it. A receipt that arrived is never overruled, and
     * one that still comes sets the row right.
     *
     * @return true if this changed the row.
     */
    suspend fun failBroken(messageId: String): Boolean = database.withTransaction {
        val ids = listOf(messageId)
        messageDao.moveOutgoing(ids, DeliveryState.PENDING, DeliveryState.FAILED) +
            messageDao.moveOutgoing(ids, DeliveryState.SENT, DeliveryState.FAILED) > 0
    }

    /** See [ConversationDao.pullBackFutureActivity]. @return threads repaired. */
    suspend fun pullBackFutureActivity(now: Long = System.currentTimeMillis()): Int =
        conversationDao.pullBackFutureActivity(now)

    /**
     * Marks everything stored so far as read.
     *
     * Never earlier than the newest row: after this phone's clock was set back
     * that row lies ahead of [at], and its badge would stay however often the
     * chat was opened.
     */
    suspend fun markRead(conversationId: String, at: Long = System.currentTimeMillis()) {
        database.withTransaction {
            conversationDao.markReadUpTo(conversationId, maxOf(at, conversationDao.latestMoment(conversationId)))
        }
    }

    /**
     * Deletes one message from this device.
     *
     * @return the row as it was, so the caller can remove its attachment file,
     *   or null when no such message is stored.
     */
    suspend fun deleteMessage(messageId: String): MessageEntity? = database.withTransaction {
        val row = messageDao.findById(messageId) ?: return@withTransaction null
        messageDao.deleteById(messageId)
        row
    }

    /** Deletes a thread and, by cascade, its messages. */
    suspend fun deleteConversation(conversationId: String): Boolean =
        conversationDao.deleteById(conversationId) > 0

    suspend fun pruneOlderThan(cutoff: Long): Int = messageDao.deleteOlderThan(cutoff)

    fun observeConversation(conversationId: String): Flow<ConversationEntity?> =
        conversationDao.observeById(conversationId)

    /**
     * Sets how long new messages in a thread stay on this phone; null keeps
     * them. Creates the thread if needed, so a timer can be set before the
     * first message.
     *
     * A change also writes the thread's timer line, in the same transaction so
     * the line can never disagree with the timer. Setting the value the thread
     * already has writes nothing: a TIMER that only repeats the current value
     * changed nothing the user needs to read about.
     *
     * @param byPeer true when the other phone made the change.
     */
    suspend fun setDisappearAfter(
        conversationId: String,
        peerId: String?,
        millis: Long?,
        byPeer: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ) {
        database.withTransaction {
            ensureConversation(conversationId, peerId, now)
            val previous = conversationDao.findById(conversationId)?.disappearAfterMillis
            if (previous == millis) return@withTransaction
            conversationDao.setDisappearAfter(conversationId, millis)
            timerChangeDao.insert(
                TimerChangeEntity(
                    conversationId = conversationId,
                    byPeer = byPeer,
                    disappearAfterMillis = millis,
                    // Not [nextMoment]: on a tie the line already goes after the message.
                    changedAt = maxOf(now, conversationDao.latestMoment(conversationId)),
                ),
            )
            timerChangeDao.trim(conversationId, TIMER_LINES_KEPT)
        }
    }

    /**
     * Mutes or unmutes a thread's notifications. Creates the thread if needed,
     * like [setDisappearAfter], so a chat can be muted before anyone writes.
     */
    suspend fun setMuted(
        conversationId: String,
        peerId: String?,
        muted: Boolean,
        now: Long = System.currentTimeMillis(),
    ) = database.withTransaction {
        ensureConversation(conversationId, peerId, now)
        conversationDao.setMuted(conversationId, muted)
    }

    suspend fun isMuted(conversationId: String): Boolean = conversationDao.isMuted(conversationId) == true

    /** Messages whose disappearing timer has run out; see [MessageDao.findExpired]. */
    suspend fun findExpired(now: Long = System.currentTimeMillis()): List<MessageEntity> =
        messageDao.findExpired(now)

    /** Deletes [ids], in batches that stay under SQLite's bound-parameter limit. */
    suspend fun deleteMessages(ids: List<String>): Int = database.withTransaction {
        ids.chunked(DELETE_BATCH).sumOf { messageDao.deleteByIds(it) }
    }

    /**
     * Deletes received rows in [conversationId] beyond the newest [maxRows], and
     * received images beyond the newest [maxImages], oldest first.
     *
     * For the Everyone thread: anyone can make a key, so anyone in range can post
     * there, and without a limit one phone could fill this one's storage.
     *
     * @return the deleted rows, so the caller can tombstone them and remove their
     *   image files, which Room cannot reach.
     */
    suspend fun trimIncoming(conversationId: String, maxRows: Int, maxImages: Int): List<MessageEntity> =
        database.withTransaction {
            val doomed = (
                messageDao.findIncomingBeyond(conversationId, maxRows) +
                    messageDao.findIncomingImagesBeyond(conversationId, maxImages)
                ).distinctBy { it.id }
            doomed.map { it.id }.chunked(DELETE_BATCH).forEach { messageDao.deleteByIds(it) }
            doomed
        }

    private suspend fun expiresAt(conversationId: String, now: Long): Long? =
        conversationDao.findById(conversationId)?.disappearAfterMillis?.let { now + it }

    /**
     * When a new row in [conversationId] counts as stored: [now], or just after
     * everything the thread already holds if that lies ahead of [now].
     *
     * Phones here often run without a network, so their clock is set by hand or
     * corrected late. Taking [now] as it is after the clock went back put a new
     * message above the older ones, where nobody looks, and behind the read
     * mark, so it was never counted as unread.
     */
    private suspend fun nextMoment(conversationId: String, now: Long): Long =
        maxOf(now, conversationDao.latestMoment(conversationId) + 1)

    /**
     * Creates the conversation row if absent.
     *
     * Callers already hold a transaction; the insert ignores conflicts so two
     * concurrent inbound messages for a new peer cannot race into a constraint
     * failure.
     */
    private suspend fun ensureConversation(
        conversationId: String,
        peerId: String?,
        now: Long,
    ) {
        conversationDao.insert(
            ConversationEntity(
                id = conversationId,
                peerId = peerId,
                createdAt = now,
                lastActivityAt = now,
            ),
        )
    }

    companion object {
        /** Well under SQLite's 999 bound parameters on the oldest supported version. */
        private const val DELETE_BATCH = 500

        /**
         * Timer lines kept per thread. Far more than anyone reads back, and few
         * enough that a contact toggling the timer in a loop costs nothing.
         */
        const val TIMER_LINES_KEPT = 50

        /**
         * Received messages kept in the Everyone thread. A few days of a busy
         * crowd, and at most a couple of megabytes of text.
         */
        const val BROADCAST_ROWS_KEPT = 2000

        /** Received images kept in the Everyone thread: about 1.4 MB at 14 KB each. */
        const val BROADCAST_IMAGES_KEPT = 100
    }
}
