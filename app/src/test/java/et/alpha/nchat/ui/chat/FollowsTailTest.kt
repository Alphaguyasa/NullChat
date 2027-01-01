package et.alpha.nchat.ui.chat

import et.alpha.nchat.data.db.DeliveryState
import et.alpha.nchat.data.db.MessageEntity
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FollowsTailTest {

    private fun message(id: String, receivedAt: Long, isOutgoing: Boolean = false) = ThreadRow.Message(
        MessageEntity(
            id = id,
            conversationId = "broadcast",
            senderId = "peer",
            body = id,
            timestamp = receivedAt,
            deliveryState = DeliveryState.DELIVERED,
            isOutgoing = isOutgoing,
            receivedAt = receivedAt,
        ),
    )

    @Test
    fun `a chat opens at its newest message`() {
        assertTrue(followsTail(previous = null, newest = message("a", 1), isFollowing = false))
    }

    @Test
    fun `an arrival is followed from the end but not from further up`() {
        val (old, new) = message("a", 1) to message("b", 2)

        assertTrue(followsTail(old, new, isFollowing = true))
        assertFalse(followsTail(old, new, isFollowing = false))
    }

    @Test
    fun `the user's own new message is always followed`() {
        assertTrue(followsTail(message("a", 1), message("b", 2, isOutgoing = true), isFollowing = false))
    }

    @Test
    fun `an old message that became the last one is not a new one`() {
        assertFalse(followsTail(message("b", 2), message("a", 1, isOutgoing = true), isFollowing = false))
    }
}
