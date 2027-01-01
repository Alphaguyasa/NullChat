package et.alpha.nchat.ui.chat

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import et.alpha.nchat.data.db.DeliveryState
import et.alpha.nchat.data.db.MessageEntity
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FollowTailTest {

    @get:Rule
    val compose = createComposeRule()

    private var rows by mutableStateOf((1..30).map { message("old $it", it.toLong()) })
    private var height by mutableStateOf<Dp>(400.dp)

    @Before
    fun openTheChat() {
        compose.setContent {
            val listState = rememberLazyListState()
            FollowTail(listState, rows, isPaused = false, animate = true)
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().height(height).testTag("thread"),
            ) {
                items(rows, key = { it.key }) { row ->
                    Text((row as ThreadRow.Message).message.body, Modifier.height(50.dp))
                }
            }
        }
    }

    @Test
    fun opensAtTheNewestAndFollowsArrivals() {
        compose.onNodeWithText("old 30").assertIsDisplayed()

        rows = rows + message("new 1", 101) + message("new 2", 102)
        compose.onNodeWithText("new 2").assertIsDisplayed()
    }

    @Test
    fun anArrivalLeavesSomeoneReadingFurtherUpWhereTheyAre() {
        readFromTheTop()

        rows = rows + message("new 1", 101)
        compose.onNodeWithText("old 1").assertIsDisplayed()

        rows = rows + message("mine", 102, isOutgoing = true)
        compose.onNodeWithText("mine").assertIsDisplayed()
    }

    @Test
    fun theKeyboardOpeningDoesNotStopItFollowing() {
        height = 150.dp
        compose.waitForIdle()

        rows = rows + message("new 1", 101)
        compose.onNodeWithText("new 1").assertIsDisplayed()
    }

    private fun readFromTheTop() {
        repeat(8) { compose.onNodeWithTag("thread").performTouchInput { swipeDown() } }
        compose.onNodeWithText("old 1").assertIsDisplayed()
    }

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
}
