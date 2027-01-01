package et.alpha.nchat.ui

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import et.alpha.nchat.mesh.transport.RadioBlocker
import et.alpha.nchat.ui.permissions.RadioGate
import et.alpha.nchat.ui.theme.NChatTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RadioGateTest {

    @get:Rule
    val compose = createComposeRule()

    // The bug: a moment without Bluetooth threw the user out of the open chat
    // and dropped a text that was being shared.
    @Test
    fun whatWasOpenIsBackOnceBluetoothIs() {
        var blockers by mutableStateOf(emptyList<RadioBlocker>())
        var asked = 0
        compose.setContent {
            NChatTheme {
                RadioGate(
                    blockers = blockers,
                    onEnableBluetooth = { asked++ },
                    onOpenLocationSettings = {},
                ) {
                    var chat by rememberSaveable { mutableStateOf<String?>(null) }
                    Button(onClick = { chat = "Maya" }) { Text("Open") }
                    chat?.let { Text("Chat with $it") }
                }
            }
        }
        compose.onNodeWithText("Open").performClick()
        compose.onNodeWithText("Chat with Maya").assertIsDisplayed()

        blockers = listOf(RadioBlocker.BLUETOOTH_OFF)
        compose.onNodeWithText("Chat with Maya").assertDoesNotExist()
        compose.onNodeWithText("Turn on Bluetooth").performClick()
        assertEquals(1, asked)

        blockers = emptyList()
        compose.onNodeWithText("Chat with Maya").assertIsDisplayed()
    }
}
