package et.alpha.nchat.service

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import et.alpha.nchat.R
import et.alpha.nchat.data.settings.RangeWatchStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The in-range notification's "Turn off" button, pressed the way the system presses it. */
@RunWith(AndroidJUnit4::class)
class RangeAlertOffTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val maya = "a1b2c3d4e5f60718"
    private val sam = "0011223344556677"

    @Before
    fun setUp() {
        // Off by default on API 33+, where the system would drop every post.
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        notifications.cancelAll()
        MessageNotifier(context).createChannel()
    }

    @After
    fun tearDown() {
        notifications.cancelAll()
        val store = RangeWatchStore(context)
        listOf(maya, sam).forEach { store.setWatched(it, false) }
    }

    @Test
    fun turnOffStopsThatContactOnlyAndTakesItsNotificationDown() {
        val store = RangeWatchStore(context)
        val notifier = MessageNotifier(context)
        listOf(maya, sam).forEach { peer ->
            store.setWatched(peer, true)
            notifier.onInRange(peer, "Name", hideContent = false)
        }
        assertTrue("both notifications show", waitFor { shown().size == 2 })

        val action = shown().single { it.tag == "range:$maya" }.notification.actions.single()
        assertEquals(context.getString(R.string.settings_range_stop), action.title.toString())
        action.actionIntent.send()

        assertTrue("only the other notification is left", waitFor { shown().map { it.tag } == listOf("range:$sam") })
        assertEquals(setOf(sam), RangeWatchStore(context).watched.value)
    }

    private fun shown(): List<StatusBarNotification> =
        notifications.activeNotifications.filter { it.tag?.startsWith("range:") == true }

    private fun waitFor(condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            SystemClock.sleep(50)
        }
        return condition()
    }
}
