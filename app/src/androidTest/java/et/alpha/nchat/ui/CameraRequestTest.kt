package et.alpha.nchat.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import et.alpha.nchat.ui.pair.CameraRequest
import et.alpha.nchat.ui.theme.NChatTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CameraRequestTest {

    @get:Rule
    val compose = createComposeRule()

    // The bug: after two refusals Android no longer asks, and the only button
    // on the scanner did nothing at all.
    @Test
    fun aRefusedCameraLeadsToSettingsAndCanStillBeAskedFor() {
        var isBlocked by mutableStateOf(false)
        val taps = mutableListOf<String>()
        compose.setContent {
            NChatTheme {
                Column {
                    CameraRequest(
                        isBlocked = isBlocked,
                        onAllow = { taps += "allow" },
                        onOpenSettings = { taps += "settings" },
                    )
                }
            }
        }
        compose.onNodeWithText("Open settings").assertDoesNotExist()
        compose.onNodeWithText("Allow camera").performClick()

        isBlocked = true
        compose.onNodeWithText("Open settings").performClick()
        compose.onNodeWithText("Allow camera").performClick()
        assertEquals(listOf("allow", "settings", "allow"), taps)
    }
}
