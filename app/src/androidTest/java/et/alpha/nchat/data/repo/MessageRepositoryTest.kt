package et.alpha.nchat.data.repo

import androidx.test.ext.junit.runners.AndroidJUnit4
import et.alpha.nchat.data.db.BROADCAST_CONVERSATION_ID
import et.alpha.nchat.data.db.DatabaseTestFixtures
import et.alpha.nchat.data.db.DatabaseTestFixtures.PEER_A
import et.alpha.nchat.data.db.DatabaseTestFixtures.PEER_B
import et.alpha.nchat.data.db.DatabaseTestFixtures.SELF
import et.alpha.nchat.data.db.DatabaseTestFixtures.T0
import et.alpha.nchat.data.db.DeliveryState
import et.alpha.nchat.data.db.NChatDatabase
import et.alpha.nchat.data.db.directConversationId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MessageRepositoryTest {

    private lateinit var db: NChatDatabase
    private lateinit var repo: MessageRepository

    private val convoId = directConversationId(PEER_A)

    @Before
    fun setUp() {
        db = DatabaseTestFixtures.createDatabase()
        repo = MessageRepository(db, db.messageDao(), db.conversationDao(), db.timerChangeDao())
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun recordOutgoingCreatesTheThreadOnFirstMessage() = runTest {
        // Nothing pre-creates conversations; the first message has to, or the
        // foreign key rejects it.
        val message = repo.recordOutgoing(
            conversationId = convoId,
            selfId = SELF,
            body = "on my way",
            peerId = PEER_A,
            now = T0,
        )

        assertEquals(DeliveryState.PENDING, message.deliveryState)
        assertTrue(message.isOutgoing)
        assertNotNull(repo.findMessage(message.id))
        assertEquals(1, repo.observeConversations().first().size)
    }

    @Test
    fun aBrokenTransferFailsAlsoWhenItReadSentButNeverAReceipt() = runTest {
        suspend fun outgoing() = repo.recordOutgoing(convoId, SELF, "picture", PEER_A, now = T0).id
        suspend fun stateOf(id: String) = repo.findMessage(id)?.deliveryState

        val underWay = outgoing()
        val sent = outgoing().also { repo.markSent(it) }
        val delivered = outgoing().also { repo.markDelivered(it) }

        assertTrue(repo.failBroken(underWay))
        assertTrue(repo.failBroken(sent))
        assertFalse(repo.failBroken(delivered))
        assertEquals(DeliveryState.FAILED, stateOf(underWay))
        assertEquals(DeliveryState.FAILED, stateOf(sent))
        assertEquals(DeliveryState.DELIVERED, stateOf(delivered))

        // The transfer's own end must not turn it back, a receipt must.
        repo.markSent(underWay)
        assertEquals(DeliveryState.FAILED, stateOf(underWay))
        repo.markDelivered(underWay)
        assertEquals(DeliveryState.DELIVERED, stateOf(underWay))
    }

    @Test
    fun recordOutgoingMintsDistinctMessageIds() = runTest {
        val a = repo.recordOutgoing(convoId, SELF, "one", PEER_A, now = T0)
        val b = repo.recordOutgoing(convoId, SELF, "two", PEER_A, now = T0)

        assertEquals(32, a.id.length)
        assertTrue("ids must be unique", a.id != b.id)
    }

    @Test
    fun recordIncomingReportsNewTrafficOnce() = runTest {
        val isNew = repo.recordIncoming(
            messageId = "m1",
            conversationId = convoId,
            senderId = PEER_A,
            body = "hello",
            timestamp = T0,
        )

        assertTrue(isNew)
    }

    @Test
    fun recordIncomingReportsAReplayAsNotNew() = runTest {
        // Flooding delivers the same message by several routes. The second copy
        // must be reported as a duplicate so it does not raise a notification.
        repo.recordIncoming("m1", convoId, PEER_A, "hello", T0)

        val isNew = repo.recordIncoming("m1", convoId, PEER_A, "hello", T0)

        assertFalse(isNew)
        assertEquals(1, repo.observeMessages(convoId).first().size)
    }

    @Test
    fun aReplayDoesNotBumpThreadActivity() = runTest {
        repo.recordIncoming("m1", convoId, PEER_A, "hello", timestamp = T0)
        val activityAfterFirst =
            repo.observeConversations().first().single().conversation.lastActivityAt

        repo.recordIncoming("m1", convoId, PEER_A, "hello", timestamp = T0 + 10_000)

        assertEquals(
            activityAfterFirst,
            repo.observeConversations().first().single().conversation.lastActivityAt,
        )
    }

    @Test
    fun aSenderWithAFastClockDoesNotPinTheThreadToTheTop() = runTest {
        // The bug: activity took the sender's timestamp and only moves forward,
        // so a phone a year ahead stayed first in the list for a year.
        val other = directConversationId(PEER_B)
        repo.recordIncoming("fast", convoId, PEER_A, "hi", timestamp = T0 + YEAR, now = T0)
        repo.recordIncoming("later", other, PEER_B, "hi", timestamp = T0 + 1_000, now = T0 + 1_000)

        val threads = repo.observeConversations().first()

        assertEquals(listOf(other, convoId), threads.map { it.conversation.id })
        assertEquals(T0, threads.last().conversation.lastActivityAt)
    }

    @Test
    fun pullBackRepairsAThreadAlreadyPinnedInTheFuture() = runTest {
        repo.recordIncoming("m1", convoId, PEER_A, "hi", timestamp = T0, now = T0)
        // What an older build wrote: activity from the sender's clock.
        db.conversationDao().bumpActivity(convoId, T0 + YEAR)

        assertEquals(1, repo.pullBackFutureActivity(now = T0 + 5_000))

        assertEquals(T0, repo.observeConversations().first().single().conversation.lastActivityAt)
        // Nothing in the future any more, so a second pass touches nothing.
        assertEquals(0, repo.pullBackFutureActivity(now = T0 + 5_000))
    }

    @Test
    fun pullBackNeverMovesAThreadPastNow() = runTest {
        // This phone's own clock was set back: even the newest arrival is ahead.
        repo.recordIncoming("m1", convoId, PEER_A, "hi", timestamp = T0 + YEAR, now = T0 + YEAR)

        repo.pullBackFutureActivity(now = T0)

        assertEquals(T0, repo.observeConversations().first().single().conversation.lastActivityAt)
    }

    @Test
    fun markSentAdvancesAPendingMessage() = runTest {
        val message = repo.recordOutgoing(convoId, SELF, "hi", PEER_A, now = T0)

        assertTrue(repo.markSent(message.id))
        assertEquals(DeliveryState.SENT, repo.findMessage(message.id)?.deliveryState)
    }

    @Test
    fun markSentWillNotOverwriteAnAckThatAlreadyArrived() = runTest {
        // ACKs routinely beat the transport's own send callback in a mesh.
        val message = repo.recordOutgoing(convoId, SELF, "hi", PEER_A, now = T0)
        repo.markDelivered(message.id)

        assertFalse(repo.markSent(message.id))
        assertEquals(DeliveryState.DELIVERED, repo.findMessage(message.id)?.deliveryState)
    }

    @Test
    fun listsOnlyPendingOutgoingMessages() = runTest {
        val pending = repo.recordOutgoing(convoId, SELF, "waiting", PEER_A, now = T0)
        val sent = repo.recordOutgoing(convoId, SELF, "gone", PEER_A, now = T0 + 1)
        repo.markSent(sent.id)
        repo.recordIncoming("in", convoId, PEER_A, "inbound", T0 + 2)

        assertEquals(listOf(pending.id), repo.pendingOutgoingIn(convoId).map { it.id })
        assertEquals(listOf(convoId), repo.conversationsWithPendingOutgoing())
    }

    @Test
    fun markFailedRecordsGivingUp() = runTest {
        val message = repo.recordOutgoing(convoId, SELF, "hi", PEER_A, now = T0)

        assertTrue(repo.markFailed(message.id))
        assertEquals(DeliveryState.FAILED, repo.findMessage(message.id)?.deliveryState)
    }

    @Test
    fun markReadClearsTheUnreadCount() = runTest {
        repo.recordIncoming("m1", convoId, PEER_A, "hello", timestamp = T0, now = T0)
        assertEquals(1, repo.observeConversations().first().single().unreadCount)

        repo.markRead(convoId, at = T0 + 1)

        assertEquals(0, repo.observeConversations().first().single().unreadCount)
    }

    @Test
    fun aMessageFromASenderWhoseClockIsBehindStillCountsAsUnread() = runTest {
        // Read at T0 by our clock; the sender's clock says the new message was
        // written an hour earlier. It arrived after the read, so it is unread.
        repo.recordIncoming("m0", convoId, PEER_A, "earlier", timestamp = T0 - 10, now = T0 - 10)
        repo.markRead(convoId, at = T0)

        repo.recordIncoming("m1", convoId, PEER_A, "new", timestamp = T0 - HOUR, now = T0 + 1)

        assertEquals(1, repo.observeConversations().first().single().unreadCount)
    }

    @Test
    fun aMessageFromASenderWhoseClockIsAheadIsClearedByReading() = runTest {
        repo.recordIncoming("m1", convoId, PEER_A, "from the future", timestamp = T0 + HOUR, now = T0)

        repo.markRead(convoId, at = T0 + 1)

        assertEquals(0, repo.observeConversations().first().single().unreadCount)
    }

    @Test
    fun afterThisPhonesClockWasSetBackANewMessageStillComesLastAndUnread() = runTest {
        repo.recordIncoming("before", convoId, PEER_A, "read", timestamp = T0, now = T0 + YEAR)
        repo.markRead(convoId, at = T0 + YEAR + 5)

        repo.recordIncoming("after", convoId, PEER_A, "new", timestamp = T0, now = T0)
        repo.recordOutgoing(convoId, SELF, "answer", PEER_A, messageId = "mine", now = T0 + 1)

        assertEquals(listOf("before", "after", "mine"), repo.observeMessages(convoId).first().map { it.id })
        assertEquals(1, repo.observeConversations().first().single().unreadCount)
        // The bubble still shows the real time, not the one it is sorted by.
        assertEquals(T0, repo.findMessage("after")?.shownAt)
    }

    @Test
    fun afterThisPhonesClockWasSetBackReadingStillClearsTheBadge() = runTest {
        repo.recordIncoming("m1", convoId, PEER_A, "hi", timestamp = T0, now = T0 + YEAR)

        repo.markRead(convoId, at = T0)

        assertEquals(0, repo.observeConversations().first().single().unreadCount)
    }

    @Test
    fun afterThisPhonesClockWasSetBackATimerLineStaysAfterTheMessagesAndTheTimerRunsOnTime() = runTest {
        repo.recordIncoming("before", convoId, PEER_A, "hi", timestamp = T0, now = T0 + YEAR)

        repo.setDisappearAfter(convoId, PEER_A, HOUR, now = T0)
        repo.recordIncoming("after", convoId, PEER_A, "new", timestamp = T0, now = T0)

        val line = repo.observeTimerChanges(convoId).first().single()
        assertEquals(T0 + YEAR, line.changedAt)
        assertTrue((repo.findMessage("after")?.receivedAt ?: 0L) > line.changedAt)
        // Sorting is all that moves: the message still goes an hour from now.
        assertEquals(T0 + HOUR, repo.findMessage("after")?.expiresAt)
    }

    @Test
    fun deletingAThreadRemovesItsMessages() = runTest {
        repo.recordIncoming("m1", convoId, PEER_A, "hello", T0)

        assertTrue(repo.deleteConversation(convoId))

        assertTrue(repo.observeMessages(convoId).first().isEmpty())
        assertTrue(repo.observeConversations().first().isEmpty())
    }

    @Test
    fun prunesOldHistory() = runTest {
        repo.recordIncoming("old", convoId, PEER_A, "ancient", timestamp = T0 - 10_000)
        repo.recordIncoming("new", convoId, PEER_A, "recent", timestamp = T0 + 10_000)

        assertEquals(1, repo.pruneOlderThan(cutoff = T0))
        assertEquals(listOf("new"), repo.observeMessages(convoId).first().map { it.id })
    }

    @Test
    fun observeMessagesReflectsBothDirectionsOfTheConversation() = runTest {
        // Both clocks pinned: the thread orders by arrival, and an unpinned
        // `now` is today, years after T0.
        repo.recordIncoming("in", convoId, PEER_A, "hello", timestamp = T0, now = T0)
        repo.recordOutgoing(convoId, SELF, "hi back", PEER_A, messageId = "out", now = T0 + 1)

        val thread = repo.observeMessages(convoId).first()

        assertEquals(listOf("in", "out"), thread.map { it.id })
        assertEquals(listOf(false, true), thread.map { it.isOutgoing })
    }

    @Test
    fun aResendReplacesTheFailedRowInOneStep() = runTest {
        val failed = repo.recordOutgoing(convoId, SELF, "are you there", PEER_A, messageId = "old", now = T0)
        repo.markFailed(failed.id)

        val resent = repo.recordOutgoing(
            convoId, SELF, "are you there", PEER_A, messageId = "new", now = T0 + HOUR, replaces = "old",
        )

        val thread = repo.observeMessages(convoId).first()
        assertEquals(listOf("new"), thread.map { it.id })
        assertEquals(DeliveryState.PENDING, resent.deliveryState)
    }

    @Test
    fun queuedMessagesExpireOnceTheQueueHasLetThemGo() = runTest {
        repo.recordOutgoing(convoId, SELF, "yesterday", PEER_A, messageId = "old", now = T0 - 25 * HOUR)
        repo.recordOutgoing(convoId, SELF, "just now", PEER_A, messageId = "new", now = T0)

        assertEquals(1, repo.expirePendingOutgoing(cutoff = T0 - 24 * HOUR))

        assertEquals(DeliveryState.FAILED, repo.findMessage("old")?.deliveryState)
        assertEquals(DeliveryState.PENDING, repo.findMessage("new")?.deliveryState)
    }

    @Test
    fun deleteMessageRemovesOnlyThatRowAndReturnsIt() = runTest {
        repo.recordIncoming("keep", convoId, PEER_A, "first", T0)
        repo.recordIncoming("gone", convoId, PEER_A, "second", T0 + 1, attachmentFile = "gone.jpg")

        val removed = repo.deleteMessage("gone")

        assertEquals("gone.jpg", removed?.attachmentFile)
        assertNull(repo.findMessage("gone"))
        assertEquals(listOf("keep"), repo.observeMessages(convoId).first().map { it.id })
        // The thread itself stays, with whatever is left in it.
        assertEquals(1, repo.observeConversations().first().size)
    }

    @Test
    fun deleteMessageOfSomethingNotStoredReturnsNull() = runTest {
        assertNull(repo.deleteMessage("never"))
    }

    @Test
    fun withNoTimerMessagesNeverExpire() = runTest {
        repo.recordIncoming("in", convoId, PEER_A, "hello", T0, now = T0)

        assertNull(repo.findMessage("in")?.expiresAt)
        assertTrue(repo.findExpired(now = T0 + 365 * 24 * HOUR).isEmpty())
    }

    @Test
    fun aTimerStampsNewMessagesFromWhenThisPhoneStoredThem() = runTest {
        repo.setDisappearAfter(convoId, PEER_A, HOUR, now = T0)

        // Sender's clock two hours behind: the timer still runs from arrival.
        repo.recordIncoming("in", convoId, PEER_A, "hi", timestamp = T0 - 2 * HOUR, now = T0)
        val out = repo.recordOutgoing(convoId, SELF, "hey", PEER_A, now = T0)

        assertEquals(T0 + HOUR, repo.findMessage("in")?.expiresAt)
        assertEquals(T0 + HOUR, repo.findMessage(out.id)?.expiresAt)
    }

    @Test
    fun turningTheTimerOnLeavesEarlierMessagesAlone() = runTest {
        repo.recordIncoming("old", convoId, PEER_A, "before", T0, now = T0)
        repo.setDisappearAfter(convoId, PEER_A, HOUR, now = T0 + 1)

        assertNull(repo.findMessage("old")?.expiresAt)
        assertTrue(repo.findExpired(now = T0 + 10 * HOUR).isEmpty())
    }

    @Test
    fun turningTheTimerOffKeepsWhatWasAlreadyStamped() = runTest {
        repo.setDisappearAfter(convoId, PEER_A, HOUR, now = T0)
        repo.recordIncoming("in", convoId, PEER_A, "hi", T0, now = T0)
        repo.setDisappearAfter(convoId, PEER_A, null, now = T0 + 1)
        repo.recordIncoming("later", convoId, PEER_A, "kept", T0 + 2, now = T0 + 2)

        assertEquals(listOf("in"), repo.findExpired(now = T0 + HOUR).map { it.id })
        assertNull(repo.findMessage("later")?.expiresAt)
    }

    @Test
    fun aTimerCanBeSetBeforeTheThreadHasAMessage() = runTest {
        repo.setDisappearAfter(convoId, PEER_A, HOUR, now = T0)

        assertEquals(HOUR, repo.observeConversation(convoId).first()?.disappearAfterMillis)
    }

    @Test
    fun aTimerChangeWritesOneLineSayingWhoMadeIt() = runTest {
        repo.setDisappearAfter(convoId, PEER_A, HOUR, now = T0)
        repo.setDisappearAfter(convoId, PEER_A, null, byPeer = true, now = T0 + 1)

        val lines = repo.observeTimerChanges(convoId).first()
        assertEquals(listOf(false to HOUR, true to null), lines.map { it.byPeer to it.disappearAfterMillis })
        assertEquals(listOf(T0, T0 + 1), lines.map { it.changedAt })
    }

    @Test
    fun settingTheTimerItAlreadyHasWritesNoLine() = runTest {
        // A fresh thread is already off, and a repeated TIMER changes nothing.
        repo.setDisappearAfter(convoId, PEER_A, null, byPeer = true, now = T0)
        repo.setDisappearAfter(convoId, PEER_A, HOUR, byPeer = true, now = T0 + 1)
        repo.setDisappearAfter(convoId, PEER_A, HOUR, byPeer = true, now = T0 + 2)

        assertEquals(listOf(T0 + 1), repo.observeTimerChanges(convoId).first().map { it.changedAt })
    }

    @Test
    fun timerLinesAreNotMessagesAndGoWithTheThread() = runTest {
        repo.recordIncoming("in", convoId, PEER_A, "hi", T0, now = T0)
        repo.markRead(convoId, at = T0)
        repo.setDisappearAfter(convoId, PEER_A, HOUR, byPeer = true, now = T0 + 1)

        // Not unread, not in the thread's messages, not swept by the timer.
        assertEquals(0, repo.observeUnreadCount(convoId, since = T0).first())
        assertEquals(listOf("in"), repo.observeMessages(convoId).first().map { it.id })
        assertTrue(repo.findExpired(now = T0 + YEAR).isEmpty())

        repo.deleteConversation(convoId)
        assertTrue(repo.observeTimerChanges(convoId).first().isEmpty())
    }

    @Test
    fun aContactTogglingTheTimerKeepsOnlyTheNewestLines() = runTest {
        repeat(MessageRepository.TIMER_LINES_KEPT + 10) { i ->
            repo.setDisappearAfter(convoId, PEER_A, if (i % 2 == 0) HOUR else null, byPeer = true, now = T0 + i)
        }

        val lines = repo.observeTimerChanges(convoId).first()
        assertEquals(MessageRepository.TIMER_LINES_KEPT, lines.size)
        assertEquals(T0 + 10, lines.first().changedAt)
        assertEquals(T0 + MessageRepository.TIMER_LINES_KEPT + 9, lines.last().changedAt)
    }

    @Test
    fun expiredMessagesAreFoundOnlyOnceDueAndNeverWhileStillQueued() = runTest {
        repo.setDisappearAfter(convoId, PEER_A, HOUR, now = T0)
        repo.recordIncoming("in", convoId, PEER_A, "hi", T0, now = T0)
        val queued = repo.recordOutgoing(convoId, SELF, "still going", PEER_A, now = T0)

        assertTrue(repo.findExpired(now = T0 + HOUR - 1).isEmpty())
        assertEquals(listOf("in"), repo.findExpired(now = T0 + HOUR).map { it.id })

        repo.markSent(queued.id)
        assertEquals(setOf("in", queued.id), repo.findExpired(now = T0 + HOUR).map { it.id }.toSet())
    }

    @Test
    fun deleteMessagesRemovesExactlyTheGivenRows() = runTest {
        repo.recordIncoming("a", convoId, PEER_A, "1", T0, now = T0)
        repo.recordIncoming("b", convoId, PEER_A, "2", T0, now = T0)
        repo.recordIncoming("c", convoId, PEER_A, "3", T0, now = T0)

        assertEquals(2, repo.deleteMessages(listOf("a", "c")))

        assertNull(repo.findMessage("a"))
        assertNotNull(repo.findMessage("b"))
        assertNull(repo.findMessage("c"))
    }

    private companion object {
        const val HOUR = 60 * 60 * 1000L
        const val YEAR = 365L * 24 * HOUR
    }

    @Test
    fun trimIncomingDropsTheOldestArrivalsBeyondTheCap() = runTest {
        // Sender timestamps run backwards, so a trim by timestamp would keep the
        // wrong rows: arrival order is what decides.
        for (i in 0 until 5) {
            repo.recordIncoming("b$i", BROADCAST_CONVERSATION_ID, PEER_A, "m$i", timestamp = T0 - i, now = T0 + i)
        }

        val trimmed = repo.trimIncoming(BROADCAST_CONVERSATION_ID, maxRows = 3, maxImages = 10)

        assertEquals(setOf("b0", "b1"), trimmed.map { it.id }.toSet())
        assertEquals(listOf("b2", "b3", "b4"), repo.findIn(BROADCAST_CONVERSATION_ID).map { it.id }.sorted())
    }

    @Test
    fun trimIncomingNeverTouchesOurOwnMessages() = runTest {
        val mine = repo.recordOutgoing(BROADCAST_CONVERSATION_ID, SELF, "mine", peerId = null, now = T0)
        for (i in 0 until 3) {
            repo.recordIncoming("b$i", BROADCAST_CONVERSATION_ID, PEER_A, "m$i", timestamp = T0, now = T0 + 1 + i)
        }

        val trimmed = repo.trimIncoming(BROADCAST_CONVERSATION_ID, maxRows = 1, maxImages = 10)

        assertEquals(setOf("b0", "b1"), trimmed.map { it.id }.toSet())
        assertNotNull(repo.findMessage(mine.id))
    }

    @Test
    fun trimIncomingCapsImagesSeparatelyAndReturnsTheirFiles() = runTest {
        repo.recordIncoming("i0", BROADCAST_CONVERSATION_ID, PEER_A, "", T0, now = T0, attachmentFile = "i0.jpg")
        repo.recordIncoming("t1", BROADCAST_CONVERSATION_ID, PEER_A, "text", T0, now = T0 + 1)
        repo.recordIncoming("i2", BROADCAST_CONVERSATION_ID, PEER_A, "", T0, now = T0 + 2, attachmentFile = "i2.jpg")

        val trimmed = repo.trimIncoming(BROADCAST_CONVERSATION_ID, maxRows = 10, maxImages = 1)

        assertEquals(listOf("i0.jpg"), trimmed.map { it.attachmentFile })
        assertNotNull(repo.findMessage("t1"))
        assertNotNull(repo.findMessage("i2"))
    }

    @Test
    fun trimIncomingLeavesOtherThreadsAlone() = runTest {
        repo.recordIncoming("d0", convoId, PEER_A, "direct", T0, now = T0)
        repo.recordIncoming("d1", convoId, PEER_A, "direct", T0, now = T0 + 1)

        val trimmed = repo.trimIncoming(BROADCAST_CONVERSATION_ID, maxRows = 0, maxImages = 0)

        assertTrue(trimmed.isEmpty())
        assertEquals(2, repo.findIn(convoId).size)
    }
}
