package app.dusk

import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Swipe sideways to browse, down to close, up to save. Tap hides the controls.
 * Play turns it into a slideshow: pictures stay for a few seconds, videos until they end.
 */
@OptIn(UnstableApi::class)
@Composable
fun Viewer(reel: Reel, close: () -> Unit) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val prefs by app.prefs.flow.collectAsState()
    val library by app.library.flow.collectAsState()
    val items by reel.items.collectAsState()
    val busy by reel.busy.collectAsState()
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val save = rememberSaver()
    BackHandler(onBack = close)
    val activity = LocalActivity.current
    val view = LocalView.current

    DisposableEffect(Unit) {
        val bars = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        onDispose { bars?.show(WindowInsetsCompat.Type.systemBars()); view.keepScreenOn = false }
    }

    if (items.isEmpty()) {
        LaunchedEffect(Unit) { reel.loadMore() }

        Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTapGestures { } }, Alignment.Center) {
            if (busy) Column(horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator(); Text("Finding things to watch", Modifier.padding(16.dp), color = T.dim) }
            else Empty("Nothing to watch", "No pictures or videos could be loaded.", "Close", close)
        }

        return
    }

    val pager = rememberPagerState(reel.start.coerceIn(items.indices)) { items.size }
    val current = items[pager.settledPage.coerceIn(items.indices)]
    var chrome by rememberSaveable { mutableStateOf(true) }
    var auto by rememberSaveable { mutableStateOf(reel.isEndless) }
    var muted by rememberSaveable { mutableStateOf(prefs.muted) }
    var allowed by remember { mutableStateOf<Set<String>>(emptySet()) }
    var queued by remember { mutableStateOf<Set<String>>(emptySet()) }
    var zoomed by remember { mutableStateOf(false) }
    var caption by remember { mutableStateOf(false) }
    val metered by app.metered.collectAsState()
    val limited = prefs.wifiOnlyFull && metered && !nav.allowAll
    fun full(m: Media) = !limited || m.key in allowed

    fun keep(m: Media) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        queued = queued + m.key
        save(listOf(m))
    }

    // One player for the whole viewer, handed from page to page.
    val player = remember {
        ExoPlayer.Builder(app, androidx.media3.exoplayer.DefaultRenderersFactory(app).setEnableDecoderFallback(true)).setMediaSourceFactory(DefaultMediaSourceFactory(app.video)).build().apply { playWhenReady = true }
    }

    var shown by remember { mutableStateOf<String?>(null) }
    var drawn by remember { mutableStateOf<String?>(null) }
    var ended by remember { mutableIntStateOf(0) }
    var broken by remember { mutableStateOf<String?>(null) }
    var dropped by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(true) }

    DisposableEffect(Unit) {
        var retried: String? = null

        val l = object : Player.Listener {
            override fun onRenderedFirstFrame() { drawn = player.currentMediaItem?.mediaId }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) ended++ }

            override fun onPlayerError(e: PlaybackException) {
                val id = player.currentMediaItem?.mediaId

                // Decoders hiccup, so try once more before giving up on a file.
                if (retried != id) { retried = id; player.prepare() } else {
                    dropped = e.errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                    broken = id
                }
            }

            override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) { playing = ready }
        }

        player.addListener(l)
        onDispose { player.removeListener(l); player.release() }
    }

    var resume by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { resume = player.playWhenReady; player.pause() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { if (resume) player.play() }

    LaunchedEffect(muted) {
        player.volume = if (muted) 0f else 1f

        // Only take over the phone's audio when there is something to hear, so music keeps playing otherwise.
        player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), !muted)
    }

    LaunchedEffect(auto) { player.repeatMode = if (auto) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE }
    val loadable = full(current)
    LaunchedEffect(current.key) { if (current.isVideo) zoomed = false }

    LaunchedEffect(current.key, loadable) {
        broken = null; drawn = null

        if (current.isVideo && loadable) {
            player.setMediaItem(MediaItem.Builder().setMediaId(current.key).setUri(current.url).build())
            player.prepare(); player.play()
        } else { player.stop(); player.clearMediaItems() }
    }

    val atEdge = pager.settledPage >= items.size - 6
    LaunchedEffect(atEdge, items.size) { if (atEdge) reel.loadMore() }
    val ctx = LocalContext.current

    // Get the next few ready before they are needed.
    LaunchedEffect(pager.settledPage, items.size, limited) {
        if (limited) return@LaunchedEffect
        delay(250)
        for (m in items.drop(pager.settledPage + 1).take(6)) SingletonImageLoader.get(ctx).enqueue(ImageRequest.Builder(ctx).data(m.thumb).build())

        // What is on screen gets the connection first. Moving on cancels the rest, so nothing piles up.
        snapshotFlow { shown == current.key || drawn == current.key }.first { it }

        for ((i, m) in items.drop(pager.settledPage + 1).take(3).withIndex()) {
            // The next page is already loading its own picture.
            if (!m.isVideo) { if (i > 0) SingletonImageLoader.get(ctx).execute(ImageRequest.Builder(ctx).data(m.url).memoryCachePolicy(coil3.request.CachePolicy.DISABLED).build()) }
            else withContext(Dispatchers.IO) {
                runCatching { runInterruptible { CacheWriter(app.video.createDataSource(), DataSpec.Builder().setUri(m.url).setLength(minOf(m.size, 1_500_000)).build(), null, null).cache() } }
            }
        }
    }

    val time = remember { Animatable(0f) }

    suspend fun advance() {
        val next = pager.settledPage + 1
        if (next >= items.size && reel.busy.value) withTimeoutOrNull(15_000) { reel.busy.first { !it } }

        if (next < reel.items.value.size) {
            snapshotFlow { pager.pageCount }.first { it > next }
            pager.animateScrollToPage(next, animationSpec = tween(350))
        } else auto = false
    }

    LaunchedEffect(auto, current.key, loadable) {
        time.snapTo(0f)
        if (!auto) return@LaunchedEffect

        if (current.isVideo && loadable) {
            val start = ended
            snapshotFlow { ended != start || broken == current.key }.first { it }
        } else {
            // The clock starts once the picture is really on screen, however slow the connection.
            if (loadable) withTimeoutOrNull(20_000) { snapshotFlow { shown }.first { it == current.key } }

            time.animateTo(1f, tween(prefs.slideSeconds * 1000, easing = LinearEasing))
            snapshotFlow { zoomed }.first { !it } // someone is looking closely, wait
        }

        // Outlives this effect, which restarts as soon as the page changes.
        scope.launch { advance() }
    }

    var drag by remember { mutableFloatStateOf(0f) }
    var settling by remember { mutableStateOf<Job?>(null) }
    val limit = with(LocalDensity.current) { 110.dp.toPx() }
    var armed by remember { mutableIntStateOf(0) }

    val dragState = rememberDraggableState { d ->
        settling?.cancel()
        drag += d * if (drag + d < 0) .6f else 1f
        val now = if (drag > limit) 1 else if (drag < -limit) -1 else 0
        if (now != armed) { armed = now; if (now != 0) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    }

    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = (1f - (drag / (limit * 5))).coerceIn(.3f, 1f)))) {
        HorizontalPager(
            pager, key = { items[it].key }, beyondViewportPageCount = 1, pageSpacing = 16.dp,
            modifier = Modifier.fillMaxSize()
                .draggable(dragState, Orientation.Vertical, enabled = !zoomed, onDragStopped = {
                    val end = drag; armed = 0

                    if (end > limit) close() else {
                        if (end < -limit) keep(current)
                        settling = scope.launch { animate(end, 0f) { v, _ -> drag = v } }
                    }
                })
                .graphicsLayer { translationY = drag; val s = 1f - (abs(drag) / (limit * 14)).coerceAtMost(.15f); scaleX = s; scaleY = s },
        ) { page ->
            val m = items[page]
            val here = page == pager.settledPage

            Box(Modifier.fillMaxSize(), Alignment.Center) {
                when {
                    !full(m) -> {
                        AsyncImage(m.thumb, m.filename, Modifier.fillMaxSize().clickable(null, null) { chrome = !chrome }, contentScale = ContentScale.Fit)

                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Button({ allowed = allowed + m.key }) { Text("Load full size, ${fileSize(m.size)}") }
                            TextButton({ nav.allowAll = true }, colors = ButtonDefaults.textButtonColors(containerColor = Color(0x99000000))) { Text("Load everything this time") }
                        }
                    }
                    m.isVideo -> VideoPage(m, player, here, here && drawn == m.key, here && broken == m.key,
                        retry = if (dropped) ({ broken = null; player.prepare(); player.play() }) else null) { chrome = !chrome }
                    else -> PicturePage(m, here, { zoomed = it }, {
                        // Already paid for, so it stays sharp if the phone moves to mobile data.
                        allowed = allowed + m.key

                        if (it) shown = m.key
                    }, { chrome = !chrome }) { keep(m) }
                }
            }
        }

        // What letting go right now would do.
        if (abs(drag) > limit / 2) Tag(
            if (drag > 0) (if (armed == 1) "Release to close" else "Close") else if (armed == -1) "Release to save" else "Save",
            if (armed == -1) T.green else Color.White,
            Modifier.align(if (drag > 0) Alignment.TopCenter else Alignment.BottomCenter).padding(48.dp),
        )

        if (auto && !current.isVideo) LinearProgressIndicator({ time.value }, Modifier.align(Alignment.TopCenter).fillMaxWidth().height(2.dp), color = T.orange, trackColor = Color.Transparent, drawStopIndicator = {})

        AnimatedVisibility(chrome && drag == 0f, Modifier.align(Alignment.TopCenter), fadeIn(), fadeOut()) {
            Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent))).windowInsetsPadding(WindowInsets.displayCutout).padding(4.dp, 8.dp, 16.dp, 24.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(close) { Icon(Icons.Rounded.Close, "Close", tint = Color.White) }

                Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(current.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text("/${current.board}/  ·  ${current.w} × ${current.h}  ·  ${fileSize(current.size)}", color = Color(0xFFBBBBBB), fontSize = 12.sp, maxLines = 1)
                }

                Text(if (reel.isEndless) "${pager.settledPage + 1}" else "${pager.settledPage + 1} / ${items.size}", color = Color.White, fontSize = 14.sp)
            }
        }

        AnimatedVisibility(chrome && drag == 0f, Modifier.align(Alignment.BottomCenter), fadeIn(), fadeOut()) {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000)))).padding(12.dp, 40.dp, 12.dp, 20.dp)) {
                if (current.caption.isNotBlank()) Text(current.caption, Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { caption = !caption }
                    .heightIn(max = if (caption) 300.dp else 60.dp).then(if (caption) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(6.dp),
                    color = Color(0xFFE0E0E0), fontSize = 14.sp, lineHeight = 19.sp, maxLines = if (caption) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)

                if (current.isVideo && loadable) Scrubber(player, playing)

                Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                    Control(Icons.AutoMirrored.Rounded.Chat, "Read") { nav.go(Screen.Thread(current.board, current.thread, current.title, post = current.post)) }
                    Control(if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, if (muted) "Muted" else "Sound") { muted = !muted }

                    FilledIconButton({ auto = !auto; if (auto) chrome = false }, Modifier.size(60.dp), colors = IconButtonDefaults.filledIconButtonColors(T.orange, Color(0xFF1D1F21))) {
                        Icon(if (auto) Icons.Rounded.Pause else Icons.Rounded.Slideshow, if (auto) "Stop slideshow" else "Start slideshow", Modifier.size(30.dp))
                    }

                    val have = current.key in library.downloaded

                    if (have) Control(Icons.Rounded.CheckCircle, "Saved", T.green) { keep(current) }
                    else if (current.key in queued) Control(Icons.Rounded.Downloading, "Saving", T.yellow) { keep(current) }
                    else Control(Icons.Rounded.Download, "Save") { keep(current) }

                    if (reel.isEndless) Control(Icons.Rounded.SkipNext, "Next thread") {
                        scope.launch {
                            fun next() = reel.items.value.withIndex().firstOrNull { it.index > pager.settledPage && it.value.thread != current.thread }?.index
                            if (next() == null) { reel.loadMore(); withTimeoutOrNull(12_000) { reel.busy.first { !it } } }
                            next()?.let { n -> snapshotFlow { pager.pageCount }.first { it > n }; pager.scrollToPage(n) }
                        }
                    } else { val c = LocalContext.current; Control(Icons.Rounded.Share, "Share") { c.shareText(current.url) } }
                }
            }
        }
    }
}

@Composable
private fun Control(icon: ImageVector, label: String, tint: Color = Color.White, onClick: () -> Unit) = Column(
    Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).widthIn(min = 60.dp).padding(6.dp, 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
) { Icon(icon, null, tint = tint); Text(label, color = tint, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1) }

/** The preview, then the full picture on top. Failed downloads are retried, and never fail silently. */
@Composable
private fun PicturePage(m: Media, here: Boolean, onZoom: (Boolean) -> Unit, onShown: (Boolean) -> Unit, onTap: () -> Unit, onHold: () -> Unit) {
    val ctx = LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    var tries by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    fun again() { failed = false; attempt++ }

    LaunchedEffect(failed, here) {
        if (failed && here && tries < 2) { delay(1_500L * (tries + 1)); tries++; again() }
    }

    key(attempt) {
        val state = rememberZoomableImageState()
        val ready = state.isImageDisplayed

        if (here) { val z = (state.zoomableState.zoomFraction ?: 0f) > .05f; LaunchedEffect(z) { onZoom(z) } }
        else LaunchedEffect(Unit) { state.zoomableState.resetZoom(snap()) }

        LaunchedEffect(ready, here) { if (ready) onShown(here) }

        // Keep the preview behind until the sharp picture has fully faded in.
        var cover by remember { mutableStateOf(true) }
        LaunchedEffect(ready) { if (ready) { delay(600); cover = false } else cover = true }
        if (cover) AsyncImage(m.thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)

        val request = remember { ImageRequest.Builder(ctx).data(m.url).listener(onError = { _, _ -> failed = true }).build() }
        ZoomableAsyncImage(request, Comment.plain(m.filename), state = state, modifier = Modifier.fillMaxSize(), onClick = { onTap() }, onLongClick = { onHold() })

        // Quick loads should not flash a spinner.
        var slow by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { delay(500); slow = true }

        if (here && !ready) {
            if (failed && tries >= 2) Button({ tries = 0; again() }) { Text("Couldn't load the full picture. Try again") }
            else if (slow) CircularProgressIndicator(color = Color.White)
        }
    }
}

/** Tap for controls, double-tap a side to skip five seconds, hold for double speed. */
@Composable
private fun VideoPage(m: Media, player: ExoPlayer, here: Boolean, drawn: Boolean, broken: Boolean, retry: (() -> Unit)?, onTap: () -> Unit) {
    val ctx = LocalContext.current
    var fast by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().pointerInput(here) {
        if (!here) return@pointerInput

        detectTapGestures(
            onTap = { onTap() },
            onDoubleTap = { p -> player.seekTo((player.currentPosition + if (p.x < size.width / 2) -5000 else 5000).coerceAtLeast(0)) },
            onLongPress = { fast = true; player.setPlaybackSpeed(2f) },
            onPress = { try { awaitRelease() } catch (_: GestureCancellationException) {} finally { if (fast) { fast = false; player.setPlaybackSpeed(1f) } } },
        )
    }, Alignment.Center) {
        if (here && !broken) AndroidView({ c -> TextureView(c).also { player.setVideoTextureView(it) } }, Modifier.aspectRatio(m.w.coerceAtLeast(1) / m.h.coerceAtLeast(1).toFloat()),
            onRelease = { player.clearVideoTextureView(it) })

        if (!drawn) AsyncImage(m.thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        if (here && !drawn && !broken) CircularProgressIndicator(color = Color.White)

        if (broken && retry != null) Button(retry) { Text("Couldn't load this video. Try again") }
        else if (broken) Button({ ctx.openWeb(m.url) }) { Text("Can't play this here. Open in browser") }

        if (fast) Tag("2× speed", Color.White, Modifier.align(Alignment.TopCenter).padding(80.dp))
    }
}

@Composable
private fun Scrubber(player: ExoPlayer, playing: Boolean) {
    var pos by remember { mutableLongStateOf(0) }
    var len by remember { mutableLongStateOf(0) }
    var held by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(Unit) { while (true) { pos = player.currentPosition; len = player.duration.coerceAtLeast(0); delay(200) } }
    fun clock(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton({ if (playing) player.pause() else player.play() }) { Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play", tint = Color.White) }

        Slider(held ?: if (len > 0) (pos / len.toFloat()).coerceIn(0f, 1f) else 0f, { held = it; player.seekTo((it * len).toLong()) }, Modifier.weight(1f).height(36.dp), onValueChangeFinished = { held = null },
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = T.orange, inactiveTrackColor = Color(0x55FFFFFF)))

        Text("${clock(pos)} / ${clock(len)}", Modifier.padding(start = 10.dp), color = Color.White, fontSize = 12.sp)
    }
}
