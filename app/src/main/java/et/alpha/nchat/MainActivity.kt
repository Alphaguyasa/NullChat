package et.alpha.nchat

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import dagger.hilt.android.AndroidEntryPoint
import et.alpha.nchat.R
import et.alpha.nchat.data.settings.AppLockStore
import et.alpha.nchat.data.settings.MeshEnabledStore
import et.alpha.nchat.service.MeshForegroundService
import et.alpha.nchat.service.MessageNotificationPolicy
import et.alpha.nchat.ui.MeshChatScreen
import et.alpha.nchat.ui.lock.LockGate
import et.alpha.nchat.ui.lock.SystemUnlock
import et.alpha.nchat.ui.permissions.PermissionGate
import et.alpha.nchat.ui.permissions.RadioGate
import et.alpha.nchat.ui.share.SharedText
import et.alpha.nchat.ui.theme.NChatTheme
import javax.inject.Inject

/**
 * A [FragmentActivity] rather than a plain ComponentActivity only because the
 * system unlock prompt (androidx.biometric) hosts itself in a fragment.
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject
    lateinit var appLock: AppLockStore

    @Inject
    lateinit var meshEnabled: MeshEnabledStore

    /**
     * A thread a notification asked to open, until the screen host takes it.
     *
     * Activity state rather than a navigation call because the host may not
     * be composed yet — the permission and radio gates come first — and the
     * request has to survive until it is.
     */
    private var openPeerRequest by mutableStateOf<String?>(null)

    /** Text shared in from another app, until the screen host takes it; as above. */
    private var shareRequest by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isNewRequest(savedInstanceState != null, intent?.flags ?: 0)) handleOpenRequest(intent)
        // Not taken yet when the activity was recreated: still behind the lock
        // or a permission. The intent is not read again, so without this a
        // rotation there lost the text someone was sharing.
        savedInstanceState?.let {
            openPeerRequest = it.getString(STATE_OPEN_PEER)
            shareRequest = it.getString(STATE_SHARE)
        }
        enableEdgeToEdge()
        setContent {
            val locked by appLock.gate.locked.collectAsState()
            val meshOn by meshEnabled.enabled.collectAsState()
            val lockOn by appLock.enabled.collectAsState()
            // Followed rather than read once in onStart: switched on in Settings, the
            // lock otherwise left the chats in that thumbnail until the next start.
            LaunchedEffect(lockOn) { hideFromRecents(lockOn) }
            // Asks once each time the lock comes down, so opening the app goes
            // straight to the fingerprint; the button covers a cancelled prompt.
            LaunchedEffect(locked) { if (locked) promptUnlock() }
            // The chats are off the screen while locked, so the mesh is started
            // from here too: relaying for others must not wait for an unlock.
            // `start` does nothing until the permissions are granted.
            if (locked) FollowMeshSwitch(meshOn)
            NChatTheme {
                LockGate(locked = locked, onUnlock = ::promptUnlock) {
                    AppContent(
                        meshOn = meshOn,
                        openPeerRequest = openPeerRequest,
                        onOpenRequestHandled = { openPeerRequest = null },
                        shareRequest = shareRequest,
                        onShareRequestHandled = { shareRequest = null },
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_OPEN_PEER, openPeerRequest)
        outState.putString(STATE_SHARE, shareRequest)
    }

    override fun onStart() {
        super.onStart()
        if (appLock.enabled.value && SystemUnlock.cannotEverUnlock(this)) turnOffImpossibleLock()
        appLock.gate.onForeground(SystemClock.elapsedRealtime(), appLock.enabled.value)
    }

    /**
     * Keeps the chats out of the recent-apps thumbnail, which would otherwise
     * show the last screen to anyone holding the phone.
     */
    private fun hideFromRecents(hide: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(!hide)
        }
    }

    override fun onStop() {
        super.onStop()
        // A rotation stops the activity too, and is not leaving the app.
        if (!isChangingConfigurations) {
            appLock.gate.onBackground(SystemClock.elapsedRealtime(), appLock.enabled.value)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenRequest(intent)
    }

    private fun promptUnlock() {
        SystemUnlock.prompt(this, onImpossible = ::turnOffImpossibleLock) { appLock.gate.unlock() }
    }

    /**
     * The phone has no screen lock any more, so nothing could ever answer the
     * prompt. Turned off with a word rather than left on: removing the screen
     * lock already asked for the PIN, and the alternative is clearing the app's
     * data, which loses every message.
     */
    private fun turnOffImpossibleLock() {
        if (!appLock.enabled.value) return
        appLock.setEnabled(false)
        Toast.makeText(this, R.string.lock_turned_off_no_screen_lock, Toast.LENGTH_LONG).show()
    }

    private fun handleOpenRequest(intent: Intent?) {
        MessageNotificationPolicy.peerIdFromExtra(intent?.getStringExtra(EXTRA_PEER_ID))
            ?.let { openPeerRequest = it }
        SharedText.fromIntent(intent?.action, intent?.type, intent?.getCharSequenceExtra(Intent.EXTRA_TEXT))
            ?.let { shareRequest = it }
    }

    companion object {
        /** Peer whose thread to open, set by a message notification. */
        const val EXTRA_PEER_ID: String = "et.alpha.nchat.extra.PEER_ID"

        private const val STATE_OPEN_PEER = "open_peer"
        private const val STATE_SHARE = "share"
    }
}

/**
 * Whether the intent an activity was created with still asks for something.
 *
 * Not after a rotation ([isRecreated]): it is the same one already handled, and
 * replaying it would yank the user back to it. Nor when the app was reopened
 * from the recent apps list: Android hands over the intent that first started
 * the task, so a text shared this morning would ask for a chat all over again.
 */
internal fun isNewRequest(isRecreated: Boolean, intentFlags: Int): Boolean =
    !isRecreated && intentFlags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

/**
 * Starts and stops the mesh with the user's switch, so turning it off in
 * Settings, or with the notification's Stop, takes effect at once, and
 * reopening the app never brings back a mesh the user stopped.
 */
@Composable
private fun FollowMeshSwitch(meshOn: Boolean) {
    val context = LocalContext.current
    LaunchedEffect(meshOn) {
        if (meshOn) MeshForegroundService.start(context) else MeshForegroundService.stop(context)
    }
}

@Composable
private fun AppContent(
    meshOn: Boolean,
    openPeerRequest: String?,
    onOpenRequestHandled: () -> Unit,
    shareRequest: String?,
    onShareRequestHandled: () -> Unit,
) {
    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
        // The service is started from inside the gate, never outside
        // it: starting the mesh without permissions produces a
        // foreground service that can only fail, and on SDK 34+ that
        // is grounds for the platform to kill it outright.
        // Permissions first, then radios: asking someone to switch
        // Bluetooth on before they have granted permission to use it
        // is asking them to fix the wrong thing.
        PermissionGate(modifier = Modifier.padding(innerPadding)) {
            RadioGate(modifier = Modifier.padding(innerPadding)) {
                MeshHost(
                    meshOn = meshOn,
                    openPeerRequest = openPeerRequest,
                    onOpenRequestHandled = onOpenRequestHandled,
                    shareRequest = shareRequest,
                    onShareRequestHandled = onShareRequestHandled,
                    modifier = Modifier.padding(innerPadding),
                )
            }
        }
    }
}

@Composable
private fun MeshHost(
    meshOn: Boolean,
    openPeerRequest: String?,
    onOpenRequestHandled: () -> Unit,
    shareRequest: String?,
    onShareRequestHandled: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FollowMeshSwitch(meshOn)
    MeshChatScreen(
        modifier = modifier,
        openPeerRequest = openPeerRequest,
        onOpenRequestHandled = onOpenRequestHandled,
        shareRequest = shareRequest,
        onShareRequestHandled = onShareRequestHandled,
    )
}
