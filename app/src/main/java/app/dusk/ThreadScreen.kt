package app.dusk

import android.content.ClipData
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

private enum class Show { READ, BEST, MEDIA }

@OptIn(FlowPreview::class)
@Composable
fun ThreadScreen(s: Screen.Thread) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val prefs by app.prefs.flow.collectAsState()

    // Only the parts shown here: the library also changes on every scroll, which must not redraw the thread.
    val saved by remember { app.library.flow.map { "${s.board}/${s.no}" in it.saved }.distinctUntilChanged() }.collectAsState(false)
    val downloaded by remember { app.library.flow.map { it.downloaded }.distinctUntilChanged().map { it.toHashSet() } }.collectAsState(emptySet<String>())

    val scope = rememberCoroutineScope()
    val save = rememberSaver()
    val key = "${s.board}/${s.no}"
    var conv by remember { mutableStateOf(app.open[key]) }
    var gone by remember { mutableStateOf(false) }
    var offline by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var show by rememberSaveable { mutableStateOf(if (s.media) Show.MEDIA else Show.READ) }
    val list = rememberLazyListState()
    val reveal = remember { Reveal() }
    LaunchedEffect(show) { reveal.shown = true }

    // Where the reader left off last time, fixed for as long as this screen is open.
    val before = rememberSaveable { app.library.value.visit(key)?.lastRead ?: 0L }

    var placed by rememberSaveable { mutableStateOf(false) }
    var peek by remember { mutableStateOf<List<Long>>(emptyList()) }
    var menu by remember { mutableStateOf<Reply?>(null) }

    suspend fun accept(posts: List<Post>) {
        val c = withContext(Dispatchers.Default) { converse(s.board, posts, prefs.mutedWords) }
        app.open.put(key, c)
        conv = c

        app.library.update { l ->
            val old = l.visit(key) ?: Visit(s.board, s.no, c.title, c.media.firstOrNull()?.thumb)
            l.put(old.copy(title = c.title, at = System.currentTimeMillis(), latest = posts.size - 1, replies = posts.size - 1))
        }
    }

    suspend fun load(user: Boolean) {
        if (user) refreshing = true

        try {
            val r = app.api.thread(s.board, s.no)
            accept(r.data); gone = r.gone; offline = r.offline; error = null
            if (key in app.library.value.saved) app.api.keep(s.board, s.no, true)
        } catch (e: java.io.IOException) { error = e.message ?: "Couldn't load this thread" }
        finally { refreshing = false }

        if (gone) app.library.update { l -> l.visit(key)?.let { l.put(it.copy(gone = true), toTop = false) } ?: l }
    }

    val owner = LocalLifecycleOwner.current

    LaunchedEffect(prefs.mutedWords) {
        if (conv == null) app.api.cachedThread(s.board, s.no)?.let { accept(it) }

        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { load(false); if (gone) break; delay(30_000) }
        }
    }

    suspend fun goTo(no: Long) {
        val i = conv?.replies?.indexOfFirst { it.no == no } ?: -1
        if (i >= 0) { show = Show.READ; list.scrollToItem(i) }
    }

    val c = conv

    LaunchedEffect(c != null) {
        if (c != null && !placed) {
            placed = true
            if (!s.media) goTo(if (s.post != 0L) s.post else app.library.value.visit(key)?.position ?: 0)
        }
    }

    LaunchedEffect(nav.jump, c != null) { nav.jump?.takeIf { it.first == key && c != null }?.let { nav.jump = null; goTo(it.second) } }

    fun bookmark() {
        val now = conv ?: return
        if (!placed || show != Show.READ) return
        val seen = list.layoutInfo.visibleItemsInfo.mapNotNull { now.replies.getOrNull(it.index) }
        if (seen.isEmpty()) return

        app.library.update { l ->
            val v = l.visit(key) ?: return@update l
            val last = maxOf(v.lastRead, seen.last().no)
            l.put(v.copy(position = seen.first().no, lastRead = last), toTop = false)
        }
    }

    LaunchedEffect(Unit) { snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index to list.firstVisibleItemIndex }.sample(700).collect { bookmark() } }
    DisposableEffect(Unit) { onDispose { bookmark() } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(c?.title ?: s.title, fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)

                        Text(when {
                            gone -> "Deleted online. This is your copy."
                            offline -> "Offline, showing your copy"
                            c != null -> "/${s.board}/  ·  ${c.replies.size - 1} replies"
                            else -> "/${s.board}/"
                        }, color = if (gone || offline) T.yellow else T.board(s.board), fontSize = 12.sp, lineHeight = 16.sp)
                    }
                },
                navigationIcon = { IconButton(nav::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                actions = {
                    IconButton({ app.keepThread(s.board, s.no, c?.title ?: s.title, c?.media?.firstOrNull()?.thumb, (c?.replies?.size ?: 1) - 1) }) {
                        Icon(if (saved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder, if (saved) "Remove from library" else "Keep in library", tint = if (saved) T.yellow else T.fg)
                    }

                    var more by remember { mutableStateOf(false) }
                    val url = "https://boards.4chan.org/${s.board}/thread/${s.no}"
                    IconButton({ more = true }) { Icon(Icons.Rounded.MoreVert, "More") }

                    DropdownMenu(more, { more = false }) {
                        DropdownMenuItem({ Text("Download all media") }, { more = false; save(c?.media.orEmpty()) }, enabled = !c?.media.isNullOrEmpty())
                        DropdownMenuItem({ Text("Share link") }, { more = false; ctx.shareText(url) })
                        DropdownMenuItem({ Text("Open in browser") }, { more = false; ctx.openWeb(url) })
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(scrolledContainerColor = MaterialTheme.colorScheme.surface),
            )
        },
        floatingActionButton = {
            if (c != null) reveal.Show { Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val fresh = c.replies.indexOfFirst { before > 0 && it.no > before }
                val atEnd by remember { derivedStateOf { !list.canScrollForward } }

                if (show == Show.READ && !atEnd) SmallFloatingActionButton({
                    scope.launch { list.scrollToItem(if (fresh > list.firstVisibleItemIndex) fresh else c.replies.lastIndex) }
                }, containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = T.fg) {
                    Icon(Icons.Rounded.KeyboardDoubleArrowDown, if (fresh > 0) "Jump to new replies" else "Jump to the end")
                }

                if (c.media.isNotEmpty()) ExtendedFloatingActionButton({ Text("Watch ${c.media.size}", fontWeight = FontWeight.SemiBold) }, { Icon(Icons.Rounded.PlayArrow, "Watch ${c.media.size}") }, {
                    // Start from the picture nearest to what is being read.
                    val here = c.replies.getOrNull(list.firstVisibleItemIndex)?.no ?: 0
                    val at = if (show == Show.READ) c.media.indexOfFirst { it.post >= here }.coerceAtLeast(0) else 0
                    nav.reel = Reel(app, c.media, start = at)
                }, expanded = show == Show.MEDIA, containerColor = T.orange, contentColor = Color(0xFF1D1F21))
            } }
        },
    ) { pad ->
        Column(Modifier.padding(pad).then(reveal.modifier)) {
            if (c == null) {
                if (error != null) Empty(if (error == GoneException().message) "This thread is gone" else "Couldn't load this thread",
                    if (error == GoneException().message) "It was deleted before you could read it." else error!!, "Try again") { error = null; scope.launch { load(true) } }
                else Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }

                return@Column
            }

            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(12.dp, 0.dp, 12.dp, 8.dp)) {
                listOf(Show.READ to "Read", Show.BEST to "Best replies", Show.MEDIA to "Media ${c.media.size}").forEachIndexed { i, (v, l) ->
                    SegmentedButton(show == v, { show = v }, SegmentedButtonDefaults.itemShape(i, 3), icon = {}) { Text(l, maxLines = 1) }
                }
            }

            val bottom = PaddingValues(bottom = 150.dp)
            fun view(m: Media) { nav.reel = Reel(app, c.media, start = c.media.indexOfFirst { it.key == m.key }.coerceAtLeast(0)) }

            PullToRefreshBox(refreshing, { scope.launch { load(true) } }, Modifier.fillMaxSize()) {
                when (show) {
                    Show.READ -> LazyColumn(state = list, contentPadding = bottom) {
                        items(c.replies.size, key = { c.replies[it].no }, contentType = { if (it == 0) 0 else 1 }) { i ->
                            val r = c.replies[i]
                            if (before > 0 && r.no > before && c.replies[i - 1].no <= before) NewLine(c.replies.size - i)
                            PostView(c, r, ::view, { menu = r }) { peek = listOf(it) }
                            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.surfaceContainer)
                        }
                    }
                    Show.BEST -> if (c.best.isEmpty()) Empty("No standouts yet", "Replies that several people answered will collect here.")
                        else LazyColumn(contentPadding = bottom) {
                            items(c.best, key = { it.no }) { r ->
                                PostView(c, r, ::view, { menu = r }) { peek = listOf(it) }
                                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.surfaceContainer)
                            }
                        }
                    Show.MEDIA -> Gallery(c, prefs.columns, downloaded, bottom, save)
                }
            }
        }
    }

    if (peek.isNotEmpty() && c != null) Sheet({ peek = emptyList() }) {
        val r = c.byNo[peek.last()]

        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (peek.size > 1) IconButton({ peek = peek.dropLast(1) }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Previous post") }
                    Spacer(Modifier.weight(1f))
                    TextButton({ val to = peek.last(); peek = emptyList(); scope.launch { goTo(to) } }) { Text("Show in thread") }
                }
            }

            if (r != null) {
                item { PostView(c, r, { m -> peek = emptyList(); nav.reel = Reel(app, c.media, start = c.media.indexOfFirst { it.key == m.key }.coerceAtLeast(0)) }, {}) { peek = peek + it } }

                if (r.answeredBy.isNotEmpty()) item {
                    Text(if (r.answeredBy.size == 1) "1 reply" else "${r.answeredBy.size} replies", Modifier.padding(16.dp, 12.dp, 16.dp, 0.dp), color = T.orange, fontWeight = FontWeight.SemiBold)
                }

                items(r.answeredBy.mapNotNull { c.byNo[it] }, key = { it.no }) { a ->
                    PostView(c, a, { m -> peek = emptyList(); nav.reel = Reel(app, c.media, start = c.media.indexOfFirst { it.key == m.key }.coerceAtLeast(0)) }, {}, skip = r.no) { peek = peek + it }
                }
            }
        }
    }

    menu?.let { r ->
        Sheet({ menu = null }) {
            Column(Modifier.padding(horizontal = 12.dp).padding(bottom = 24.dp)) {
                Action(Icons.Rounded.ContentCopy, "Copy text", T.blue) {
                    ctx.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("post", r.body.joinToString("") { it.text }))
                    menu = null
                }

                r.media?.let { m -> Action(Icons.Rounded.Download, "Download ${if (m.isVideo) "video" else "picture"}, ${fileSize(m.size)}", T.green) { save(listOf(m)); if (!Downloads.needsFolder(prefs)) menu = null } }
                Action(Icons.Rounded.Share, "Share link", T.purple) { menu = null; ctx.shareText("https://boards.4chan.org/${s.board}/thread/${s.no}#p${r.no}") }
            }
        }
    }
}

@Composable
private fun NewLine(n: Int) = Row(Modifier.padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
    HorizontalDivider(Modifier.weight(1f), color = T.orange)
    Text("  $n new  ", color = T.orange, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    HorizontalDivider(Modifier.weight(1f), color = T.orange)
}

/** Posts are numbered by their place in the thread instead of the site's nine-digit ids. */
private fun Conversation.label(no: Long) = byNo[no]?.let { if (it.index == 0) "the start" else "#${it.index}" } ?: "a removed post"

@Composable
private fun PostView(c: Conversation, r: Reply, onMedia: (Media) -> Unit, onLong: () -> Unit, skip: Long = 0, onPeek: (Long) -> Unit) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val op = r.index == 0
    var revealed by remember(r.no) { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().combinedClickable(interactionSource = null, indication = null, onLongClickLabel = "More",
        onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onLong() }) {}.padding(16.dp, 12.dp)) {
        if (op && r.post.sub.isNotBlank()) Text(Comment.plain(r.post.sub), Modifier.padding(bottom = 8.dp), fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold)

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (op) "Start" else "#${r.index}", color = if (op) T.orange else T.dim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            val who = Comment.plain(r.post.name).takeIf { it.isNotBlank() && it != "Anonymous" }

            Text(listOfNotNull(who, r.post.trip.ifEmpty { null }, r.post.capcode.ifEmpty { null }, ago(r.post.time)).joinToString("  ·  ", "  ·  "),
                Modifier.weight(1f), color = T.dim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)

            val n = r.answeredBy.size
            if (n > 0) Tag(if (n == 1) "1 reply" else "$n replies", if (n >= 4) T.orange else T.blue, Modifier.clip(RoundedCornerShape(6.dp)).clickable { onPeek(r.no) }.padding(vertical = 4.dp))
        }

        r.answers.filter { it != skip }.let { answers ->
            answers.take(3).forEach { q ->
                val target = c.byNo[q]

                Row(Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = .55f))
                    .clickable { onPeek(q) }.height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(if (target?.index == 0) T.orange else T.purple))

                    Text(buildAnnotatedString {
                        withStyle(SpanStyle(color = if (target?.index == 0) T.orange else T.purple, fontWeight = FontWeight.SemiBold)) { append(c.label(q)) }
                        append("  " + target?.preview.orEmpty())
                    }, Modifier.padding(10.dp, 7.dp), color = T.dim, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }

            if (answers.size > 3) Text("and ${answers.size - 3} more", Modifier.padding(top = 4.dp), color = T.dim, fontSize = 13.sp)
        }

        r.media?.let { m ->
            val ratio = (m.w.toFloat() / m.h.coerceAtLeast(1)).coerceIn(.5f, 2.2f)

            // Cap the width so the height never exceeds the limit. Limiting the height directly lets the picture spill over its neighbours.
            val box = Modifier.padding(top = 10.dp).widthIn(max = ((if (op) 340 else 170) * ratio).dp).fillMaxWidth().aspectRatio(ratio)

            Box(box.clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "View") { onMedia(m) }) {
                Thumb(m, Modifier.fillMaxSize())
                val prefs = app.prefs.value

                if (op && !m.isVideo && !m.spoiler && !prefs.blurThumbs && !(prefs.wifiOnlyFull && app.metered.collectAsState().value))
                    AsyncImage(m.url, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            }
        }

        if (r.body.isNotEmpty()) {
            val text = remember(r, c, revealed) {
                styled(r.body, revealed, c::label, { revealed = !revealed }, onPeek, { nav.go(it) }, { ctx.openWeb(it) })
            }

            Text(text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

private fun styled(
    segs: List<Seg>, revealed: Boolean, label: (Long) -> String, reveal: () -> Unit,
    peek: (Long) -> Unit, open: (Screen) -> Unit, web: (String) -> Unit,
) = buildAnnotatedString {
    fun link(text: String, color: Color, line: Boolean = false, bg: Color = Color.Unspecified, act: () -> Unit) = withLink(
        LinkAnnotation.Clickable(text, TextLinkStyles(SpanStyle(color = color, background = bg, textDecoration = if (line) TextDecoration.Underline else null))) { act() }
    ) { append(text) }

    for (s in segs) when (s.kind) {
        Kind.TEXT -> append(s.text)
        Kind.GREEN -> withStyle(SpanStyle(color = T.green)) { append(s.text) }
        Kind.BOLD -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(s.text) }
        Kind.CODE -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = T.aqua, fontSize = 14.sp)) { append(s.text) }
        Kind.DEAD -> withStyle(SpanStyle(color = T.dim, textDecoration = TextDecoration.LineThrough)) { append(s.text) }
        Kind.SPOILER -> link(s.text, if (revealed) T.yellow else Color(0xFF50555B), bg = if (revealed) Color.Unspecified else Color(0xFF50555B), act = reveal)
        Kind.LINK -> link(s.text, T.blue, true) { web(s.target) }
        Kind.QUOTE -> { val no = s.target.toLongOrNull() ?: 0; link("↱ ${label(no)}", T.purple) { peek(no) } }
        Kind.CROSS -> {
            val (b, t, p) = s.target.split('/')
            link("↗ thread in /$b/", T.board(b)) { open(Screen.Thread(b, t.toLong(), "Thread $t", post = if (p == t) 0 else p.toLong())) }
        }
    }
}

@Composable
private fun Gallery(c: Conversation, columns: Int, have: Set<String>, pad: PaddingValues, save: (List<Media>) -> Unit) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val haptic = LocalHapticFeedback.current
    var kind by rememberSaveable { mutableIntStateOf(0) }
    var picked by remember { mutableStateOf<Set<String>>(emptySet()) }
    androidx.activity.compose.BackHandler(picked.isNotEmpty() && nav.reel == null) { picked = emptySet() }
    val items = remember(c, kind) { c.media.filter { kind == 0 || it.isVideo == (kind == 2) } }
    if (c.media.isEmpty()) { Empty("No media", "Nobody has posted pictures or videos here yet."); return }

    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(52.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            if (picked.isEmpty()) {
                val videos = c.media.count { it.isVideo }
                if (videos in 1 until c.media.size) listOf("All", "Pictures", "Videos").forEachIndexed { i, l -> FilterChip(kind == i, { kind = i }, { Text(l) }) }
                Spacer(Modifier.weight(1f))
                TextButton({ save(items) }) { Text("Save all") }
            } else {
                IconButton({ picked = emptySet() }) { Icon(Icons.Rounded.Close, "Cancel selection") }
                Text("${picked.size} selected", Modifier.weight(1f))
                Button({ save(items.filter { it.key in picked }); picked = emptySet() }) { Text("Save") }
            }
        }

        LazyVerticalGrid(GridCells.Fixed(columns), contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, pad.calculateBottomPadding()),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items.size, key = { items[it].key }) { i ->
                val m = items[i]
                val on = m.key in picked
                fun toggle() { picked = if (on) picked - m.key else picked + m.key }

                Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp))
                    .combinedClickable(onLongClickLabel = "Select", onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); toggle() }) {
                        if (picked.isNotEmpty()) toggle() else nav.reel = Reel(app, items, start = i)
                    }) {
                    Thumb(m, Modifier.fillMaxSize().padding(if (on) 10.dp else 0.dp), saved = m.key in have)
                    if (on) Box(Modifier.fillMaxSize().border(3.dp, T.orange, RoundedCornerShape(10.dp)))
                }
            }
        }
    }
}
