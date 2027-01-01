package et.alpha.nchat.ui.chat

import android.content.Context
import android.net.Uri
import androidx.lifecycle.viewModelScope
import et.alpha.nchat.data.media.AttachmentStore
import et.alpha.nchat.data.media.ImageScaler
import et.alpha.nchat.data.media.ScaledImage
import et.alpha.nchat.data.repo.MessageRepository
import et.alpha.nchat.data.repo.PeerRepository
import et.alpha.nchat.data.settings.RangeWatchStore
import et.alpha.nchat.mesh.MeshCoordinator
import et.alpha.nchat.mesh.SendResult
import et.alpha.nchat.mesh.TransferTracker
import et.alpha.nchat.service.ForegroundConversation
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** A picture goes to the chat it was picked in, whatever this view model is bound to. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelPictureTest {

    private val dispatcher = StandardTestDispatcher()
    private val coordinator = mockk<MeshCoordinator>(relaxed = true) {
        every { boundPeers } returns MutableStateFlow(emptySet())
        coEvery { sendImage(any(), any()) } returns SendResult.Sent
    }
    private val jpeg = byteArrayOf(1, 2, 3)

    private fun viewModel() = ChatViewModel(
        messages = mockk<MessageRepository>(relaxed = true),
        peers = mockk<PeerRepository>(relaxed = true),
        coordinator = coordinator,
        imageScaler = mockk<ImageScaler> {
            coEvery { scale(any()) } returns ScaledImage(jpeg, width = 1, height = 1, quality = 80)
        },
        attachments = mockk<AttachmentStore>(relaxed = true),
        foregroundConversation = ForegroundConversation(),
        rangeWatch = mockk<RangeWatchStore> {
            every { watched } returns MutableStateFlow(emptySet())
        },
        appLock = mockk(relaxed = true),
        context = mockk<Context>(relaxed = true),
        transferTracker = mockk<TransferTracker> {
            every { transfers } returns MutableStateFlow(emptyMap())
        },
    )

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `a picture that arrives before the chat is bound goes to its contact, not to everyone`() =
        runTest(dispatcher) {
            // What a restart behind the photo picker looks like: the result comes first.
            val viewModel = viewModel()

            viewModel.onImagePicked(mockk<Uri>(), ALMAZ)
            advanceUntilIdle()

            coVerify(exactly = 1) { coordinator.sendImage(jpeg, ALMAZ) }
            coVerify(exactly = 0) { coordinator.sendImage(any(), null) }
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }

    @Test
    fun `a picture stays with the chat it was picked in when another one is open`() =
        runTest(dispatcher) {
            val viewModel = viewModel()
            viewModel.bind(BEKELE)

            viewModel.onImagePicked(mockk<Uri>(), ALMAZ)
            advanceUntilIdle()

            coVerify(exactly = 1) { coordinator.sendImage(jpeg, ALMAZ) }
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }

    private companion object {
        const val ALMAZ = "00000000000000aa"
        const val BEKELE = "00000000000000bb"
    }
}
