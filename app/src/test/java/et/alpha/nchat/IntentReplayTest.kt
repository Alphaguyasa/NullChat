package et.alpha.nchat

import android.content.Intent
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A share or a notification tap is acted on once, however the app comes back. */
class IntentReplayTest {

    @Test
    fun `a fresh start is acted on`() {
        assertTrue(isNewRequest(isRecreated = false, intentFlags = Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @Test
    fun `a rotation is not`() {
        assertFalse(isNewRequest(isRecreated = true, intentFlags = 0))
    }

    @Test
    fun `reopening from recent apps is not`() {
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
        assertFalse(isNewRequest(isRecreated = false, intentFlags = flags))
    }
}
