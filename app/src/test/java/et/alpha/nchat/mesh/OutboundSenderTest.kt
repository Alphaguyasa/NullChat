package et.alpha.nchat.mesh

import et.alpha.nchat.data.db.DeliveryState
import et.alpha.nchat.data.db.MessageEntity
import et.alpha.nchat.data.db.directConversationId
import et.alpha.nchat.data.db.toHexId
import et.alpha.nchat.data.media.AttachmentStore
import et.alpha.nchat.data.repo.MessageRepository
import et.alpha.nchat.mesh.crypto.LocalIdentity
import et.alpha.nchat.mesh.protocol.Packet
import et.alpha.nchat.mesh.protocol.PacketType
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The outbound path against an in-memory thread and a radio that can be empty. */
@OptIn(ExperimentalCoroutinesApi::class)
class OutboundSenderTest {

    private val self = byteArrayOf(1, 1, 1, 1, 1, 1, 1, 1)
    private val mayaHex = byteArrayOf(2, 2, 2, 2, 2, 2, 2, 2).toHexId()

    /** The rows by id, as the database would hold them. */
    private val rows = linkedMapOf<String, MessageEntity>()
    private val onAir = mutableListOf<Packet>()
    private var hasKey = true
    private var inRange = true

    private val messages = mockk<MessageRepository> {
        coEvery {
            recordOutgoing(any(), any(), any(), any(), any(), any(), any(), any())
        } answers {
            val id = arg<String>(4)
            arg<String?>(7)?.let { rows.remove(it) }
            MessageEntity(
                id = id,
                conversationId = arg(0),
                senderId = arg(1),
                body = arg(2),
                timestamp = 1_000L,
                deliveryState = DeliveryState.PENDING,
                isOutgoing = true,
                attachmentFile = arg(6),
            ).also { rows[id] = it }
        }
        coEvery { findMessage(any()) } answers { rows[arg(0)] }
        coEvery { pendingOutgoingIn(any()) } answers {
            rows.values.filter { it.conversationId == arg(0) && it.deliveryState == DeliveryState.PENDING }
        }
        coEvery { markSent(any()) } answers { move(arg(0), DeliveryState.SENT) }
        coEvery { markFailed(any()) } answers { move(arg(0), DeliveryState.FAILED) }
    }
    private val attachments = mockk<AttachmentStore> {
        coEvery { write(any(), any()) } answers { "${arg<String>(0)}.jpg" }
        coEvery { read(any()) } returns JPEG
        coEvery { delete(any()) } returns true
    }
    private val identity = mockk<LocalIdentity> { every { peerId } returns self }

    private fun move(id: String, state: DeliveryState): Boolean {
        rows[id] = (rows[id] ?: return false).copy(deliveryState = state)
        return true
    }

    /** "Sealing" flips every bit: enough to tell a sealed payload from a clear one. */
    private fun sealed(bytes: ByteArray) = ByteArray(bytes.size) { (bytes[it].toInt() xor 0xFF).toByte() }

    private fun sender(originate: suspend (Packet) -> Boolean = { packet -> inRange.also { if (it) onAir += packet } }) =
        OutboundSender(
            identity = identity,
            messages = messages,
            attachments = attachments,
            transfers = TransferTracker(),
            encrypt = { _, _, plaintext -> if (hasKey) sealed(plaintext) else null },
            originate = originate,
            log = MeshLog.None,
        )

    @Test
    fun `a direct message goes out sealed and turns sent`() = runTest {
        assertEquals(SendResult.Sent, sender().sendText("hello", mayaHex, replaces = null))

        assertArrayEquals(sealed("hello".toByteArray()), onAir.single().payload)
        assertEquals(DeliveryState.SENT, rows.values.single().deliveryState)
    }

    @Test
    fun `without the peer's key nothing goes out, until the key arrives`() = runTest {
        hasKey = false
        val sender = sender()
        assertEquals(SendResult.Pending, sender.sendText("hello", mayaHex, replaces = null))
        assertTrue(onAir.isEmpty(), "a message went out before it could be sealed")

        hasKey = true
        sender.releaseHeld(mayaHex)

        assertArrayEquals(sealed("hello".toByteArray()), onAir.single().payload)
        assertEquals(DeliveryState.SENT, rows.values.single().deliveryState)
    }

    @Test
    fun `an image with nobody in range is failed, not queued`() = runTest {
        inRange = false
        assertEquals(
            SendResult.Failed(SendFailure.NOBODY_IN_RANGE),
            sender().sendImage(JPEG, mayaHex, replaces = null),
        )
        assertEquals(DeliveryState.FAILED, rows.values.single().deliveryState)
    }

    @Test
    fun `an image without the peer's key is failed and never sent in the clear`() = runTest {
        hasKey = false
        assertEquals(SendResult.Failed(SendFailure.NO_KEY), sender().sendImage(JPEG, mayaHex, replaces = null))
        assertTrue(onAir.isEmpty())
        assertEquals(DeliveryState.FAILED, rows.values.single().deliveryState)
    }

    @Test
    fun `a failed image is resent in its old place and its old file goes`() = runTest {
        rows["old"] = failed("old", attachment = "old.jpg")
        assertEquals(SendResult.Sent, sender().resend("old"))

        val row = rows.values.single()
        assertTrue(row.id != "old", "a replayed id would be dropped as a duplicate")
        assertEquals(DeliveryState.SENT, row.deliveryState)
        assertTrue(onAir.isNotEmpty() && onAir.all { it.type == PacketType.FRAGMENT })
        coVerify(exactly = 1) { attachments.delete("old.jpg") }
    }

    @Test
    fun `a double tap on resend sends one copy`() = runTest {
        rows["old"] = failed("old")
        val radio = CompletableDeferred<Boolean>()
        val sender = sender { packet -> onAir += packet; radio.await() }

        val first = async { sender.resend("old") }
        runCurrent()
        assertEquals(SendResult.Rejected(SendFailure.ALREADY_RESENDING), sender.resend("old"))
        radio.complete(true)

        assertEquals(SendResult.Sent, first.await())
        assertEquals(1, onAir.size)
    }

    /** What Room does when the phone has no storage left. */
    private fun fullDisk() {
        coEvery {
            messages.recordOutgoing(any(), any(), any(), any(), any(), any(), any(), any())
        } throws IllegalStateException("database or disk is full")
    }

    @Test
    fun `text that cannot be stored is refused, not sent and not thrown`() = runTest {
        fullDisk()
        val long = "a long message ".repeat(20)

        for (body in listOf("hello", long)) {
            assertEquals(
                SendResult.Rejected(SendFailure.NOT_SAVED),
                sender().sendText(body, mayaHex, replaces = null),
            )
        }
        assertTrue(onAir.isEmpty(), "a message went out that the thread knows nothing about")
    }

    @Test
    fun `an image that cannot be stored leaves no file behind`() = runTest {
        fullDisk()
        assertEquals(SendResult.Rejected(SendFailure.NOT_SAVED), sender().sendImage(JPEG, mayaHex, replaces = null))

        assertTrue(onAir.isEmpty())
        coVerify(exactly = 1) { attachments.delete(any()) }
    }

    @Test
    fun `a resend that cannot be stored keeps the failed message and its image`() = runTest {
        rows["old"] = failed("old", attachment = "old.jpg")
        fullDisk()
        assertEquals(SendResult.Rejected(SendFailure.NOT_SAVED), sender().resend("old"))

        assertEquals(DeliveryState.FAILED, rows.getValue("old").deliveryState)
        coVerify(exactly = 0) { attachments.delete("old.jpg") }
    }

    @Test
    fun `a message that left counts as sent even if its row cannot be updated`() = runTest {
        coEvery { messages.markSent(any()) } throws IllegalStateException("database or disk is full")

        assertEquals(SendResult.Sent, sender().sendText("hello", mayaHex, replaces = null))
        assertEquals(1, onAir.size)
    }

    private fun failed(id: String, attachment: String? = null) = MessageEntity(
        id = id,
        conversationId = directConversationId(mayaHex),
        senderId = self.toHexId(),
        body = if (attachment == null) "hello" else "",
        timestamp = 500L,
        deliveryState = DeliveryState.FAILED,
        isOutgoing = true,
        attachmentFile = attachment,
    )

    private companion object {
        val JPEG = ByteArray(300) { it.toByte() }
    }
}
