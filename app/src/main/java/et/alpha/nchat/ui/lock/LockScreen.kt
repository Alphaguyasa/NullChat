package et.alpha.nchat.ui.lock

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import et.alpha.nchat.R
import et.alpha.nchat.ui.theme.NChatTheme

/**
 * Shows [content], or the lock screen instead of it while [locked].
 *
 * Instead, not on top: a dialog, a menu and the full-screen picture are windows
 * of their own, above anything drawn in this one. With the lock only laid over
 * the chats, a picture left open stayed on show over the lock screen.
 *
 * What [content] keeps with `rememberSaveable` (the open chat, a dialog, a
 * search) comes back after the unlock, as it does after a rotation.
 */
@Composable
fun LockGate(locked: Boolean, onUnlock: () -> Unit, content: @Composable () -> Unit) {
    val kept = rememberSaveableStateHolder()
    if (locked) LockScreen(onUnlock = onUnlock) else kept.SaveableStateProvider(CONTENT_KEY, content)
}

private const val CONTENT_KEY = "content"

/** What the app shows while it is locked; see [LockGate]. */
@Composable
fun LockScreen(onUnlock: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            Text(
                text = stringResource(R.string.lock_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.lock_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Button(onClick = onUnlock) {
                Text(text = stringResource(R.string.lock_unlock))
            }
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0E1A26)
@Composable
private fun LockScreenPreview() {
    NChatTheme { LockScreen(onUnlock = {}) }
}
