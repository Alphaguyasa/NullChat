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
import androidx.compose.ui.window.Dialog
import androidx.test.ext.junit.runners.AndroidJUnit4
import et.alpha.nchat.ui.lock.LockGate
import et.alpha.nchat.ui.lock.LockScreen
import et.alpha.nchat.ui.theme.NChatTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LockScreenTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun unlockAsksAgainAfterACancelledPrompt() {
        var prompts = 0
        compose.setContent { NChatTheme { LockScreen(onUnlock = { prompts++ }) } }

        compose.onNodeWithText("Null Chat is locked").assertIsDisplayed()
        compose.onNodeWithText("Unlock").performClick()
        compose.onNodeWithText("Unlock").performClick()

        assertEquals(2, prompts)
    }

    // The bug: a dialog is its own window, so one left open stayed readable on
    // top of a lock screen that was only drawn over the chats.
    @Test
    fun aDialogLeftOpenIsGoneWhileLockedAndBackAfterwards() {
        var locked by mutableStateOf(false)
        compose.setContent {
            NChatTheme {
                LockGate(locked = locked, onUnlock = {}) {
                    var open by rememberSaveable { mutableStateOf(false) }
                    Button(onClick = { open = true }) { Text("Open") }
                    if (open) Dialog(onDismissRequest = { open = false }) { Text("Private words") }
                }
            }
        }
        compose.onNodeWithText("Open").performClick()
        compose.onNodeWithText("Private words").assertIsDisplayed()

        locked = true
        compose.onNodeWithText("Null Chat is locked").assertIsDisplayed()
        compose.onNodeWithText("Private words").assertDoesNotExist()
        compose.onNodeWithText("Open").assertDoesNotExist()

        locked = false
        compose.onNodeWithText("Private words").assertIsDisplayed()
    }
}
