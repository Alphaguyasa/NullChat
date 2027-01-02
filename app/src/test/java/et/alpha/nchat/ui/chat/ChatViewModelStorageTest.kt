package et.alpha.nchat.ui.chat

import android.content.Context
import et.alpha.nchat.data.repo.MessageRepository
import et.alpha.nchat.data.settings.RangeWatchStore
import et.alpha.nchat.mesh.MeshCoordinator
import et.alpha.nchat.mesh.SendFailure
import et.alpha.nchat.mesh.SendResult
import et.alpha.nchat.mesh.TransferTracker
import et.alpha.nchat.service.ForegroundConversation
import io.mockk.coEvery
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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** The chat screen on a phone whose storage is full: nothing typed is lost and nothing crashes. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelStorageTest {

    private val dispatcher = StandardTestDispatcher()
    private val maya = "a1b2c3d4e5f60718"

    private val messages = mockk<MessageRepository>(relaxed = true)
    private val coordinator = mockk<MeshCoordinator>(relaxed = true) {
        every { boundPeers } returns MutableStateFlow(emptySet())
        coEvery { send(any(), any()) } returns SendResult.Rejected(SendFailure.NOT_SAVED)
    }

    private lateinit var viewModel: ChatViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        viewModel = ChatViewModel(
            messages = messages,
            peers = mockk(relaxed = true),
            coordinator = coordinator,
            imageScaler = mockk(relaxed = true),
            attachments = mockk(relaxed = true),
            foregroundConversation = ForegroundConversation(),
            rangeWatch = mockk<RangeWatchStore> { every { watched } returns MutableStateFlow(emptySet()) },
            appLock = mockk(relaxed = true),
            context = mockk<Context> { every { getString(any()) } returns MESSAGE },
            transferTracker = mockk<TransferTracker> { every { transfers } returns MutableStateFlow(emptyMap()) },
        )
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `text that could not be stored returns to the box`() = runTest(dispatcher) {
        viewModel.bind(maya)
        viewModel.onDraftChange("on my way")
        viewModel.onSend()
        assertEquals("", viewModel.draft.value)
        advanceUntilIdle()

        assertEquals("on my way", viewModel.draft.value)
        assertEquals(MESSAGE, viewModel.errors.value)
    }

    @Test
    fun `it returns to the chat it was written in after a switch`() = runTest(dispatcher) {
        viewModel.bind(maya)
        viewModel.onDraftChange("on my way")
        viewModel.onSend()
        viewModel.bind(null)
        advanceUntilIdle()

        assertEquals("", viewModel.draft.value)
        viewModel.bind(maya)
        assertEquals("on my way", viewModel.draft.value)
    }

    @Test
    fun `a setting that cannot be stored says so instead of crashing`() = runTest(dispatcher) {
        coEvery { messages.setMuted(any(), any(), any(), any()) } throws IllegalStateException("disk is full")
        viewModel.bind(maya)
        viewModel.onSetMuted(true)
        advanceUntilIdle()

        assertEquals(MESSAGE, viewModel.errors.value)
    }

    @Test
    fun `a phone without the system's pickers says so`() = runTest(dispatcher) {
        viewModel.onNoPictures()
        assertEquals(MESSAGE, viewModel.errors.value)
        viewModel.onErrorShown()

        viewModel.onNoPlaceToExport()
        assertEquals(MESSAGE, viewModel.errors.value)
    }

    private companion object {
        const val MESSAGE = "could not be saved"
    }
}
