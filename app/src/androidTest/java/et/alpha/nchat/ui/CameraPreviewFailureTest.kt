package et.alpha.nchat.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import et.alpha.nchat.ui.pair.CameraPreview
import et.alpha.nchat.ui.theme.NChatTheme
import java.util.concurrent.ExecutionException
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CameraPreviewFailureTest {

    @get:Rule
    val compose = createComposeRule()

    // The bug: a phone without a camera, or whose camera service refuses, closed the
    // app from the pairing screen, or showed an empty square with no reason.
    @Test
    fun aCameraThatCannotStartSaysSo() {
        compose.setContent {
            NChatTheme {
                CameraPreview(
                    onScanned = {},
                    awaitProvider = { throw ExecutionException(IllegalStateException("no camera")) },
                )
            }
        }
        compose.onNodeWithText("The camera did not start.", substring = true).assertIsDisplayed()
    }
}
