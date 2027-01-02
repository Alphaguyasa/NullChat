package et.alpha.nchat.ui.chat

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import et.alpha.nchat.R
import et.alpha.nchat.data.db.BROADCAST_CONVERSATION_ID
import et.alpha.nchat.data.db.MessageEntity
import et.alpha.nchat.data.db.directConversationId
import et.alpha.nchat.data.db.preferredName
import et.alpha.nchat.data.media.AttachmentStore
import et.alpha.nchat.data.media.ImageScaler
import et.alpha.nchat.data.repo.MessageRepository
import et.alpha.nchat.data.repo.PeerRepository
import et.alpha.nchat.data.settings.AppLockStore
import et.alpha.nchat.data.settings.RangeWatchStore
import et.alpha.nchat.di.logUncaught
import et.alpha.nchat.mesh.MeshCoordinator
import et.alpha.nchat.mesh.SendResult
import et.alpha.nchat.mesh.Transfer
import et.alpha.nchat.mesh.TransferTracker
import et.alpha.nchat.mesh.protocol.MessagePacket
import et.alpha.nchat.mesh.protocol.Quote
import et.alpha.nchat.service.ForegroundConversation
import et.alpha.nchat.ui.peers.peerLabel
import et.alpha.nchat.ui.share.SharedText
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ChatState(
    val messages: List<MessageEntity> = emptyList(),
    /** What the thread shows: [messages] with the timer lines between them. */
    val rows: List<ThreadRow> = emptyList(),
    /** The peer's name for timer lines, or null when it has none (or in the broadcast thread). */
    val peerName: String? = null,
    val title: String = "",
    val isPeerOnline: Boolean = false,
    val isBroadcast: Boolean = true,
    /**
     * Whether the user has confirmed this peer's key by QR.
     *
     * Drives the warning banner. False for a peer whose key merely arrived over
     * the radio, because nothing about that ties the key to a person.
     */
    val isVerified: Boolean = false,
    /** The user's own name for this peer, for the rename dialog to start from. */
    val nickname: String? = null,
    /** True when [title] is a name rather than a bare peer id. */
    val isNamed: Boolean = false,
    /** This thread's disappearing timer on this phone, or null when off. */
    val disappearAfterMillis: Long? = null,
    /** True when the user blocked this peer; its new messages are dropped. */
    val isBlocked: Boolean = false,
    /** True when the user muted this thread's notifications. */
    val isMuted: Boolean = false,
    /** True when the user asked to be told when this contact comes into range. */
    val isWatchingRange: Boolean = false,
)

/**
 * State for one conversation.
 *
 * The target is supplied by [bind] rather than by a `SavedStateHandle`, because
 * this app has two screens and no navigation graph to carry arguments — see the
 * host in `MeshChatScreen`. Everything downstream keys off that flow, so
 * rebinding simply re-points the queries.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ChatViewModel @Inject constructor(
    private val messages: MessageRepository,
    private val peers: PeerRepository,
    private val coordinator: MeshCoordinator,
    private val imageScaler: ImageScaler,
    private val attachments: AttachmentStore,
    private val foregroundConversation: ForegroundConversation,
    private val rangeWatch: RangeWatchStore,
    private val appLock: AppLockStore,
    @ApplicationContext private val context: Context,
    transferTracker: TransferTracker,
) : ViewModel() {

    /** Null means the mesh-wide broadcast thread. */
    private val peerId = MutableStateFlow<String?>(null)

    private val _draft = MutableStateFlow("")
    val draft: StateFlow<String> = _draft.asStateFlow()

    /**
     * The snippet the next send will quote, or null for a plain message.
     *
     * Held as the snippet text rather than the message id: the quote is words,
     * not a link (see `Quote`), so a message deleted while the reply is being
     * typed still leaves something to quote.
     */
    private val _replyTo = MutableStateFlow<String?>(null)
    val replyTo: StateFlow<String?> = _replyTo.asStateFlow()

    /** Drafts of the threads not on screen; the open one lives in [_draft] and [_replyTo]. */
    private val drafts = Drafts()

    /** Progress bars for images in flight, keyed by message id. */
    val transfers: StateFlow<Map<String, Transfer>> = transferTracker.transfers

    /**
     * True while a picked image is being downscaled.
     *
     * Separate from [transfers] because it happens before the message row exists:
     * decoding and re-compressing a camera photo takes long enough on a
     * mid-range phone to look like the button did nothing.
     */
    private val _isPreparingImage = MutableStateFlow(false)
    val isPreparingImage: StateFlow<Boolean> = _isPreparingImage.asStateFlow()

    /** One-shot snackbar text: failures (an unreadable pick, an empty mesh), and an export's outcome. */
    private val _errors = MutableStateFlow<String?>(null)
    val errors: StateFlow<String?> = _errors.asStateFlow()

    /**
     * Runs something the user asked for, and says so when it could not be stored.
     *
     * Room throws when the phone's storage is full, and an exception leaving a
     * bare `viewModelScope.launch` closes the app.
     */
    private fun launchAction(block: suspend CoroutineScope.() -> Unit) = viewModelScope.launch(
        CoroutineExceptionHandler { _, _ ->
            _errors.value = context.getString(R.string.chat_change_not_saved)
        },
        block = block,
    )

    /**
     * Marks a thread read. Nobody asked for this write, so a failure is only
     * logged: the unread badge stays, and opening a chat still works.
     */
    private fun markRead(conversationId: String) {
        viewModelScope.launch(logUncaught(TAG)) { messages.markRead(conversationId) }
    }

    val state: StateFlow<ChatState> = peerId.flatMapLatest { peer ->
        combine(
            combine(
                messages.observeMessages(conversationIdFor(peer)),
                messages.observeTimerChanges(conversationIdFor(peer)),
            ) { rows, changes -> rows to threadRows(rows, changes) },
            // Bound links only: a stranger advertising this peer's id must not
            // make it look like the peer is next to us.
            coordinator.boundPeers.map { bound -> peer == null || peer in bound },
            // A peer row may not exist yet for someone we have never heard from,
            // which reads as unverified — correctly.
            if (peer == null) flowOf(null) else peers.observePeer(peer),
            messages.observeConversation(conversationIdFor(peer)),
            rangeWatch.watched.map { peer != null && peer in it },
        ) { (rows, thread), online, peerRow, conversation, watchingRange ->
            val name = peerRow?.preferredName
            ChatState(
                messages = rows,
                rows = thread,
                peerName = name,
                // A named peer reads like the peer list; an unnamed one keeps its
                // full id, the one thing to compare against a QR code.
                title = when {
                    peer == null -> EVERYONE
                    name != null -> peerLabel(name, peer)
                    else -> peer
                },
                nickname = peerRow?.nickname,
                isNamed = name != null,
                isPeerOnline = online,
                isBroadcast = peer == null,
                isVerified = peerRow?.isVerified == true,
                disappearAfterMillis = conversation?.disappearAfterMillis,
                isBlocked = peerRow?.isBlocked == true,
                isMuted = conversation?.isMuted == true,
                isWatchingRange = watchingRange,
            )
        }
    }
        // Every receipt, relay count and new message re-emits the whole thread,
        // and `threadRows` walks all of it to rebuild day dividers and timer
        // lines. On the main thread that was a dropped frame per receipt in a
        // long chat, so the rows are built on Default and only the result is
        // handed to the UI.
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = ChatState(),
        )

    /**
     * Bytes the draft would occupy on the wire, quote included.
     *
     * The quote travels in the same body, so a counter that left it out would
     * let the user type up to a limit the send then refuses.
     */
    val draftBytes: StateFlow<Int> = combine(_draft, _replyTo) { draft, quote ->
        MessagePacket.bodyByteCount(outgoingBody(draft, quote))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), 0)

    /** Points this ViewModel at a conversation. Null opens the broadcast thread. */
    fun bind(target: String?) {
        if (peerId.value == target) return
        val restored = drafts.swap(
            leaving = conversationIdFor(peerId.value),
            draft = Draft(_draft.value, _replyTo.value),
            entering = conversationIdFor(target),
        )
        peerId.value = target
        _draft.value = restored.text
        _replyTo.value = restored.replyTo
        markRead(conversationIdFor(target))
    }

    /**
     * Tells the app this thread is on screen, or no longer is.
     *
     * Silences its notifications while the user is reading it. Also marks it
     * read on the way in, and again on the way out: everything that arrived
     * while the thread was on screen has been seen, and without the second
     * mark it would come back as unread on the peer list.
     *
     * Takes the thread explicitly rather than reading the bound one: the
     * resume effect can run before [bind]'s coroutine has re-pointed this
     * ViewModel, and would then silence the previous thread instead.
     *
     * Behind the app lock nothing is being read. Coming back to a locked app
     * resumes the chat for a moment before the lock screen replaces it, and that
     * moment must not clear notifications or mark as read what nobody has seen.
     * Unlocking brings the chat back, and with it this call.
     */
    fun onVisible(target: String?, visible: Boolean) {
        val conversationId = conversationIdFor(target)
        val isLocked = appLock.gate.locked.value
        if (visible && !isLocked) {
            foregroundConversation.enter(conversationId)
        } else {
            foregroundConversation.leave(conversationId)
        }
        if (!isLocked) markRead(conversationId)
    }

    fun onDraftChange(value: String) {
        _draft.value = value
    }

    /** Puts text shared or forwarded here into the box, under anything already typed. */
    fun onShared(text: String) {
        _draft.value = SharedText.intoDraft(_draft.value, text)
    }

    /** Starts a reply to [message]; the next send quotes it. */
    fun onReply(message: MessageEntity) {
        _replyTo.value = Quote.snippetOf(message.body)
    }

    fun onCancelReply() {
        _replyTo.value = null
    }

    /**
     * Sends the draft, clearing the box immediately.
     *
     * Safe to clear before the send resolves: the message is a PENDING row a
     * moment later and is on screen, so leaving the text in the box would show
     * it twice. When there is no row, because the send was refused, the text
     * comes back; see [giveBack].
     */
    fun onSend() {
        val text = _draft.value.trim()
        if (text.isEmpty()) return
        val quote = _replyTo.value
        val body = outgoingBody(text, quote)
        if (!MessagePacket.isSendable(body)) return

        val target = peerId.value
        _draft.value = ""
        _replyTo.value = null
        launchAction {
            when (val result = coordinator.send(body = body, recipientHexId = target)) {
                is SendResult.Rejected -> {
                    giveBack(target, Draft(text, quote))
                    _errors.value = context.getString(sendFailureText(result.reason))
                }
                // Only long, fragmented text can fail outright; a short message
                // with nobody in range is Pending and goes out later.
                is SendResult.Failed -> _errors.value = context.getString(sendFailureText(result.reason))
                SendResult.Pending, SendResult.Sent -> Unit
            }
        }
    }

    /**
     * Returns the text of a refused send to the box of the thread it was written
     * in, above anything typed since. The user may have switched threads.
     */
    private fun giveBack(target: String?, unsent: Draft) {
        if (peerId.value == target) {
            val merged = unsent.above(Draft(_draft.value, _replyTo.value))
            _draft.value = merged.text
            _replyTo.value = merged.replyTo
        } else {
            drafts.giveBack(conversationIdFor(target), unsent)
        }
    }

    /**
     * Downscales a picked image and sends it.
     *
     * Scaling first, off the main thread, is what keeps a 12-megapixel pick from
     * either freezing the UI or being handed to a mesh that cannot carry it —
     * see `ImagePolicy` for why the ceiling is where it is.
     *
     * Takes the thread explicitly, like [onExport]: if the process died while the
     * picker was open, the result arrives before [bind] has re-pointed this
     * ViewModel. Reading the bound thread then sent a picture meant for one
     * contact to everyone in range.
     */
    fun onImagePicked(uri: Uri, target: String?) {
        if (_isPreparingImage.value) return

        launchAction {
            _isPreparingImage.value = true
            val scaled = try {
                imageScaler.scale(uri)
            } finally {
                _isPreparingImage.value = false
            }

            if (scaled == null) {
                _errors.value = context.getString(R.string.chat_image_prepare_failed)
                return@launchAction
            }

            when (val result = coordinator.sendImage(scaled.jpeg, target)) {
                is SendResult.Rejected -> _errors.value = context.getString(sendFailureText(result.reason))
                // Images are not store-and-forwarded: a fragment that finds no
                // peer ends the transfer, so this is a real failure the user has
                // to know about, not the quiet "will go out later" that text gets.
                is SendResult.Failed -> _errors.value = context.getString(sendFailureText(result.reason))
                SendResult.Pending, SendResult.Sent -> Unit
            }
        }
    }

    /**
     * Sends a failed message again, in its place at the bottom of the thread.
     *
     * Every outcome but Rejected shows up in the row itself, so only that one
     * needs a message of its own.
     */
    fun onResend(messageId: String) {
        launchAction {
            when (val result = coordinator.resend(messageId)) {
                is SendResult.Rejected -> _errors.value = context.getString(sendFailureText(result.reason))
                is SendResult.Failed -> _errors.value = context.getString(sendFailureText(result.reason))
                SendResult.Pending, SendResult.Sent -> Unit
            }
        }
    }

    /**
     * Deletes a message from this phone. The menu only offers it where
     * `canDeleteLocally` allows, so a refusal here means the row went first.
     */
    fun onDelete(messageId: String) {
        launchAction {
            if (!coordinator.deleteLocally(messageId)) {
                _errors.value = context.getString(R.string.chat_delete_failed)
            }
        }
    }

    /** Empties the open thread on this phone; the user's queued messages stay. */
    fun onDeleteChat() {
        val peer = peerId.value
        clearDraft()
        launchAction { coordinator.deleteChat(peer) }
    }

    /**
     * Forgets the open peer; see `MeshCoordinator.forgetPeer` for what goes and
     * why its keys stay. The screen leaves the thread at once rather than
     * waiting: the work runs in the mesh scope and finishes either way.
     */
    fun onForget() {
        val peer = peerId.value ?: return
        clearDraft()
        // A forgotten contact comes back as a stranger; nobody asked to hear about one.
        rangeWatch.setWatched(peer, false)
        launchAction { coordinator.forgetPeer(peer) }
    }

    /**
     * Empties the box, so the next [bind] has nothing to keep for a thread
     * the user just wiped. A draft surviving "Delete chat" would be the one
     * part of the conversation still on the phone.
     */
    private fun clearDraft() {
        _draft.value = ""
        _replyTo.value = null
    }

    /** The name the save dialog suggests for this chat's export. */
    fun exportFileName(): String =
        ChatExport.fileName(state.value.title, SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date()))

    /**
     * Writes the open thread as text to [uri], a document the user just created
     * in the system file picker.
     *
     * Read from the database at the moment of export rather than from [state],
     * which can lag a message that landed while the picker was open. Only ever
     * called from that picker's result, so nothing is written anywhere the user
     * did not choose; the app holds no storage permission for this.
     *
     * Takes the thread explicitly, like [onVisible]: if the process died while
     * the picker was open, the result arrives before [bind] has re-pointed this
     * ViewModel, and reading the bound thread would save the broadcast thread
     * under the contact's file name. The title is looked up for the same reason.
     */
    fun onExport(uri: Uri, peer: String?) {
        launchAction {
            val title = when (peer) {
                null -> EVERYONE
                else -> peers.findPeer(peer)?.preferredName?.let { peerLabel(it, peer) } ?: peer
            }
            val rows = messages.observeMessages(conversationIdFor(peer)).first()
            // A direct thread has one other sender, already named by the title;
            // the broadcast thread labels each sender as its bubbles do.
            val names = if (peer == null) {
                peers.observePeers().first().associate { it.id to it.preferredName }
            } else {
                emptyMap()
            }
            val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            val text = ChatExport.render(
                title = title,
                exportedAt = timeFormat.format(Date()),
                messages = rows,
                senderLabel = { id -> if (peer != null) title else peerLabel(names[id], id) },
                formatTime = { timeFormat.format(Date(it)) },
            )
            val saved = withContext(Dispatchers.IO) {
                try {
                    // "wt" truncates: picking an existing, longer file must not
                    // leave its old tail after the new text.
                    context.contentResolver.openOutputStream(uri, "wt")?.use {
                        it.write(text.toByteArray(Charsets.UTF_8))
                        true
                    } ?: false
                } catch (e: IOException) {
                    false
                } catch (e: SecurityException) {
                    false
                } catch (e: IllegalArgumentException) {
                    // A provider that does not support the "wt" mode.
                    false
                }
            }
            _errors.value = context.getString(if (saved) R.string.chat_export_saved else R.string.chat_export_failed)
        }
    }

    /** The phone has nothing to pick a picture with. */
    fun onNoPictures() {
        _errors.value = context.getString(R.string.chat_image_prepare_failed)
    }

    /** The phone has nothing to choose a place for the export with. */
    fun onNoPlaceToExport() {
        _errors.value = context.getString(R.string.chat_export_failed)
    }

    /** Absolute path of a stored attachment, for the bubble to decode. */
    fun attachmentPath(fileName: String): String = attachments.pathFor(fileName)

    fun onErrorShown() {
        _errors.value = null
    }

    private fun outgoingBody(draft: String, quote: String?): String {
        val text = draft.trim()
        // A quote with nothing under it is not a reply; the count shows the bare draft.
        return if (quote == null || text.isEmpty()) text else Quote.compose(quote, text)
    }

    /**
     * Saves the user's nickname for the open peer; blank input removes it.
     * Does nothing in the broadcast thread, which is nobody in particular.
     */
    fun onRename(input: String) {
        val peer = peerId.value ?: return
        launchAction { peers.rename(peer, input) }
    }

    /**
     * Blocks or unblocks the open peer. Does nothing in the broadcast thread:
     * a spammer there is blocked from their own chat, reached from the peer list.
     */
    fun onSetBlocked(blocked: Boolean) {
        val peer = peerId.value ?: return
        launchAction {
            peers.block(peer, blocked)
            // Whatever it last said stays in the shade otherwise.
            if (blocked) coordinator.withdrawNotification(directConversationId(peer))
        }
    }

    /** Sets this thread's disappearing timer; null turns it off. */
    fun onSetDisappearing(millis: Long?) {
        val peer = peerId.value
        launchAction { coordinator.setDisappearing(peer, millis) }
    }

    /**
     * Mutes or unmutes this thread's notifications. Direct chats only: the
     * broadcast thread never notifies (see `MessageNotificationPolicy`).
     */
    fun onSetMuted(muted: Boolean) {
        val peer = peerId.value ?: return
        launchAction { messages.setMuted(directConversationId(peer), peer, muted) }
    }

    /**
     * Turns "tell me when this contact is in range" on or off. Direct chats
     * only: "everyone" has no single arrival to announce.
     */
    fun onSetWatchRange(watch: Boolean) {
        val peer = peerId.value ?: return
        rangeWatch.setWatched(peer, watch)
    }

    private fun conversationIdFor(peer: String?): String =
        peer?.let(::directConversationId) ?: BROADCAST_CONVERSATION_ID

    private companion object {
        const val TAG = "ChatViewModel"
        const val EVERYONE = "Everyone"
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
