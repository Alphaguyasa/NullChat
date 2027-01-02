package et.alpha.nchat.ui.chat

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import et.alpha.nchat.R
import et.alpha.nchat.data.db.DeliveryState
import et.alpha.nchat.data.db.MessageEntity
import et.alpha.nchat.data.media.decodeBoundedImage
import et.alpha.nchat.mesh.Transfer
import et.alpha.nchat.mesh.TransferState
import et.alpha.nchat.mesh.canDeleteLocally
import et.alpha.nchat.mesh.protocol.MessagePacket
import et.alpha.nchat.mesh.protocol.Quote
import et.alpha.nchat.ui.components.EmptyState
import et.alpha.nchat.ui.components.MessageBubble
import et.alpha.nchat.ui.theme.Danger
import et.alpha.nchat.ui.theme.MonoBody
import et.alpha.nchat.ui.theme.MonoSmall
import et.alpha.nchat.ui.theme.MotionPlacementSpec
import et.alpha.nchat.ui.theme.MotionSpec
import et.alpha.nchat.ui.theme.NChatTheme
import et.alpha.nchat.ui.theme.rememberAnimationsEnabled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One conversation: history, live updates, and a send box.
 *
 * The bubbles and the delivery state come from `ui/components`, so this file
 * owns the thread — scrolling, banners, the send box, decoding attachments — and
 * owns none of the message chrome.
 *
 * @param peerId the peer to talk to, or null for the mesh-wide broadcast thread.
 * @param onForward takes a message's words to the chat picker; see `SharedText`.
 * @param draftToFill text shared or forwarded into this chat, put in the box
 *   once and reported taken through [onDraftFilled]. Never sent from here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    peerId: String?,
    onBack: () -> Unit,
    onPair: () -> Unit,
    modifier: Modifier = Modifier,
    onForward: (String) -> Unit = {},
    draftToFill: String? = null,
    onDraftFilled: () -> Unit = {},
    viewModel: ChatViewModel = hiltViewModel(),
) {
    // One effect, so the shared text lands after `bind` has put back this
    // thread's own draft, under it, and never in the previous thread's box.
    LaunchedEffect(peerId, draftToFill) {
        viewModel.bind(peerId)
        draftToFill?.let {
            viewModel.onShared(it)
            onDraftFilled()
        }
    }
    // Keyed on peerId so switching threads leaves the old one before entering
    // the new; resumed-only so a backgrounded app still gets notified.
    LifecycleResumeEffect(peerId) {
        viewModel.onVisible(peerId, visible = true)
        onPauseOrDispose { viewModel.onVisible(peerId, visible = false) }
    }

    val state by viewModel.state.collectAsState()
    val draft by viewModel.draft.collectAsState()
    val draftBytes by viewModel.draftBytes.collectAsState()
    val replyTo by viewModel.replyTo.collectAsState()
    val transfers by viewModel.transfers.collectAsState()
    val isPreparingImage by viewModel.isPreparingImage.collectAsState()
    val error by viewModel.errors.collectAsState()

    val animate = rememberAnimationsEnabled()
    val sends = rememberSendAnimations()

    val listState = rememberLazyListState()

    // Search lives on the screen, not in the ViewModel: it is a way of looking
    // at the list already here, and leaving the chat should end it.
    var isSearching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    // Position among the hits; -1 until the user moves, meaning the newest.
    var hitIndex by rememberSaveable { mutableIntStateOf(-1) }
    val hits = remember(state.messages, query, isSearching) {
        if (isSearching) ChatSearch.hits(state.messages, query) else emptyList()
    }
    val currentHit = when {
        hits.isEmpty() -> -1
        hitIndex in hits.indices -> hitIndex
        // Newest first, as a chat is read from the bottom up.
        else -> hits.lastIndex
    }
    val closeSearch = {
        isSearching = false
        query = ""
        hitIndex = -1
    }
    BackHandler(enabled = isSearching, onBack = closeSearch)
    val currentHitId = hits.getOrNull(currentHit)
    LaunchedEffect(currentHitId) {
        // An index into the rows, not the messages: timer lines sit between them.
        val row = currentHitId?.let { id -> state.rows.indexOfFirst { it.key == id } } ?: return@LaunchedEffect
        if (row < 0) return@LaunchedEffect
        if (animate) listState.animateScrollToItem(row) else listState.scrollToItem(row)
    }

    // Not while searching: a message arriving would yank the user away from
    // the match they are reading.
    FollowTail(listState, state.rows, isPaused = isSearching, animate = animate)

    // PickVisualMedia rather than GetContent: it runs in the system photo picker,
    // which needs no storage permission at all and shows only what the user
    // explicitly chooses. READ_MEDIA_IMAGES would mean asking for the whole
    // gallery to send one picture.
    //
    // The thread is the one the picker was opened from, not the one showing when
    // it returns: a notification tapped meanwhile opens another chat. Saveable,
    // because Android may kill the app behind the picker.
    var pictureFor by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri -> uri?.let { viewModel.onImagePicked(it, pictureFor) } }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val copiedText = stringResource(R.string.chat_copied)

    // Saveable so a rotation does not silently cancel a delete the user was
    // about to confirm.
    var pendingDelete by rememberSaveable { mutableStateOf<String?>(null) }
    pendingDelete?.let { messageId ->
        DeleteMessageDialog(
            onConfirm = {
                viewModel.onDelete(messageId)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }
    // By id, not by row: the dialog follows the live message, so a receipt that
    // lands while it is open turns "sent" into "delivered" in front of the user.
    var infoFor by rememberSaveable { mutableStateOf<String?>(null) }
    infoFor?.let { messageId ->
        // Deleted or expired while open: nothing left to describe, so the dialog
        // goes. Ids are tombstoned on delete, so a stale one never matches again.
        state.messages.firstOrNull { it.id == messageId }?.let { message ->
            MessageInfoDialog(message = message, onDismiss = { infoFor = null })
        }
    }
    // By id, like `infoFor`: a picture deleted or expired while open closes
    // the viewer instead of staying on screen after its message is gone.
    var viewingImage by rememberSaveable { mutableStateOf<String?>(null) }
    viewingImage?.let { messageId ->
        state.messages.firstOrNull { it.id == messageId }?.attachmentFile?.let { file ->
            ImageViewer(path = viewModel.attachmentPath(file), onDismiss = { viewingImage = null })
        }
    }
    var isRenaming by rememberSaveable { mutableStateOf(false) }
    if (isRenaming) {
        RenameDialog(
            current = state.nickname.orEmpty(),
            onSave = {
                viewModel.onRename(it)
                isRenaming = false
            },
            onDismiss = { isRenaming = false },
        )
    }
    var isDeletingChat by rememberSaveable { mutableStateOf(false) }
    if (isDeletingChat) {
        DeleteChatDialog(
            onConfirm = {
                viewModel.onDeleteChat()
                isDeletingChat = false
            },
            onDismiss = { isDeletingChat = false },
        )
    }
    var isBlocking by rememberSaveable { mutableStateOf(false) }
    if (isBlocking) {
        BlockDialog(
            onConfirm = {
                viewModel.onSetBlocked(true)
                isBlocking = false
            },
            onDismiss = { isBlocking = false },
        )
    }
    var isForgetting by rememberSaveable { mutableStateOf(false) }
    if (isForgetting) {
        ForgetDialog(
            onConfirm = {
                isForgetting = false
                viewModel.onForget()
                // The thread is about to stop existing; staying on it would show
                // an empty chat with a stranger's id.
                onBack()
            },
            onDismiss = { isForgetting = false },
        )
    }
    // CreateDocument rather than writing to Downloads: the system picker is the
    // user choosing the place, and it needs no storage permission.
    // Of the thread the dialog was confirmed in, as `pictureFor` above.
    var exportOf by rememberSaveable { mutableStateOf<String?>(null) }
    val exporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(ChatExport.MIME_TYPE),
    ) { uri -> uri?.let { viewModel.onExport(it, exportOf) } }
    var isExporting by rememberSaveable { mutableStateOf(false) }
    if (isExporting) {
        ExportDialog(
            onConfirm = {
                isExporting = false
                exportOf = peerId
                if (!exporter.launchIfPossible(viewModel.exportFileName())) viewModel.onNoPlaceToExport()
            },
            onDismiss = { isExporting = false },
        )
    }
    var isChoosingTimer by rememberSaveable { mutableStateOf(false) }
    if (isChoosingTimer) {
        DisappearingDialog(
            current = state.disappearAfterMillis,
            isBroadcast = state.isBroadcast,
            onChoose = {
                viewModel.onSetDisappearing(it)
                isChoosingTimer = false
            },
            onDismiss = { isChoosingTimer = false },
        )
    }
    LaunchedEffect(error) {
        error?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.onErrorShown()
        }
    }

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (isSearching) {
                ChatSearchBar(
                    query = query,
                    onQueryChange = {
                        query = it
                        hitIndex = -1
                    },
                    hitCount = hits.size,
                    current = currentHit,
                    onOlder = { hitIndex = ChatSearch.step(currentHit, hits.size, -1) },
                    onNewer = { hitIndex = ChatSearch.step(currentHit, hits.size, 1) },
                    onClose = closeSearch,
                )
            } else {
                val presence = when {
                    state.isBroadcast -> stringResource(R.string.peers_everyone_in_range)
                    state.isPeerOnline -> stringResource(R.string.chat_in_range)
                    else -> stringResource(R.string.chat_out_of_range)
                }
                val timerWords = rememberTimerWords()
                val disappears = state.disappearAfterMillis?.let {
                    stringResource(R.string.chat_subtitle_disappears, DisappearingTimer.label(it, timerWords))
                }
                val muted = if (state.isMuted) stringResource(R.string.chat_subtitle_muted) else null
                // Said in the bar, not only in the menu: an alert someone forgot
                // they set would otherwise look like the app reporting on its own.
                val watching = if (state.isWatchingRange) {
                    stringResource(R.string.chat_subtitle_range_alert)
                } else {
                    null
                }
                ChatTopBar(
                    title = if (state.isBroadcast) stringResource(R.string.peers_everyone) else state.title,
                    subtitle = listOfNotNull(presence, disappears, muted, watching).joinToString(" · "),
                    // A bare peer id is machine text people compare character by
                    // character; a name or the broadcast thread's "Everyone" is a word
                    // and reads as one.
                    isMonoTitle = !state.isBroadcast && !state.isNamed,
                    isOnline = state.isBroadcast || state.isPeerOnline,
                    onBack = onBack,
                    onSearch = { isSearching = true },
                    onRename = if (state.isBroadcast) null else ({ isRenaming = true }),
                    onDisappearing = { isChoosingTimer = true },
                    // Unmuting takes nothing away and muting is undone the same
                    // way, so neither asks first.
                    onMute = if (state.isBroadcast) null else ({ viewModel.onSetMuted(!state.isMuted) }),
                    isMuted = state.isMuted,
                    // Not while blocked: their arrival is not news anyone asked for.
                    onWatchRange = if (state.isBroadcast || state.isBlocked) {
                        null
                    } else {
                        ({ viewModel.onSetWatchRange(!state.isWatchingRange) })
                    },
                    isWatchingRange = state.isWatchingRange,
                    onDeleteChat = { isDeletingChat = true },
                    onExport = { isExporting = true },
                    // Unblocking takes nothing away, so only blocking asks first.
                    onBlock = when {
                        state.isBroadcast -> null
                        state.isBlocked -> ({ viewModel.onSetBlocked(false) })
                        else -> ({ isBlocking = true })
                    },
                    // Not while blocked: see `canForget`.
                    onForget = if (state.isBroadcast || state.isBlocked) null else ({ isForgetting = true }),
                    isBlocked = state.isBlocked,
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding(),
        ) {
            // Shown for the *absence* of verification rather than its presence.
            // A reassuring badge on a verified contact would train people to
            // read "no badge" as "fine", which is exactly backwards when
            // unverified is the default state of every contact.
            if (state.isBroadcast) {
                WarningBanner(text = stringResource(R.string.chat_broadcast_warning))
            } else if (state.isBlocked) {
                // Above the verification warning: while blocked, what this
                // person sends is not shown at all, which matters more than
                // whether their key was checked.
                WarningBanner(
                    text = stringResource(R.string.chat_blocked_banner),
                    actionLabel = stringResource(R.string.chat_unblock_action),
                    onAction = { viewModel.onSetBlocked(false) },
                )
            } else if (!state.isVerified) {
                WarningBanner(
                    text = stringResource(R.string.chat_unverified_warning),
                    actionLabel = stringResource(R.string.chat_pair_action),
                    onAction = onPair,
                )
            }

            Box(modifier = Modifier.weight(1f)) {
                // The title is empty only in the initial state, before the first
                // query has come back. Waiting for it keeps "no messages yet"
                // from flashing across a thread that in fact has history.
                if (state.rows.isEmpty() && state.title.isNotEmpty()) {
                    EmptyState(
                        modifier = Modifier.align(Alignment.Center),
                        title = stringResource(R.string.chat_empty_title),
                        // Says what the mesh will do with a message sent into an
                        // empty room, because "nobody is here" is not the same
                        // thing as "this will not work".
                        detail = stringResource(R.string.chat_empty_detail),
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(state.rows, key = { it.key }) { row ->
                            if (row is ThreadRow.TimerLine) {
                                TimerChangeLine(
                                    text = timerLineText(row.change, state.peerName, rememberTimerWords()),
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = if (animate) MotionSpec else null,
                                        placementSpec = if (animate) MotionPlacementSpec else null,
                                        fadeOutSpec = if (animate) MotionSpec else null,
                                    ),
                                )
                            } else {
                                val message = (row as ThreadRow.Message).message
                                ChatMessage(
                                    message = message,
                                    isBroadcast = state.isBroadcast,
                                    searchQuery = query.takeIf { isSearching }.orEmpty(),
                                    transfer = transfers[message.id],
                                    attachmentPath = message.attachmentFile
                                        ?.let(viewModel::attachmentPath),
                                    onResend = { viewModel.onResend(message.id) },
                                    onCopy = {
                                        scope.launch {
                                            clipboard.setClipEntry(
                                                // The answer only: the quoted words are
                                                // someone else's, already in the thread.
                                                messageClip(
                                                    Quote.replyText(message.body),
                                                    sensitive = !state.isBroadcast,
                                                ),
                                            )
                                            // Android 13 and later confirm a copy themselves.
                                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                                snackbarHostState.showSnackbar(copiedText)
                                            }
                                        }
                                    },
                                    onDelete = { pendingDelete = message.id },
                                    onReply = { viewModel.onReply(message) },
                                    // The sender's own words, as Copy takes them.
                                    onForward = { onForward(Quote.replyText(message.body)) },
                                    onInfo = { infoFor = message.id },
                                    onOpenImage = { viewingImage = message.id },
                                    // Settled on the row's first composition and kept:
                                    // a bubble scrolled out of view and back is the
                                    // same message, not a second send.
                                    animateSend = remember(message.id) {
                                        sends.isFreshSend(message) && animate
                                    },
                                    modifier = Modifier.animateItem(
                                        // No fade in: the bubble runs its own
                                        // entrance, and two overlapping entrances
                                        // read as a stutter. The list only animates
                                        // the rows the new message displaces.
                                        fadeInSpec = null,
                                        placementSpec = if (animate) MotionPlacementSpec else null,
                                        fadeOutSpec = if (animate) MotionSpec else null,
                                    ),
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider()
            replyTo?.let { quote ->
                ReplyStrip(quote = quote, onCancel = viewModel::onCancelReply)
            }
            SendBox(
                draft = draft,
                draftBytes = draftBytes,
                isPreparingImage = isPreparingImage,
                onDraftChange = viewModel::onDraftChange,
                onSend = viewModel::onSend,
                onPickImage = {
                    pictureFor = peerId
                    val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    if (!picker.launchIfPossible(request)) viewModel.onNoPictures()
                },
            )
        }
    }
}

/**
 * Launches, or returns false when the phone has nothing that answers. Some are
 * sold with the system's own file picker taken out, and there a tap on the
 * picture button, or on saving a chat, closed the app.
 */
private fun <I> ActivityResultLauncher<I>.launchIfPossible(input: I): Boolean = try {
    launch(input)
    true
} catch (_: ActivityNotFoundException) {
    false
}

/**
 * A centred line between the messages saying the disappearing timer changed,
 * and who changed it.
 *
 * Plain text, not a bubble, and nothing happens on a press: it is not
 * something anyone wrote, so there is nothing to copy, reply to or delete.
 */
@Composable
private fun TimerChangeLine(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 4.dp),
    )
}

/**
 * The thread's header: who you are talking to, and whether they can be reached.
 *
 * A plain Row rather than a Material `TopAppBar`. The bar carries two lines —
 * the peer and their reachability — and a `TopAppBar` is a fixed 64dp container
 * that clips whatever does not fit. At 200% font scale those two lines measure
 * around 100dp and the second one disappeared, taking the only statement this
 * screen makes about the radio with it. This grows instead. Internal so
 * `LargeFontTest` can hold it to that at 200%.
 */
@Composable
internal fun ChatTopBar(
    title: String,
    subtitle: String,
    isMonoTitle: Boolean,
    isOnline: Boolean,
    onBack: () -> Unit,
    onSearch: (() -> Unit)? = null,
    onRename: (() -> Unit)? = null,
    onDisappearing: (() -> Unit)? = null,
    onMute: (() -> Unit)? = null,
    isMuted: Boolean = false,
    onWatchRange: (() -> Unit)? = null,
    isWatchingRange: Boolean = false,
    onDeleteChat: (() -> Unit)? = null,
    onExport: (() -> Unit)? = null,
    onBlock: (() -> Unit)? = null,
    isBlocked: Boolean = false,
    onForget: (() -> Unit)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    // Read here: semantics blocks are not composable, so they cannot look up strings.
    val backLabel = stringResource(R.string.chat_back)
    val moreLabel = stringResource(R.string.chat_more_options)
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(end = 16.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Glyphs rather than vector assets throughout this screen:
            // material-icons is not in the Compose BOM here, and pulling
            // the artifact in for four symbols is not worth the size.
            IconButton(onClick = onBack) {
                Text(
                    text = "←",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    // The glyph is a picture of an arrow, not a word. Cleared and
                    // relabelled so a screen reader announces the button rather
                    // than reading out a punctuation character.
                    modifier = Modifier.clearAndSetSemantics {
                        contentDescription = backLabel
                    },
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = if (isMonoTitle) MonoBody else MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MonoSmall,
                    // Reachability is the one fact this screen can state about
                    // the link, so it is coloured rather than left as chrome.
                    color = if (isOnline) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            if (onSearch != null || onRename != null || onDisappearing != null || onMute != null || onDeleteChat != null ||
                onExport != null || onBlock != null || onForget != null
            ) {
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Text(
                            text = "⋮",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.clearAndSetSemantics {
                                contentDescription = moreLabel
                            },
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        onSearch?.let { search ->
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_search_action)) },
                                onClick = {
                                    menuOpen = false
                                    search()
                                },
                            )
                        }
                        onRename?.let { rename ->
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_rename_action)) },
                                onClick = {
                                    menuOpen = false
                                    rename()
                                },
                            )
                        }
                        onDisappearing?.let { choose ->
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_disappearing_action)) },
                                onClick = {
                                    menuOpen = false
                                    choose()
                                },
                            )
                        }
                        onMute?.let { toggle ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (isMuted) R.string.chat_unmute_action else R.string.chat_mute_action,
                                        ),
                                    )
                                },
                                onClick = {
                                    menuOpen = false
                                    toggle()
                                },
                            )
                        }
                        onWatchRange?.let { toggle ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (isWatchingRange) {
                                                R.string.chat_range_alert_off
                                            } else {
                                                R.string.chat_range_alert_on
                                            },
                                        ),
                                    )
                                },
                                onClick = {
                                    menuOpen = false
                                    toggle()
                                },
                            )
                        }
                        onExport?.let { export ->
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_export_action)) },
                                onClick = {
                                    menuOpen = false
                                    export()
                                },
                            )
                        }
                        onDeleteChat?.let { delete ->
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_delete_chat_action)) },
                                onClick = {
                                    menuOpen = false
                                    delete()
                                },
                            )
                        }
                        onBlock?.let { toggle ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (isBlocked) R.string.chat_unblock_action else R.string.chat_block_action,
                                        ),
                                    )
                                },
                                onClick = {
                                    menuOpen = false
                                    toggle()
                                },
                            )
                        }
                        onForget?.let { forget ->
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_forget_action)) },
                                onClick = {
                                    menuOpen = false
                                    forget()
                                },
                            )
                        }
                    }
                }
            }
        }
        // The design system forbids elevation shadows, so the bar is separated
        // from the thread by the hairline instead.
        HorizontalDivider()
    }
}

/**
 * The header while searching: the box, where the user is among the hits, and
 * a way through them.
 *
 * Replaces [ChatTopBar] rather than sitting under it, so the thread loses no
 * height to search on a small phone with the keyboard up. Grows like the bar it
 * replaces instead of clipping at 200% font scale.
 *
 * @param current index of the hit on screen, or -1 when there is none.
 */
@Composable
private fun ChatSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    hitCount: Int,
    current: Int,
    onOlder: () -> Unit,
    onNewer: () -> Unit,
    onClose: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    // Opening search is asking to type, so the keyboard comes up with it.
    LaunchedEffect(Unit) { focus.requestFocus() }
    val focusManager = LocalFocusManager.current
    val closeLabel = stringResource(R.string.chat_search_close)
    val olderLabel = stringResource(R.string.chat_search_older)
    val newerLabel = stringResource(R.string.chat_search_newer)
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Text(
                    text = "×",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.clearAndSetSemantics { contentDescription = closeLabel },
                )
            }
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focus),
                textStyle = MaterialTheme.typography.bodyLarge,
                placeholder = {
                    Text(
                        text = stringResource(R.string.chat_search_hint),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                // The results are already on screen; the key only puts the
                // keyboard away so the thread can be read.
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                shape = RoundedCornerShape(18.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    cursorColor = MaterialTheme.colorScheme.primary,
                ),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = when {
                    query.isBlank() -> ""
                    hitCount == 0 -> stringResource(R.string.chat_search_none)
                    else -> stringResource(R.string.chat_search_position, current + 1, hitCount)
                },
                style = MonoSmall,
                color = if (query.isNotBlank() && hitCount == 0) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.primary
                },
                // Announced as it changes, so a TalkBack user hears "no matches"
                // or "2 of 5" without leaving the box.
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            IconButton(onClick = onOlder, enabled = hitCount > 1) {
                Text(
                    text = "↑",
                    style = MaterialTheme.typography.titleLarge,
                    color = if (hitCount > 1) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.clearAndSetSemantics { contentDescription = olderLabel },
                )
            }
            IconButton(onClick = onNewer, enabled = hitCount > 1) {
                Text(
                    text = "↓",
                    style = MaterialTheme.typography.titleLarge,
                    color = if (hitCount > 1) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.clearAndSetSemantics { contentDescription = newerLabel },
                )
            }
        }
        HorizontalDivider()
    }
}

/**
 * A caution strip across the top of the thread.
 *
 * Deliberately not dismissible: the condition it reports does not go away by
 * being acknowledged, and a warning the user can silence is one they will
 * silence.
 *
 * Drawn as a thin bar with a `Danger` edge rather than a filled red block. The
 * unverified state is the *default* for every contact, so this is on screen most
 * of the time; a full-bleed alarm colour that is always present stops being read
 * within a day, while an edge stays legible without shouting.
 */
@Composable
internal fun WarningBanner(
    text: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Intrinsic height so the Danger edge can match the text it marks:
            // a Row is as tall as its tallest child, and fillMaxHeight on the
            // edge would otherwise have nothing finite to fill.
            .height(IntrinsicSize.Min)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(Danger),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = Danger,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        )
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction) { Text(text = actionLabel) }
        }
    }
}

/**
 * One row of the thread: a design-system bubble, plus whatever this message
 * carries beyond text.
 *
 * The delivery state passed down is the outgoing one only. An incoming message
 * has no delivery state worth showing — it is here, which is the whole story.
 */
@Composable
private fun ChatMessage(
    message: MessageEntity,
    isBroadcast: Boolean,
    modifier: Modifier = Modifier,
    searchQuery: String = "",
    transfer: Transfer? = null,
    attachmentPath: String? = null,
    animateSend: Boolean = false,
    onResend: () -> Unit = {},
    onCopy: () -> Unit = {},
    onDelete: () -> Unit = {},
    onReply: () -> Unit = {},
    onForward: () -> Unit = {},
    onInfo: () -> Unit = {},
    onOpenImage: () -> Unit = {},
) {
    val outgoing = message.isOutgoing
    val inFlight = transfer != null && transfer.state != TransferState.COMPLETE
    // Only ours, only failed. A queued message is still on its way and a second
    // copy would go out beside it; see `resendTarget` for the same rule below.
    val resendable = outgoing && message.deliveryState == DeliveryState.FAILED
    val copyable = message.body.isNotEmpty()
    val deletable = canDeleteLocally(message)
    // Anything that has arrived or gone out. Our own queued or failed message
    // has not reached anyone yet, so there is nothing for a reply to point at.
    val repliable = !outgoing || message.deliveryState == DeliveryState.SENT ||
        message.deliveryState == DeliveryState.DELIVERED
    val parsed = remember(message.body) { Quote.parse(message.body) }
    val text = parsed?.reply ?: message.body
    val highlights = remember(text, searchQuery) { ChatSearch.matches(text, searchQuery) }
    var menuOpen by remember { mutableStateOf(false) }
    val extras: @Composable (ColumnScope.() -> Unit)? =
        if (attachmentPath != null || inFlight) {
            {
                if (attachmentPath != null) {
                    AttachmentImage(
                        path = attachmentPath,
                        transfer = transfer,
                        onOpen = onOpenImage,
                        // The image would otherwise swallow the bubble's long
                        // press, and with it the only way to reach the menu.
                        onLongPress = { menuOpen = true },
                    )
                }
                if (transfer != null && inFlight) TransferIndicator(transfer)
            }
        } else {
            null
        }

    MessageBubble(
        text = text,
        quote = parsed?.quote,
        highlights = highlights,
        isOutgoing = outgoing,
        modifier = modifier,
        // In the broadcast thread anyone can be talking, so incoming bubbles are
        // labelled. A direct thread has only one possible sender.
        senderId = if (!outgoing && isBroadcast) message.senderId.take(SHORT_ID_CHARS) else null,
        timestamp = TIME_FORMAT.render(message.shownAt),
        deliveryState = message.deliveryState.takeIf { outgoing },
        // Only the recipient sees a packet's remaining ttl, so the count comes
        // back in its ACK. `DeliveryStateLabel` drops it on states with no route.
        hopCount = message.hops.takeIf { outgoing },
        animateSend = animateSend,
        onAction = onResend.takeIf { resendable },
        actionLabel = stringResource(R.string.chat_resend_action),
        // Every message has info, so the menu always has at least that entry;
        // a queued image is where it matters most, as the one row that says why.
        onLongAction = { menuOpen = true },
        longActionLabel = stringResource(R.string.chat_actions_label),
        menu = {
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                if (resendable) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_resend_action)) },
                        onClick = {
                            menuOpen = false
                            onResend()
                        },
                    )
                }
                if (repliable) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_reply_action)) },
                        onClick = {
                            menuOpen = false
                            onReply()
                        },
                    )
                }
                if (copyable) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_copy_action)) },
                        onClick = {
                            menuOpen = false
                            onCopy()
                        },
                    )
                    // Text only: an image would have to be re-sent in full,
                    // which is a different feature with a different cost.
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_forward_action)) },
                        onClick = {
                            menuOpen = false
                            onForward()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_info_action)) },
                    onClick = {
                        menuOpen = false
                        onInfo()
                    },
                )
                if (deletable) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_delete_action)) },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        },
        failedHint = stringResource(R.string.chat_resend_hint).takeIf { resendable },
        content = extras,
    )
}

/**
 * Asks before deleting, and says what "delete" can and cannot reach.
 *
 * The body is the point of the dialog: on a mesh with no server there is no
 * unsend, and someone who expects one would be misled by a plain "Delete?".
 */
@Composable
private fun DeleteMessageDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_delete_title)) },
        text = { Text(stringResource(R.string.chat_delete_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.chat_delete_confirm), color = Danger)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_delete_cancel)) }
        },
    )
}

/**
 * Who sent a message, when, and how far it got, as the rows of [messageInfoRows].
 *
 * Values are in the mono face, like ids and delivery words everywhere else, and
 * each row is one semantics node so a screen reader says label and value
 * together rather than as two unrelated words.
 */
@Composable
private fun MessageInfoDialog(message: MessageEntity, onDismiss: () -> Unit) {
    val rows = remember(message) { messageInfoRows(message, INFO_TIME_FORMAT::render) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_info_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                rows.forEach { row ->
                    Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
                        Text(
                            text = stringResource(infoLabel(row.field, message.isOutgoing)),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(text = row.value, style = MonoBody)
                    }
                }
                if (senderClockAhead(message)) {
                    Text(
                        text = stringResource(R.string.chat_info_clock_ahead),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_info_close)) }
        },
    )
}

/** An incoming "written" time is the sender's clock, and the label says so. */
private fun infoLabel(field: MessageInfoField, outgoing: Boolean): Int = when (field) {
    MessageInfoField.STATE -> R.string.chat_info_state
    MessageInfoField.FROM -> R.string.chat_info_from
    MessageInfoField.WRITTEN ->
        if (outgoing) R.string.chat_info_written else R.string.chat_info_written_theirs
    MessageInfoField.RECEIVED -> R.string.chat_info_received
    MessageInfoField.DISAPPEARS -> R.string.chat_info_disappears
}

/**
 * Confirms emptying a thread. Says what stays, so nobody believes it unsent
 * anything: the other phone keeps its copy and queued messages still go.
 */
@Composable
private fun DeleteChatDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_delete_chat_title)) },
        text = { Text(stringResource(R.string.chat_delete_chat_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.chat_delete_confirm), color = Danger)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_delete_cancel)) }
        },
    )
}

/**
 * Says what an export gives away before the picker opens. The file is the one
 * copy of a chat that this app cannot protect: not encrypted, outside the app
 * lock, and untouched by panic wipe and disappearing timers.
 */
@Composable
private fun ExportDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_export_title)) },
        text = { Text(stringResource(R.string.chat_export_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.chat_export_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_delete_cancel)) }
        },
    )
}

/**
 * Confirms a block. Says what it does not do as well: the sender is not told,
 * this phone still relays for them, and nothing already received goes away.
 */
@Composable
private fun BlockDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_block_title)) },
        text = { Text(stringResource(R.string.chat_block_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.chat_block_confirm), color = Danger)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_delete_cancel)) }
        },
    )
}

/**
 * Confirms forgetting a contact. Says what comes back: a phone in range
 * reappears at once, unverified, and someone expecting "forget" to make them
 * unreachable should know that block is the tool for that.
 */
@Composable
private fun ForgetDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_forget_title)) },
        text = { Text(stringResource(R.string.chat_forget_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.chat_forget_confirm), color = Danger)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_delete_cancel)) }
        },
    )
}

/**
 * Sets the user's own name for a peer.
 *
 * The body says who sees it: a name typed here is easily mistaken for one the
 * peer will receive, and someone who believed that might soften what they type.
 */
@Composable
private fun RenameDialog(current: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_rename_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.chat_rename_body))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge,
                    label = { Text(stringResource(R.string.chat_rename_label)) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                        cursorColor = MaterialTheme.colorScheme.primary,
                    ),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text) }) { Text(stringResource(R.string.chat_rename_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_delete_cancel)) }
        },
    )
}

/**
 * Picks this thread's disappearing timer.
 *
 * The body is the part that matters: the timer only reaches messages from now
 * on, and the other phone follows it only if its build knows how. Someone who
 * believed it also cleared the history already here, or a phone that never
 * got the update, would be trusting a deletion that never happens. In the
 * broadcast thread nobody is told at all.
 */
@Composable
private fun DisappearingDialog(
    current: Long?,
    isBroadcast: Boolean,
    onChoose: (Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_disappearing_title)) },
        text = {
            Column(modifier = Modifier.selectableGroup()) {
                Text(
                    stringResource(
                        if (isBroadcast) R.string.chat_disappearing_body else R.string.chat_disappearing_body_direct,
                    ),
                )
                Spacer(Modifier.height(8.dp))
                val timerWords = rememberTimerWords()
                DisappearingTimer.OPTIONS.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = option == current,
                                onClick = { onChoose(option) },
                                role = Role.RadioButton,
                            )
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // The row is the touch target and carries the semantics;
                        // the button is only the picture of the choice.
                        RadioButton(selected = option == current, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(DisappearingTimer.label(option, timerWords))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_delete_cancel)) }
        },
    )
}

/**
 * A copied message, flagged sensitive outside the broadcast thread.
 *
 * The flag keeps Android 13+ from previewing a direct message in the clipboard
 * overlay. Spelled as its string value because the constant only exists from
 * API 33; older versions ignore the extra.
 */
private fun messageClip(text: String, sensitive: Boolean): ClipEntry {
    val clip = ClipData.newPlainText("message", text)
    if (sensitive) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
    }
    return ClipEntry(clip)
}

/**
 * Which bubbles should play the send animation.
 *
 * The question is "did the user just send this", and the answer is the clock: a
 * message stamped after this screen opened cannot be history. Timestamps rather
 * than a diff of successive message lists, because the ViewModel is shared
 * across conversations and holds the previous thread's rows until the new query
 * returns — a diff would see a whole conversation appear at once and flash every
 * bubble in it.
 *
 * Only outgoing messages qualify. An incoming one was not sent from here, and
 * its timestamp came off another phone's clock, which this device has no reason
 * to trust to the millisecond.
 */
@Composable
private fun rememberSendAnimations(): SendAnimations =
    remember { SendAnimations(openedAt = System.currentTimeMillis()) }

/**
 * Deliberately not Compose state: it is read during composition and written in
 * the same pass, and making it observable would invalidate the thread every time
 * a bubble was marked.
 */
private class SendAnimations(private val openedAt: Long) {
    private val played = mutableSetOf<String>()

    /** True exactly once per message, for one the user sent while this screen was up. */
    fun isFreshSend(message: MessageEntity): Boolean =
        message.isOutgoing && message.timestamp >= openedAt && played.add(message.id)
}

/**
 * An image attachment, decoded off the main thread.
 *
 * `produceState` rather than a plain `remember`: these are small JPEGs, but
 * decoding one still costs milliseconds, and doing it inline in composition
 * would stutter the list on every scroll past a picture. Keyed by path, so a
 * bubble whose file appears later — an image still arriving — decodes as soon as
 * the file lands rather than staying blank.
 *
 * No image-loading library. Coil would be the obvious choice, but the whole
 * feature is one 14 KB JPEG from local storage, and BitmapFactory does that
 * without adding a dependency. The file may come from a stranger, so it is
 * decoded with bounds: see [decodeBoundedImage].
 */
@Composable
private fun AttachmentImage(
    path: String,
    transfer: Transfer?,
    onOpen: () -> Unit = {},
    onLongPress: () -> Unit = {},
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, path) {
        value = withContext(Dispatchers.IO) {
            decodeBoundedImage(path)?.asImageBitmap()
        }
    }

    Box(
        modifier = Modifier
            .widthIn(max = 240.dp)
            .clip(RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image != null) {
            Image(
                bitmap = image,
                // Null rather than a generic "image": a description that says
                // nothing is noise to a screen reader. The sender is announced
                // by the bubble's own label.
                contentDescription = null,
                // Only once decoded: a placeholder has nothing to enlarge.
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClickLabel = stringResource(R.string.chat_view_image),
                        onClick = onOpen,
                        onLongClickLabel = stringResource(R.string.chat_actions_label),
                        onLongClick = onLongPress,
                    ),
                contentScale = ContentScale.FillWidth,
            )
        } else {
            // A placeholder of roughly image proportions, so the bubble does not
            // resize under the user when the picture finishes arriving.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 3f)
                    // BgSurface, not BgBase: inside an outgoing bubble's accent
                    // wash a base-coloured block reads as a hole punched through
                    // the bubble rather than as a picture that has not arrived.
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (transfer?.state == TransferState.FAILED) "!" else "…",
                    style = MaterialTheme.typography.titleLarge,
                    color = if (transfer?.state == TransferState.FAILED) {
                        Danger
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

/**
 * Progress for an image moving across the mesh in ~280 pieces.
 *
 * Shown as a determinate bar with a fragment count rather than a spinner,
 * because on a slow link this genuinely takes tens of seconds and an
 * indeterminate spinner for that long is indistinguishable from a hang.
 *
 * The count is monospace for the same reason hop counts are: it is a number that
 * changes every few hundred milliseconds, and a proportional font makes the
 * whole line jitter as the digits change width.
 */
@Composable
private fun TransferIndicator(transfer: Transfer) {
    val failed = transfer.state == TransferState.FAILED
    Column(modifier = Modifier.fillMaxWidth()) {
        if (!failed) {
            LinearProgressIndicator(
                progress = { transfer.fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 4.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.outlineVariant,
                drawStopIndicator = {},
            )
        }
        Text(
            text = when {
                failed && transfer.isOutgoing -> "not sent — nobody in range"
                failed -> "incomplete — pieces did not arrive"
                transfer.isOutgoing -> "sending ${transfer.completed}/${transfer.total}"
                else -> "receiving ${transfer.completed}/${transfer.total}"
            },
            style = MonoSmall,
            color = if (failed) Danger else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * What the next send will quote, with a way out.
 *
 * Above the box rather than inside it, so the quote is plainly not part of the
 * text being typed and the byte counter's jump when a reply starts has a cause
 * the user can see.
 */
@Composable
private fun ReplyStrip(quote: String, onCancel: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.primary),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                text = stringResource(R.string.chat_replying_to),
                style = MonoSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = quote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val cancelLabel = stringResource(R.string.chat_reply_cancel)
        IconButton(onClick = onCancel) {
            Text(
                text = "×",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clearAndSetSemantics { contentDescription = cancelLabel },
            )
        }
    }
}

@Composable
private fun SendBox(
    draft: String,
    draftBytes: Int,
    isPreparingImage: Boolean,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onPickImage: () -> Unit,
) {
    val overLimit = draftBytes > MessagePacket.MAX_TEXT_BYTES
    val canSend = draft.isNotBlank() && !overLimit
    // Resolved here: the semantics block below is not composable.
    val attachDescription = stringResource(
        if (isPreparingImage) R.string.chat_preparing_image else R.string.chat_attach_image,
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        // Disabled while a pick is being downscaled, so a second pick cannot
        // start before the first has a row to attach itself to.
        IconButton(
            onClick = onPickImage,
            enabled = !isPreparingImage,
            modifier = Modifier.padding(bottom = 24.dp),
        ) {
            Text(
                text = if (isPreparingImage) "…" else "+",
                style = MaterialTheme.typography.titleLarge,
                color = if (isPreparingImage) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.primary
                },
                // Says what the button does, and what it is busy doing — a
                // screen reader gets nothing usable out of "+" or an ellipsis.
                modifier = Modifier.clearAndSetSemantics {
                    contentDescription = attachDescription
                },
            )
        }
        OutlinedTextField(
            value = draft,
            onValueChange = onDraftChange,
            modifier = Modifier.weight(1f),
            textStyle = MaterialTheme.typography.bodyLarge,
            placeholder = {
                Text(
                    text = stringResource(R.string.chat_composer_placeholder),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            isError = overLimit,
            supportingText = {
                // Counted in bytes, not characters: one emoji costs four, and a
                // character counter would quietly mislead.
                Text(
                    text = stringResource(R.string.chat_composer_bytes, draftBytes, MessagePacket.MAX_TEXT_BYTES),
                    style = MonoSmall,
                    color = if (overLimit) Danger else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            shape = RoundedCornerShape(18.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                errorBorderColor = Danger,
                cursorColor = MaterialTheme.colorScheme.primary,
            ),
            maxLines = 6,
        )
        Spacer(Modifier.width(4.dp))
        TextButton(
            onClick = onSend,
            enabled = canSend,
            modifier = Modifier.padding(bottom = 20.dp),
        ) {
            Text(text = stringResource(R.string.chat_send), style = MaterialTheme.typography.labelLarge)
        }
    }
}

private const val SHORT_ID_CHARS = 8
private val TIME_FORMAT = ClockFormat("HH:mm")

// Seconds and the date: the info dialog exists for the cases where "14:32" is
// not enough, such as a message carried overnight.
private val INFO_TIME_FORMAT = ClockFormat("d MMM yyyy, HH:mm:ss")

/** The chrome around the thread: the bar, and what a thread with nothing in it says. */
@Preview(showBackground = true, backgroundColor = 0xFF0E1A26)
@Composable
private fun ChatChromePreview() {
    NChatTheme {
        Column(modifier = Modifier.background(MaterialTheme.colorScheme.background)) {
            ChatTopBar(
                title = "9e8b7a65",
                subtitle = stringResource(R.string.chat_in_range),
                isMonoTitle = true,
                isOnline = true,
                onBack = {},
            )
            WarningBanner(
                text = stringResource(R.string.chat_unverified_warning),
                actionLabel = stringResource(R.string.chat_pair_action),
                onAction = {},
            )
            EmptyState(
                modifier = Modifier.padding(top = 48.dp),
                title = stringResource(R.string.chat_empty_title),
                detail = stringResource(R.string.chat_empty_detail),
            )
            Spacer(Modifier.height(48.dp))
            ChatTopBar(
                title = stringResource(R.string.peers_everyone),
                subtitle = stringResource(R.string.peers_everyone_in_range),
                isMonoTitle = false,
                isOnline = true,
                onBack = {},
            )
            WarningBanner(text = stringResource(R.string.chat_broadcast_warning))
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0E1A26)
@Composable
private fun ChatPreview() {
    NChatTheme {
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(vertical = 12.dp),
        ) {
            WarningBanner(
                text = stringResource(R.string.chat_unverified_warning),
                actionLabel = stringResource(R.string.chat_pair_action),
                onAction = {},
            )
            Spacer(Modifier.height(12.dp))
            Column(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ChatMessage(
                    message = MessageEntity(
                        id = "a", conversationId = "c", senderId = "9e8b7a65",
                        body = "meet me at the north gate", timestamp = 1_700_000_000_000,
                        deliveryState = DeliveryState.DELIVERED, isOutgoing = false,
                    ),
                    isBroadcast = true,
                )
                ChatMessage(
                    message = MessageEntity(
                        id = "b", conversationId = "c", senderId = "1ac3f00d",
                        body = "on my way", timestamp = 1_700_000_060_000,
                        deliveryState = DeliveryState.SENT, isOutgoing = true,
                    ),
                    isBroadcast = true,
                )
                ChatMessage(
                    message = MessageEntity(
                        id = "r", conversationId = "c", senderId = "9e8b7a65",
                        body = "> on my way\nsee you there", timestamp = 1_700_000_090_000,
                        deliveryState = DeliveryState.DELIVERED, isOutgoing = false,
                    ),
                    isBroadcast = true,
                )
                ChatMessage(
                    message = MessageEntity(
                        id = "c", conversationId = "c", senderId = "1ac3f00d",
                        body = "no one in range yet", timestamp = 1_700_000_120_000,
                        deliveryState = DeliveryState.PENDING, isOutgoing = true,
                    ),
                    isBroadcast = true,
                )
                ChatMessage(
                    message = MessageEntity(
                        id = "d", conversationId = "c", senderId = "1ac3f00d",
                        body = "", timestamp = 1_700_000_180_000,
                        deliveryState = DeliveryState.PENDING, isOutgoing = true,
                        attachmentFile = "d.jpg",
                    ),
                    isBroadcast = true,
                    transfer = Transfer(
                        messageId = "d", completed = 96, total = 282, isOutgoing = true,
                    ),
                    attachmentPath = "/nonexistent-in-preview.jpg",
                )
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider()
            SendBox(
                draft = "hello",
                draftBytes = 5,
                isPreparingImage = false,
                onDraftChange = {},
                onSend = {},
                onPickImage = {},
            )
        }
    }
}

/** A direct chat in each delivery state. Also the README's screenshot of a chat; see `ReadmeScreenshots`. */
@Preview(showBackground = true, backgroundColor = 0xFF0E1A26)
@Composable
internal fun DirectChatPreview() {
    fun message(id: String, body: String, minute: Int, state: DeliveryState, isOutgoing: Boolean, hops: Int? = null) =
        MessageEntity(
            id = id, conversationId = "c", senderId = if (isOutgoing) "1ac3f00d" else "9e8b7a65",
            body = body, timestamp = 1_700_000_000_000 + minute * 60_000L,
            deliveryState = state, isOutgoing = isOutgoing, hops = hops,
        )
    NChatTheme {
        Column(modifier = Modifier.background(MaterialTheme.colorScheme.background)) {
            ChatTopBar(
                title = "Maya",
                subtitle = stringResource(R.string.chat_in_range),
                isMonoTitle = false,
                isOnline = true,
                onBack = {},
                onSearch = {},
            )
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    message("a", "meet me at the north gate", 0, DeliveryState.DELIVERED, isOutgoing = false, hops = 2),
                    message("b", "on my way", 1, DeliveryState.DELIVERED, isOutgoing = true, hops = 2),
                    message("d", "> on my way\nno signal here, but this still works", 3, DeliveryState.DELIVERED, isOutgoing = false, hops = 1),
                    message("e", "nice. ten minutes", 4, DeliveryState.SENT, isOutgoing = true),
                    message("f", "are you still there?", 9, DeliveryState.PENDING, isOutgoing = true),
                ).forEach { ChatMessage(message = it, isBroadcast = false) }
            }
            HorizontalDivider()
            SendBox(
                draft = "",
                draftBytes = 0,
                isPreparingImage = false,
                onDraftChange = {},
                onSend = {},
                onPickImage = {},
            )
        }
    }
}
