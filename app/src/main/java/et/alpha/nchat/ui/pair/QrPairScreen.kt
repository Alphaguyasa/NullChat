package et.alpha.nchat.ui.pair

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview as PreviewAnnotation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import et.alpha.nchat.R
import et.alpha.nchat.ui.components.FingerprintWords
import et.alpha.nchat.ui.permissions.findActivity
import et.alpha.nchat.ui.permissions.openAppSettings
import et.alpha.nchat.ui.theme.AccentBright
import et.alpha.nchat.ui.theme.BgBase
import et.alpha.nchat.ui.theme.Hairline
import et.alpha.nchat.ui.theme.MonoSmall
import et.alpha.nchat.ui.theme.NChatTheme
import et.alpha.nchat.ui.theme.motionSpec
import et.alpha.nchat.ui.theme.rememberAnimationsEnabled
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Pairing: show my code, scan theirs.
 *
 * Scanning is what makes a contact *verified*. Keys also arrive over the radio
 * in ANNOUNCE packets, but those are trust-on-first-use — nothing ties them to a
 * person. A code read off a screen the user is holding does.
 *
 * Full-bleed: no cards, no panels, no bar under the top bar. Both halves of the
 * screen are something a second person is looking at across a table, and framing
 * either one in a surface would only shrink it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QrPairScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: QrPairViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()

    // The view model outlives this screen, and with it the last result: coming
    // back to pair with someone else showed the previous contact's words and no
    // camera. Saveable, so a rotation does not count as coming back.
    var isOpened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!isOpened) viewModel.reset()
        isOpened = true
    }

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.pair_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                },
                navigationIcon = {
                    // Glyph rather than a vector asset: material-icons is not in
                    // the Compose BOM here, matching ChatScreen.
                    IconButton(onClick = onBack) {
                        Text(
                            text = "←",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            // A glyph is not a label. Cleared and relabelled so a
                            // screen reader announces the button rather than
                            // reading out a punctuation character.
                            modifier = Modifier.clearAndSetSemantics {
                                contentDescription = "Back to peers"
                            },
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MyCode(uri = state.pairingUri, fingerprint = state.fingerprint, shortId = state.shortId)

            HorizontalDivider(modifier = Modifier.padding(vertical = 28.dp))

            Scanner(outcome = state.outcome, onScanned = viewModel::onScanned, onReset = viewModel::reset)

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun MyCode(uri: String, fingerprint: List<String>, shortId: String) {
    Text(
        text = stringResource(R.string.pair_my_code),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(top = 8.dp),
    )

    if (uri.isNotEmpty()) {
        // AccentBright on BgBase, per the design system, rather than the
        // conventional black on white. The background is the page colour, so the
        // code has no edge and the quiet zone is effectively the rest of the
        // screen — which is why `QR_MARGIN_MODULES` can stay at 1. Our scanner
        // decodes inverted codes; see `readQrText`.
        val bitmap = remember(uri) {
            qrBitmap(
                text = uri,
                sizePx = QR_SIZE_PX,
                moduleColor = AccentBright.toArgb(),
                backgroundColor = BgBase.toArgb(),
            )
        }
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = stringResource(R.string.pair_my_code_description),
            modifier = Modifier
                .padding(top = 20.dp)
                .background(BgBase)
                .fillMaxWidth(0.78f)
                .widthIn(max = 320.dp)
                .aspectRatio(1f),
            // The bitmap is one pixel per module and is drawn several times that
            // size. Default filtering smears the module edges into a grey mush
            // that a camera then has to guess at; None keeps them square.
            filterQuality = FilterQuality.None,
        )
    }

    Text(
        text = "You: ${shortId.take(SHORT_ID_CHARS)}",
        style = MonoSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 20.dp),
    )

    // Six words, large and spaced, for two people to read to each other out loud.
    FingerprintWords(
        words = fingerprint,
        modifier = Modifier.padding(top = 20.dp),
    )

    Text(
        text = stringResource(R.string.pair_fingerprint_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 16.dp),
    )
}

@Composable
private fun Scanner(
    outcome: ScanOutcome,
    onScanned: (String) -> Unit,
    onReset: () -> Unit,
) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.hasCamera()) }
    // After two refusals Android answers for the user without showing anything,
    // and the button below looked broken. It gives no rationale then; a prompt
    // that was merely dismissed looks the same, so asking again stays possible.
    var isBlocked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { allowed ->
        granted = allowed
        isBlocked = !allowed && context.findActivity()
            ?.let { ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.CAMERA) } == false
    }
    // Back from the settings page, where the camera can be allowed too.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { granted = context.hasCamera() }

    Text(
        text = stringResource(R.string.pair_scan_title),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )

    // Held so the result is still renderable while it fades out, by which point
    // `reset` has already cleared the outcome that produced it.
    var lastPaired by remember { mutableStateOf<ScanOutcome.Paired?>(null) }
    LaunchedEffect(outcome) { (outcome as? ScanOutcome.Paired)?.let { lastPaired = it } }

    // Keyed on "is there a result" rather than on the outcome itself, so the
    // scanner does not fade out and back in every time a wrong code is read —
    // the camera stays put and only the message under it changes.
    Crossfade(
        targetState = outcome is ScanOutcome.Paired,
        animationSpec = motionSpec(rememberAnimationsEnabled()),
        label = "scan outcome",
    ) { isPaired ->
        if (isPaired) {
            val paired = outcome as? ScanOutcome.Paired ?: lastPaired
            if (paired != null) PairedResult(paired, onReset)
        } else {
            // A Crossfade lays its content out in a Box, which would stack the
            // viewfinder and the message it explains on top of each other. The
            // Column restores the flow the enclosing screen had.
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (granted) {
                    CameraPreview(onScanned = onScanned)
                } else {
                    CameraRequest(
                        isBlocked = isBlocked,
                        onAllow = { launcher.launch(Manifest.permission.CAMERA) },
                        onOpenSettings = { context.openAppSettings() },
                    )
                }

                val message = when (outcome) {
                    ScanOutcome.Ourselves -> stringResource(R.string.pair_scanned_self)
                    ScanOutcome.NotAPairingCode -> stringResource(R.string.pair_scanned_unknown)
                    ScanOutcome.CodesDontMatch -> stringResource(R.string.pair_scanned_mismatch)
                    ScanOutcome.NotSaved -> stringResource(R.string.pair_scanned_not_saved)
                    else -> null
                }
                if (message != null) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                }
            }
        }
    }
}

/** Why the camera is needed, and every way there is to allow it. */
@Composable
internal fun CameraRequest(isBlocked: Boolean, onAllow: () -> Unit, onOpenSettings: () -> Unit) {
    Text(
        text = stringResource(if (isBlocked) R.string.pair_camera_blocked else R.string.pair_camera_rationale),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(vertical = 16.dp),
    )
    Button(
        onClick = if (isBlocked) onOpenSettings else onAllow,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = stringResource(if (isBlocked) R.string.permission_open_settings else R.string.pair_camera_grant),
            style = MaterialTheme.typography.labelLarge,
        )
    }
    if (isBlocked) {
        TextButton(onClick = onAllow) {
            Text(text = stringResource(R.string.pair_camera_grant), style = MaterialTheme.typography.labelLarge)
        }
    }
}

private fun Context.hasCamera(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

@Composable
private fun PairedResult(paired: ScanOutcome.Paired, onReset: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.pair_verified, paired.shortId.take(SHORT_ID_CHARS)),
            style = MonoSmall,
            // The one moment in the app where the accent means "this is settled",
            // so it is spent here rather than on chrome.
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
        )
        // Their fingerprint gets the same treatment as ours above: the comparison
        // is between two blocks of words, and it only works if they look alike.
        FingerprintWords(words = paired.fingerprint)
        Text(
            text = stringResource(R.string.pair_compare_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(
            onClick = onReset,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = stringResource(R.string.pair_scan_another),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

/**
 * The camera feed, with every frame offered to the QR decoder.
 *
 * `KEEP_ONLY_LATEST` because decoding is slower than the frame rate and a
 * backlog would make the scanner feel seconds behind what the camera is
 * pointing at. Frames that contain no code are the overwhelming majority and
 * cost one failed decode each.
 */
@Composable
internal fun CameraPreview(
    onScanned: (String) -> Unit,
    awaitProvider: suspend (Context) -> ProcessCameraProvider = ::awaitCameraProvider,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // The analyzer outlives any one composition of this lambda, so it reads the
    // latest callback rather than the one captured when the camera was bound.
    val currentOnScanned by rememberUpdatedState(onScanned)
    val executor = remember { Executors.newSingleThreadExecutor() }
    val previewView = remember { PreviewView(context) }
    val preview = remember { Preview.Builder().build() }
    val analysis = remember {
        ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
    }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var hasFailed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        try {
            // Awaited, not `get()`: the first call starts the camera service and can
            // take long enough on the main thread to drop frames or trip an ANR.
            val cameraProvider = awaitProvider(context)
            preview.surfaceProvider = previewView.surfaceProvider
            analysis.setAnalyzer(executor) { frame ->
                frame.use { f -> f.readQrText()?.let { currentOnScanned(it) } }
            }
            provider = cameraProvider
            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // No back camera, or the phone's camera service refuses to start. The
            // first closed the app from here and the second left an empty square.
            Log.w("QrPairScreen", "camera did not start: ${e::class.simpleName}")
            hasFailed = true
        }
    }

    // The lifecycle owner is the activity, which lives on after this screen is
    // left. Without this the camera stayed on (privacy dot lit, battery spent,
    // frames decoded) until the activity was destroyed, and each visit leaked a
    // decoder thread.
    DisposableEffect(Unit) {
        onDispose {
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            executor.shutdown()
        }
    }

    if (hasFailed) {
        CameraFailed()
        return
    }

    Box(
        modifier = Modifier
            .padding(top = 20.dp)
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(18.dp))
            // No shadow to lift the viewfinder off the page, so the hairline is
            // what says where the camera stops and the screen starts.
            .border(1.dp, Hairline, RoundedCornerShape(18.dp)),
    ) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
    }
}

/** Pairing still works the other way round, so the message says how. */
@Composable
internal fun CameraFailed() {
    Text(
        text = stringResource(R.string.pair_camera_failed),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(vertical = 16.dp),
    )
}

/** [ProcessCameraProvider.getInstance] without blocking the caller's thread. */
private suspend fun awaitCameraProvider(context: Context): ProcessCameraProvider =
    suspendCancellableCoroutine { continuation ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            { continuation.resumeWith(runCatching { future.get() }) },
            ContextCompat.getMainExecutor(context),
        )
    }

private const val QR_SIZE_PX = 512
private const val SHORT_ID_CHARS = 8

private val PREVIEW_WORDS =
    listOf("harbor", "cobalt", "ripple", "anthem", "juniper", "static")

/** The half of the screen the other person is looking at. Also a README screenshot; see `ReadmeScreenshots`. */
@PreviewAnnotation(showBackground = true, backgroundColor = 0xFF0E1A26)
@Composable
internal fun MyCodePreview() {
    NChatTheme {
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MyCode(
                uri = "nchat://pair?k=3QpVn8yZtLxWq2RfJ7dMcH5aB0eSgU4iYnO1kPzXvT6w",
                fingerprint = PREVIEW_WORDS,
                shortId = "1ac3f00d",
            )
        }
    }
}

@PreviewAnnotation(showBackground = true, backgroundColor = 0xFF0E1A26, name = "Paired")
@Composable
private fun PairedResultPreview() {
    NChatTheme {
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PairedResult(
                paired = ScanOutcome.Paired(shortId = "9e8b7a65", fingerprint = PREVIEW_WORDS),
                onReset = {},
            )
        }
    }
}
