package et.alpha.nchat.ui.chat

import android.content.Context
import et.alpha.nchat.data.db.directConversationId
import et.alpha.nchat.data.repo.MessageRepository
import et.alpha.nchat.data.settings.AppLockGate
import et.alpha.nchat.data.settings.AppLockStore
import et.alpha.nchat.data.settings.RangeWatchStore
import et.alpha.nchat.mesh.MeshCoordinator
import et.alpha.nchat.mesh.TransferTracker
import et.alpha.nchat.service.ForegroundConversation
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** A chat resumed behind the app lock is not being read. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelLockTest {

    private val dispatcher = StandardTestDispatcher()
    private val maya = "a1b2c3d4e5f60718"

    private val messages = mockk<MessageRepository>(relaxed = true)
    private val foreground = ForegroundConversation()
    private val lock = AppLockGate(initiallyLocked = true)

    private lateinit var viewModel: ChatViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        viewModel = ChatViewModel(
            messages = messages,
            peers = mockk(relaxed = true),
            coordinator = mockk<MeshCoordinator>(relaxed = true) {
                every { boundPeers } returns MutableStateFlow(emptySet())
            },
            imageScaler = mockk(relaxed = true),
            attachments = mockk(relaxed = true),
            foregroundConversation = foreground,
            rangeWatch = mockk<RangeWatchStore> { every { watched } returns MutableStateFlow(emptySet()) },
            appLock = mockk<AppLockStore> { every { gate } returns lock },
            context = mockk<Context>(relaxed = true),
            transferTracker = mockk<TransferTracker> { every { transfers } returns MutableStateFlow(emptyMap()) },
        )
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `while locked its notifications stay and nothing is marked read`() = runTest(dispatcher) {
        viewModel.onVisible(maya, visible = true)
        viewModel.onVisible(maya, visible = false)
        advanceUntilIdle()

        assertNull(foreground.current.value)
        coVerify(exactly = 0) { messages.markRead(any(), any()) }
    }

    @Test
    fun `once unlocked it counts as read again`() = runTest(dispatcher) {
        lock.unlock()
        viewModel.onVisible(maya, visible = true)
        advanceUntilIdle()

        assertEquals(directConversationId(maya), foreground.current.value)
        coVerify(exactly = 1) { messages.markRead(directConversationId(maya), any()) }
    }
}
