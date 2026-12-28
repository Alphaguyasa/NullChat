package et.alpha.nchat.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import et.alpha.nchat.ui.chat.DirectChatPreview
import et.alpha.nchat.ui.pair.MyCodePreview
import et.alpha.nchat.ui.peers.PeerListPreview
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Renders the README's pictures from the app's own screens with sample data, so
 * they can be made again after a design change instead of going stale.
 *
 * Gradle copies the files to
 * `app/build/outputs/connected_android_test_additional_output/`; the ones in use
 * are committed in `docs/screenshots/`.
 */
@RunWith(AndroidJUnit4::class)
class ReadmeScreenshots {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun peerList() = capture("peers") { PeerListPreview() }

    @Test
    fun directChat() = capture("chat") { DirectChatPreview() }

    @Test
    fun pairingCode() = capture("pair") { MyCodePreview() }

    private fun capture(name: String, screen: @Composable () -> Unit) {
        // The radar never stops moving, so the clock is driven by hand to a
        // moment when every entrance animation has finished.
        compose.mainClock.autoAdvance = false
        compose.setContent { Box(Modifier.width(360.dp).testTag(FRAME)) { screen() } }
        compose.mainClock.advanceTimeBy(2_000)

        val image = compose.onNodeWithTag(FRAME).captureToImage().asAndroidBitmap()
        assertTrue("nothing was drawn", image.width > 0 && image.height > 0)

        // Absent when the test is started from an IDE, where there is nobody to collect the file.
        val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        File(directory).mkdirs()
        File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val FRAME = "screenshot"
    }
}
