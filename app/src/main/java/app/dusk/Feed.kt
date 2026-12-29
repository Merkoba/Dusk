package app.dusk

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

data class Topic(val board: String, val op: Post) {
    val key = "$board/${op.no}"
    val title = op.headline()
    val text = Comment.plain(op.com).replace('\n', ' ').trim()
    val media = op.media(board, op.no, title)
    val pictures get() = op.images + if (op.hasMedia) 1 else 0
}

/** The boards as they were at one moment. The list on screen only ever shows one of these. */
data class Snapshot(val boards: Map<String, List<Topic>> = emptyMap(), val at: Long = 0)

/** An arranged list. When [id] changes it is a different list, so it starts from the top. */
class Arranged(val id: String, val topics: List<Topic>)

/**
 * One stream made of every board you follow. Fresh data collects in [boards] while the screen keeps
 * showing [shown], so nothing moves under the reader until they ask for it.
 *
 * With [visiting] it holds only that board, whether or not you follow it.
 */
class Feed(private val app: App, private val visiting: String? = null) {
    private val follow get() = visiting?.let { listOf(it) } ?: app.prefs.value.boards
    val shown = MutableStateFlow(Snapshot())

    /** The reader asked for new content, by pulling down or choosing boards. */
    val asked = MutableStateFlow(false)

    /** Last list on screen, so coming back to it is instant and keeps its place. */
    var arranged: Arranged? = null

    val boards = MutableStateFlow<Map<String, List<Topic>>>(emptyMap())
    val loading = MutableStateFlow(visiting != null)
    val error = MutableStateFlow<String?>(null)
    val directory = MutableStateFlow<List<Board>>(emptyList())
    private var job: Job? = null

    suspend fun loadDirectory() {
        if (directory.value.isNotEmpty()) return
        directory.value = app.api.boards().data
    }

    private var refreshed = 0L

    /** Coming back from a thread should not reshuffle the list you were just looking at. */
    fun refreshIfStale() {
        val missing = follow.any { it !in boards.value }
        if (missing && (visiting != null || shown.value.boards.isNotEmpty())) asked.value = true
        if (missing || System.currentTimeMillis() - refreshed > 5 * 60_000) refresh()
    }

    /** Puts everything loaded so far on screen. */
    fun show() { shown.value = Snapshot(boards.value, System.currentTimeMillis()) }

    /** Adds a board that is not on screen yet, leaving the others as they are. */
    fun showBoard(board: String) {
        val topics = boards.value[board] ?: return
        shown.update { if (board in it.boards) it else it.copy(boards = it.boards + (board to topics)) }
    }

    fun refresh(first: String? = null) {
        refreshed = System.currentTimeMillis()
        job?.cancel()

        job = app.scope.launch {
            loading.value = true

            try {
                val list = follow.sortedByDescending { it == first }
                coroutineScope { for (b in list) if (b !in boards.value) launch { app.api.cachedCatalog(b)?.let { put(b, it) } } }
                fun showFirst() { if (shown.value.boards.isEmpty() && boards.value.isNotEmpty()) show() }
                showFirst()

                // With nothing saved yet, wait a moment so the first list is already a mix of boards.
                val started = System.currentTimeMillis()

                var failed: Throwable? = null
                var offline = false

                for (b in list) try {
                    val r = app.api.catalog(b, background = b != first && b != list.first())
                    offline = offline || r.offline
                    put(b, r.data)
                    if (System.currentTimeMillis() - started > 4_000) showFirst()
                } catch (e: CancellationException) { throw e } catch (e: Exception) { failed = e }

                showFirst()

                error.value = when {
                    offline -> "Offline, showing the last copy"
                    failed != null -> if (visiting != null) "Couldn't load /$visiting/" else "Couldn't load some boards"
                    else -> null
                }
            } finally {
                if (job === coroutineContext[Job]) loading.value = false
            }
        }
    }

    private fun put(board: String, posts: List<Post>) {
        boards.update { it + (board to posts.filter { p -> p.sticky == 0 }.map { p -> Topic(board, p) }) }
        val counts = posts.associate { "$board/${it.no}" to it.replies }

        app.library.update { l ->
            fun Visit.fresh() = counts[key]?.let { if (it != latest) copy(latest = it) else this } ?: this
            l.copy(history = l.history.map { it.fresh() }, savedVisits = l.savedVisits.map { it.fresh() })
        }
    }
}

fun arrange(
    all: Map<String, List<Topic>>, follow: List<String>, only: String?, query: String,
    sort: Sort, muted: List<String>, hidden: Set<String>, now: Long = System.currentTimeMillis() / 1000,
): List<Topic> {
    val pools = (if (only != null) listOf(only) else follow).mapNotNull { all[it] }

    val picked = pools.map { pool ->
        pool.filter { t ->
            t.key !in hidden && !t.op.matches(muted) &&
                (query.isBlank() || t.title.contains(query, true) || t.text.contains(query, true))
        }
    }

    return when (sort) {
        Sort.NEW -> picked.flatten().sortedByDescending { it.op.time }
        Sort.ACTIVE -> picked.flatten().sortedByDescending { it.op.last_modified }
        Sort.MEDIA -> picked.flatten().sortedByDescending { it.op.images }
        // Heat is relative to each board's own pace, so quiet boards still surface in a mixed feed.
        Sort.HOT -> picked.zip(pools).flatMap { (topics, pool) ->
            // Short threads are held back until a few people have joined in; old giants cool off.
            fun heat(t: Topic) = (t.op.replies + 1) * (t.op.replies / 12.0).coerceIn(.1, 1.0) /
                ((now - t.op.time).coerceAtLeast(0) / 3600.0 + 1.5)

            val typical = pool.map(::heat).sorted().let { it.getOrElse(it.size / 2) { 1.0 } }.coerceAtLeast(0.01)
            topics.map { it to heat(it) / typical }
        }.sortedByDescending { it.second }.map { it.first }
    }
}

/** What the viewer flips through. A reel keeps pulling in more threads as you near the end. */
class Reel(private val app: App, first: List<Media>, private val more: List<Topic> = emptyList(), val start: Int = 0) {
    val items = MutableStateFlow(first.distinctBy { it.key })
    val busy = MutableStateFlow(false)
    private var next = 0
    val isEndless get() = more.isNotEmpty()

    fun loadMore() {
        if (busy.value || next >= more.size) return
        busy.value = true

        app.scope.launch(Dispatchers.Main) {
            try {
                var added = false
                var misses = 0

                while (!added && next < more.size && misses < 4) {
                    val t = more[next++]
                    val posts = try { app.api.thread(t.board, t.op.no).data } catch (e: java.io.IOException) { misses++; continue }
                    val found = withContext(Dispatchers.Default) { posts.mapNotNull { it.media(t.board, t.op.no, t.title) } }
                    val have = items.value.mapTo(HashSet()) { it.key }
                    val fresh = found.filter { have.add(it.key) }
                    items.value += fresh
                    added = fresh.isNotEmpty()
                }
            } finally { busy.value = false }
        }
    }
}
