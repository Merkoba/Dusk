package app.dusk

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun HomeScreen() {
    val app = LocalApp.current
    val nav = LocalNav.current
    val follow = app.prefs.flow.collectAsState().value.boards
    var tab by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(follow) { if (follow.isNotEmpty()) app.feed.refreshIfStale() }
    val holder = rememberSaveableStateHolder()
    androidx.activity.compose.BackHandler(tab != 0 && nav.reel == null) { tab = 0 }

    Scaffold(bottomBar = {
        NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            listOf("Browse" to Icons.Rounded.Explore, "Library" to Icons.Rounded.Bookmarks, "Settings" to Icons.Rounded.Tune).forEachIndexed { i, (l, icon) ->
                NavigationBarItem(tab == i, { tab = i }, { Icon(icon, null) }, label = { Text(l) })
            }
        }
    }) { pad ->
        Box(Modifier.padding(pad)) {
            holder.SaveableStateProvider(tab) { when (tab) { 0 -> if (follow.isEmpty()) Welcome() else Browse(app.feed); 1 -> LibraryTab(); else -> SettingsTab() } }
        }
    }
}

/** A board opened just for a look. It never joins the main feed unless you add it. */
@Composable
fun VisitScreen(board: String) {
    val app = LocalApp.current
    val feed = remember(board) { app.visit(board) }
    LaunchedEffect(feed) { feed.refreshIfStale() }
    Scaffold { pad -> Box(Modifier.padding(pad)) { Browse(feed, board) } }
}

@Composable
private fun Welcome() = Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center) {
    val nav = LocalNav.current
    Text("Dusk", fontSize = 44.sp, fontWeight = FontWeight.Bold, color = T.orange)
    Spacer(Modifier.height(12.dp))
    Text("Pick the boards you like. Dusk blends them into one feed you can read, or just sit back and watch.", fontSize = 18.sp, lineHeight = 27.sp)
    Spacer(Modifier.height(28.dp))
    Button({ nav.go(Screen.Boards) }, Modifier.fillMaxWidth().height(52.dp)) { Text("Choose boards") }
    TextButton({ nav.go(Screen.Pick) }, Modifier.fillMaxWidth().padding(top = 8.dp).height(52.dp)) { Text("Just visit one") }
}

@Composable
private fun Browse(feed: Feed, visiting: String? = null) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val prefs by app.prefs.flow.collectAsState()
    val library by app.library.flow.collectAsState()
    val follow = remember(visiting, prefs.boards) { visiting?.let { listOf(it) } ?: prefs.boards }
    val latest by feed.boards.collectAsState()
    val shown by feed.shown.collectAsState()
    val asked by feed.asked.collectAsState()
    val loading by feed.loading.collectAsState()
    val error by feed.error.collectAsState()
    var only by rememberSaveable { mutableStateOf(visiting) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    if (only != null && only !in follow) only = null
    var menu by remember { mutableStateOf<Topic?>(null) }
    var sortMenu by remember { mutableStateOf(false) }

    fun arranged(from: Map<String, List<Topic>>) =
        arrange(from, follow, only, query, prefs.sort, prefs.mutedWords, library.hidden.toHashSet(), shown.at / 1000)

    val id = "${shown.at} $only ${prefs.sort} $query"

    val view by produceState(feed.arranged, shown, follow, only, query, prefs.sort, prefs.mutedWords, library.hidden) {
        value = withContext(Dispatchers.Default) { Arranged(id, arranged(shown.boards)) }
        feed.arranged = value
    }

    val topics = view?.topics

    // Loaded, but the list for it is still being put in order.
    val settling = asked || (query.isBlank() && view?.id != id)

    val waiting by produceState(0, latest, view, loading, settling) {
        value = if (loading || settling) 0 else withContext(Dispatchers.Default) {
            val have = view?.topics.orEmpty().mapTo(HashSet()) { it.key }
            arranged(latest).count { it.key !in have }
        }
    }

    val list = rememberSaveable(view?.id, saver = LazyListState.Saver) { LazyListState() }
    val wall = rememberSaveable(view?.id, saver = LazyStaggeredGridState.Saver) { LazyStaggeredGridState() }
    LaunchedEffect(only, shown, latest) { only?.let { if (it !in shown.boards) feed.showBoard(it) } }

    LaunchedEffect(asked, loading) {
        if (!asked || loading) return@LaunchedEffect
        feed.asked.value = false

        // Whoever has already scrolled on keeps their place and gets the button instead.
        if (!(if (prefs.wall) wall.canScrollBackward else list.canScrollBackward)) feed.show()
    }

    val scope = rememberCoroutineScope()
    val reveal = remember { Reveal() }
    fun top() = scope.launch { reveal.shown = true; list.scrollToItem(0); wall.scrollToItem(0) }

    fun watch() {
        val pool = topics.orEmpty().filter { it.op.images > 0 || it.op.hasMedia }
        nav.reel = Reel(app, emptyList(), pool).also { it.loadMore() }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        floatingActionButton = {
            if (!topics.isNullOrEmpty()) reveal.Show {
                val label = if (only == null) "Watch all" else "Watch /$only/"
                val still by remember(list, wall) { derivedStateOf { list.firstVisibleItemIndex == 0 && wall.firstVisibleItemIndex == 0 } }

                ExtendedFloatingActionButton({ Text(label, fontWeight = FontWeight.SemiBold) }, { Icon(Icons.Rounded.PlayArrow, label) }, ::watch,
                    expanded = still, containerColor = T.orange, contentColor = Color(0xFF1D1F21))
            }
        },
    ) { _ ->
        Column(reveal.modifier) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(start = if (visiting == null || searching) 16.dp else 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (searching) {
                    androidx.activity.compose.BackHandler { searching = false; query = "" }
                    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }

                    androidx.compose.foundation.text.BasicTextField(query, { query = it }, Modifier.weight(1f).focusRequester(focus), singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = T.fg), cursorBrush = androidx.compose.ui.graphics.SolidColor(T.orange),
                        decorationBox = { inner -> Box { if (query.isEmpty()) Text(if (visiting == null) "Search your boards" else "Search /$visiting/", color = T.dim); inner() } })

                    IconButton({ searching = false; query = "" }) { Icon(Icons.Rounded.Close, "Close search") }
                } else {
                    if (visiting != null) IconButton(nav::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }

                    Box(Modifier.weight(1f)) {
                        TextButton({ sortMenu = true }, contentPadding = PaddingValues(0.dp)) {
                            Text(prefs.sort.label, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = T.fg)
                            Icon(Icons.Rounded.ExpandMore, "Change order", tint = T.dim)
                        }

                        DropdownMenu(sortMenu, { sortMenu = false }) {
                            Sort.entries.forEach { s ->
                                DropdownMenuItem({ Text(s.label, color = if (s == prefs.sort) T.orange else T.fg) }, {
                                    app.prefs.update { it.copy(sort = s) }; sortMenu = false; top()
                                })
                            }
                        }
                    }

                    if (waiting > 0) FilledTonalButton({ feed.show(); reveal.shown = true }, contentPadding = PaddingValues(12.dp, 0.dp)) {
                        Icon(Icons.Rounded.ArrowUpward, null, Modifier.size(16.dp))
                        Text("$waiting new", Modifier.padding(start = 4.dp), maxLines = 1)
                    } else error?.let {
                        Text(it, Modifier.widthIn(max = 150.dp), color = T.yellow, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }

                    IconButton({ searching = true }) { Icon(Icons.Rounded.Search, "Search") }

                    IconButton({ app.prefs.update { it.copy(wall = !it.wall) } }) {
                        if (prefs.wall) Icon(Icons.Rounded.ViewAgenda, "Show as list") else Icon(Icons.Rounded.Dashboard, "Show as picture wall")
                    }
                }
            }

            if (visiting != null) VisitBar(visiting, visiting in prefs.boards) else Row(Modifier.padding(end = 12.dp), Arrangement.spacedBy(8.dp)) {
                LazyRow(Modifier.weight(1f), contentPadding = PaddingValues(start = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { BoardChip("All", only == null, T.fg) { only = null; top() } }
                    items(follow) { b -> BoardChip("/$b/", only == b, T.board(b)) { only = if (only == b) null else b; if (only != null) feed.refresh(b); top() } }
                    item { BoardChip("Edit", false, T.dim) { nav.go(Screen.Boards) } }
                }

                BoardChip("Visit", false, T.orange) { nav.go(Screen.Pick) }
            }

            PullToRefreshBox(loading && asked && !topics.isNullOrEmpty(), { feed.asked.value = true; feed.refresh(only) }, Modifier.fillMaxSize()) {
                when {
                    topics.isNullOrEmpty() && (loading || settling || topics == null) -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                    topics.isNullOrEmpty() -> if (query.isNotBlank()) Empty("No matches", "Nothing on ${if (visiting == null) "your boards" else "/$visiting/"} mentions “$query” right now.")
                        else Empty("Nothing here yet", error ?: "This board has no threads to show.", "Try again") { feed.refresh(only) }
                    prefs.wall -> LazyVerticalStaggeredGrid(
                        StaggeredGridCells.Adaptive(160.dp), state = wall, verticalItemSpacing = 8.dp,
                        horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(12.dp, 12.dp, 12.dp, 96.dp),
                    ) { items(topics.filter { it.media != null }, key = { it.key }) { t -> WallCard(t, only == null, { nav.go(Screen.Thread(t.board, t.op.no, t.title)) }) { menu = t } } }
                    else -> LazyColumn(state = list, contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(topics, key = { it.key }, contentType = { 0 }) { t ->
                            TopicCard(t, only == null, library.visit(t.key), { nav.go(Screen.Thread(t.board, t.op.no, t.title)) }) { menu = t }
                        }
                    }
                }
            }
        }
    }

    menu?.let { TopicMenu(it) { menu = null } }
}

/** Says which board you are visiting, with a way to keep it. */
@Composable
private fun VisitBar(board: String, followed: Boolean) {
    val app = LocalApp.current
    val all by app.feed.directory.collectAsState()
    LaunchedEffect(Unit) { try { app.feed.loadDirectory() } catch (e: java.io.IOException) { } }
    val name = remember(all, board) { all.firstOrNull { it.board == board }?.let { Comment.plain(it.title) }.orEmpty() }

    Row(Modifier.fillMaxWidth().height(48.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Tag("/$board/", T.board(board))
        Text(name, Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)

        if (followed) Text("In your boards", Modifier.padding(end = 8.dp), color = T.dim, fontSize = 13.sp)
        else TextButton({ app.prefs.update { it.copy(boards = (it.boards + board).distinct()) } }) { Text("Add to my boards") }
    }
}

@Composable
private fun BoardChip(text: String, on: Boolean, color: Color, onClick: () -> Unit) = FilterChip(
    on, onClick, { Text(text, fontWeight = FontWeight.SemiBold) },
    colors = FilterChipDefaults.filterChipColors(labelColor = color, selectedContainerColor = color, selectedLabelColor = Color(0xFF1D1F21)),
    border = null, shape = RoundedCornerShape(20.dp), modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(if (on) color else MaterialTheme.colorScheme.surfaceContainer),
)

@Composable
private fun TopicCard(t: Topic, showBoard: Boolean, visit: Visit?, onClick: () -> Unit, onLong: () -> Unit) {
    val haptic = LocalHapticFeedback.current

    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
            .combinedClickable(onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onLong() }, onLongClickLabel = "More", onClick = onClick)
            .padding(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(t.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, color = if (visit != null) T.dim else T.fg)
            val rest = if (t.op.sub.isBlank()) t.text.removePrefix(t.title).trim() else t.text
            if (rest.isNotEmpty()) Text(rest, Modifier.padding(top = 4.dp), color = T.dim, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)

            // Counted from this list's own numbers, so the tag can't pop in while you read.
            val unread = if (visit != null) t.op.replies - visit.replies else 0

            FlowRow(Modifier.padding(top = 8.dp), Arrangement.spacedBy(12.dp), Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                if (showBoard) Tag("/${t.board}/", T.board(t.board))
                Meta(Icons.AutoMirrored.Rounded.Chat, "${t.op.replies}", "Replies")
                Meta(Icons.Rounded.Image, "${t.pictures}", "Pictures and videos")
                Text(ago(t.op.time), color = T.dim, fontSize = 12.sp, lineHeight = 16.sp)
                if (unread > 0) Tag("$unread new", T.orange)
            }
        }

        t.media?.let { Spacer(Modifier.width(12.dp)); Thumb(it, Modifier.size(88.dp)) }
    }
}

@Composable
private fun WallCard(t: Topic, showBoard: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    val m = t.media!!

    Box(Modifier.fillMaxWidth().aspectRatio((m.w.toFloat() / m.h.coerceAtLeast(1)).coerceIn(.6f, 1.5f)).clip(RoundedCornerShape(14.dp)).combinedClickable(onLongClick = onLong, onLongClickLabel = "More", onClick = onClick)) {
        Thumb(m, Modifier.fillMaxSize())

        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000)))).padding(10.dp, 28.dp, 10.dp, 10.dp)) {
            Text(t.title, color = Color.White, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (showBoard) Text("/${t.board}/", color = T.board(t.board), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Meta(Icons.Rounded.Image, "${t.pictures}", "Pictures and videos", Color(0xFFDDDDDD))
            }
        }
    }
}

@Composable
private fun TopicMenu(t: Topic, close: () -> Unit) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val save = rememberSaver()
    val scope = rememberCoroutineScope()
    val library by app.library.flow.collectAsState()

    Sheet(close) {
        Column(Modifier.padding(horizontal = 12.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState())) {
            Text(t.title, Modifier.padding(16.dp, 0.dp, 16.dp, 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Action(Icons.Rounded.PlayArrow, "Watch this thread", T.orange) { close(); nav.reel = Reel(app, emptyList(), listOf(t)).also { it.loadMore() } }
            Action(Icons.Rounded.GridView, "Open its gallery", T.blue) { close(); nav.go(Screen.Thread(t.board, t.op.no, t.title, media = true)) }

            Action(Icons.Rounded.Download, "Download all ${t.pictures} files", T.green) {
                scope.launch {
                    try {
                        val posts = app.api.thread(t.board, t.op.no).data
                        save(posts.mapNotNull { it.media(t.board, t.op.no, t.title) })
                    } catch (e: java.io.IOException) { launch { nav.snack.showSnackbar(e.message ?: "Couldn't load the thread") } }

                    if (!Downloads.needsFolder(app.prefs.value)) close()
                }
            }

            val saved = t.key in library.saved

            Action(if (saved) Icons.Rounded.BookmarkRemove else Icons.Rounded.BookmarkAdd, if (saved) "Remove from library" else "Keep in library", T.yellow) {
                app.keepThread(t.board, t.op.no, t.title, t.media?.thumb, t.op.replies); close()
            }

            Action(Icons.Rounded.VisibilityOff, "Hide", T.red) {
                app.library.update { it.copy(hidden = (listOf(t.key) + it.hidden).take(1000)) }; close()

                app.scope.launch(Dispatchers.Main) {
                    if (nav.snack.showSnackbar("Thread hidden", "Undo", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) app.library.update { it.copy(hidden = it.hidden - t.key) }
                }
            }
        }
    }
}

/** Saving a thread also stores its text on the phone, so it outlives the original. */
fun App.keepThread(board: String, no: Long, title: String, thumb: String?, replies: Int) {
    val key = "$board/$no"
    val on = key !in library.value.saved
    val v = library.value.visit(key) ?: Visit(board, no, title, thumb, at = System.currentTimeMillis(), latest = replies)
    library.update { it.toggleSaved(v) }

    scope.launch {
        if (on) runCatching { api.thread(board, no, background = true) }
        api.keep(board, no, key in library.value.saved)
    }
}

@Composable
private fun LibraryTab() {
    val app = LocalApp.current
    val nav = LocalNav.current
    val lib by app.library.flow.collectAsState()
    var history by rememberSaveable { mutableStateOf(false) }

    Column {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Library", Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold)
            if (history && lib.history.isNotEmpty()) TextButton({ app.library.update { it.copy(history = emptyList()) } }) { Text("Clear") }
        }

        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            SegmentedButton(!history, { history = false }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("Kept") }
            SegmentedButton(history, { history = true }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("Recent") }
        }

        val list = if (history) lib.history else lib.savedVisits

        if (list.isEmpty()) {
            if (history) Empty("Nothing read yet", "Threads you open show up here, with a count of what's new.")
            else Empty("Nothing kept yet", "Tap the bookmark in a thread. Its text stays on your phone even after the thread is deleted.")
        } else LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list, key = { it.key }) { v ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
                    .clickable { nav.go(Screen.Thread(v.board, v.no, v.title)) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    v.thumb?.let {
                        val hide = app.prefs.flow.collectAsState().value.blurThumbs
                        if (!hide) coil3.compose.AsyncImage(it, null, Modifier.padding(end = 12.dp).size(60.dp).clip(RoundedCornerShape(10.dp)), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    }

                    Column(Modifier.weight(1f)) {
                        Text(v.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)

                        Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                            Tag("/${v.board}/", T.board(v.board))
                            if (v.unread > 0) Tag("${v.unread} new", T.orange)
                            Text(if (v.gone) "Deleted online" else ago(v.at / 1000), color = T.dim, fontSize = 12.sp)
                        }
                    }

                    if (!history) IconButton({ app.keepThread(v.board, v.no, v.title, v.thumb, v.latest) }) { Icon(Icons.Rounded.BookmarkRemove, "Remove from library", tint = T.dim) }
                }
            }
        }
    }
}

/** Edits the boards you follow or, when [visiting], opens the one you tap without following it. */
@Composable
fun BoardsScreen(visiting: Boolean = false) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val prefs by app.prefs.flow.collectAsState()
    val all by app.feed.directory.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) { error = null; try { app.feed.loadDirectory() } catch (e: java.io.IOException) { error = "Couldn't load the board list. Check your connection." } }
    val names = remember(all) { all.associate { it.board to Comment.plain(it.title) } }
    fun set(f: (List<String>) -> List<String>) = app.prefs.update { it.copy(boards = f(it.boards)) }
    fun visit(board: String) { app.forgetVisit(board); nav.go(Screen.Board(board)) }

    val found = all.filter { b ->
        (visiting || b.board !in prefs.boards) && (prefs.adult || b.ws_board == 1) &&
            (query.isBlank() || b.board.contains(query.trim(' ', '/'), true) || names[b.board]!!.contains(query.trim(), true))
    }.sortedByDescending { it.board.equals(query.trim(' ', '/'), true) }

    Scaffold(
        topBar = { TopAppBar({ Text(if (visiting) "Visit a board" else "Your boards", fontWeight = FontWeight.Bold) }, navigationIcon = { IconButton(nav::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } }) },
        bottomBar = {
            if (!visiting && prefs.boards.isNotEmpty()) Button(nav::back, Modifier.navigationBarsPadding().padding(16.dp, 8.dp).fillMaxWidth().height(52.dp)) {
                Text(if (prefs.boards.size == 1) "Done, 1 board" else "Done, ${prefs.boards.size} boards")
            }
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).imePadding(), contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 16.dp)) {
            if (!visiting) itemsIndexed(prefs.boards, key = { _, b -> "f$b" }) { i, b ->
                Row(Modifier.animateItem().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Tag("/$b/", T.board(b))
                    Text(names[b].orEmpty(), Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton({ set { l -> val at = l.indexOf(b); if (at < 1) l else l.toMutableList().apply { add(at - 1, removeAt(at)) } } }, enabled = i > 0) { Icon(Icons.Rounded.KeyboardArrowUp, "Move up") }
                    IconButton({ set { it - b } }) { Icon(Icons.Rounded.Close, "Remove", tint = T.red) }
                }
            }

            item {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 12.dp), placeholder = { Text("Find a board, like “wallpapers”") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) }, singleLine = true, shape = RoundedCornerShape(16.dp),
                    keyboardOptions = if (visiting) androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Go) else androidx.compose.foundation.text.KeyboardOptions.Default,
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { if (query.isNotBlank()) found.firstOrNull()?.let { visit(it.board) } }))

                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { app.prefs.update { it.copy(adult = !it.adult) } }.padding(12.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("Show 18+ boards"); Text("Only turn on if you're an adult", color = T.dim, fontSize = 13.sp) }
                    Switch(prefs.adult, null)
                }
            }

            error?.let { item { Column(Modifier.padding(16.dp)) { Text(it, color = T.yellow); TextButton({ attempt++ }) { Text("Try again") } } } }
            if (all.isEmpty() && error == null) item { Box(Modifier.fillMaxWidth().padding(40.dp), Alignment.Center) { CircularProgressIndicator() } }

            items(found, key = { it.board }) { b ->
                Row(Modifier.animateItem().fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { if (visiting) visit(b.board) else set { (it + b.board).distinct() } }.padding(horizontal = 12.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Tag("/${b.board}/", T.board(b.board))
                    Text(names[b.board]!!, Modifier.weight(1f).padding(horizontal = 12.dp))
                    if (b.ws_board == 0) Text("18+", color = T.red, fontSize = 12.sp, modifier = Modifier.padding(end = 10.dp))

                    if (visiting) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Visit", tint = T.dim) else {
                        IconButton({ visit(b.board) }) { Icon(Icons.Rounded.Visibility, "Visit without adding", tint = T.dim) }
                        Icon(Icons.Rounded.Add, "Add", tint = T.dim)
                    }
                }
            }
        }
    }
}
