package et.alpha.nchat.ui.chat

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Whether the thread should scroll down now that [newest] is its last row.
 *
 * Yes when the chat was just opened (no [previous] tail), while the user is at
 * the end ([isFollowing]), and for a message they just sent, which they want to
 * see go. Otherwise they are reading further up, and every arrival in a busy
 * room, or a message disappearing, would pull the page out from under them.
 */
internal fun followsTail(previous: ThreadRow?, newest: ThreadRow, isFollowing: Boolean): Boolean = when {
    previous == null || isFollowing -> true
    // Older than the last tail means that one was deleted or expired, and this
    // is a message sent long ago that became the last row.
    newest.storedAt < previous.storedAt -> false
    else -> newest is ThreadRow.Message && newest.message.isOutgoing
}

/**
 * Keeps [listState] on the newest of [rows] for as long as the user is there;
 * see [followsTail] for when it moves.
 *
 * "There" is decided by scrolling only. The keyboard opening also pushes the
 * last rows out of sight, and someone typing a reply still wants to see what
 * arrives meanwhile.
 *
 * @param isPaused true while something else decides what is on screen.
 */
@Composable
internal fun FollowTail(listState: LazyListState, rows: List<ThreadRow>, isPaused: Boolean, animate: Boolean) {
    val currentRows by rememberUpdatedState(rows)
    val paused by rememberUpdatedState(isPaused)
    val animated by rememberUpdatedState(animate)

    // Started over per thread, by the rows' own: after a switch the previous
    // thread's rows stay for a moment, and theirs is no tail to compare with.
    LaunchedEffect(listState, rows.lastOrNull()?.conversationId) {
        var isFollowing = true
        var isMovingItself = false
        launch {
            snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                .drop(1)
                .collect { if (!isMovingItself) isFollowing = listState.isLastRowVisible() }
        }

        var previous: ThreadRow? = null
        // One collector rather than an effect per arrival: a burst would cancel
        // each scroll halfway, and halfway is not at the end.
        snapshotFlow { currentRows.lastOrNull() }.filterNotNull().distinctUntilChangedBy { it.key }.collect { newest ->
            val isOpening = previous == null
            val follows = followsTail(previous, newest, isFollowing)
            previous = newest
            if (paused || !follows) return@collect
            isMovingItself = true
            try {
                val tail = currentRows.lastIndex
                // No animation into a chat just opened: it would race through its history.
                if (animated && !isOpening) listState.animateScrollToItem(tail) else listState.scrollToItem(tail)
                isFollowing = true
            } catch (e: CancellationException) {
                // The user took hold of the list, which cancels this scroll and
                // nothing else. Only the screen going away ends the collector.
                currentCoroutineContext().ensureActive()
                isFollowing = listState.isLastRowVisible()
            } finally {
                isMovingItself = false
            }
        }
    }
}

private fun LazyListState.isLastRowVisible(): Boolean {
    val last = layoutInfo.visibleItemsInfo.lastOrNull() ?: return true
    return last.index >= layoutInfo.totalItemsCount - 1
}
