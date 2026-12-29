package app.dusk

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable
sealed interface Screen {
    @Serializable data object Home : Screen
    @Serializable data object Boards : Screen
    @Serializable data object Pick : Screen
    @Serializable data class Board(val board: String) : Screen
    @Serializable data class Thread(val board: String, val no: Long, val title: String, val media: Boolean = false, val post: Long = 0) : Screen
}

fun Modifier.clickableRow(onClick: () -> Unit) = clickable(onClick = onClick)

class Nav(initial: List<Screen>) {
    val stack = mutableStateListOf<Screen>().apply { addAll(initial) }

    /** The viewer floats above the current screen, so closing it returns exactly where you were. */
    var reel by mutableStateOf<Reel?>(null)

    /** A post an already open thread should scroll to. */
    var jump by mutableStateOf<Pair<String, Long>?>(null)

    /** Full-size media on mobile data, allowed until the app closes. */
    var allowAll by mutableStateOf(false)

    val snack = SnackbarHostState()

    fun go(s: Screen) {
        reel = null
        val top = stack.last()

        if (s is Screen.Thread && top is Screen.Thread && s.board == top.board && s.no == top.no) {
            if (s.post != 0L) jump = "${s.board}/${s.no}" to s.post
        } else stack += s
    }

    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(dark, dark)
        val app = application as App
        setContent { Root(app) }
    }
}

@Composable
fun Root(app: App, start: List<Screen> = listOf(Screen.Home)) {
    val prefs by app.prefs.flow.collectAsState()

    val nav = rememberSaveable(saver = Saver(
        save = { n: Nav -> json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Screen.serializer()), n.stack.toList()) },
        restore = { Nav(json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(Screen.serializer()), it)) },
    )) { Nav(start) }

    CompositionLocalProvider(LocalApp provides app, LocalNav provides nav) {
        DuskTheme(prefs) {
            Box(Modifier.fillMaxSize()) {
                val holder = rememberSaveableStateHolder()

                // Forget screens once they are closed, or reopening one would bring back its old state.
                val live = nav.stack.mapIndexed { i, s -> "${i + 1}:$s" }
                val seen = remember { mutableSetOf<String>() }
                LaunchedEffect(live) { (seen - live.toSet()).forEach { holder.removeState(it); seen -= it }; seen += live }

                BackHandler(nav.stack.size > 1 && nav.reel == null) { nav.back() }

                AnimatedContent(nav.stack.toList(), label = "screen", contentKey = { it.last() to it.size }, transitionSpec = {
                    val dir = if (targetState.size >= initialState.size) 1 else -1
                    (slideInHorizontally { dir * it / 6 } + fadeIn()) togetherWith (slideOutHorizontally { -dir * it / 6 } + fadeOut())
                }) { stack ->
                    val s = stack.last()

                    holder.SaveableStateProvider("${stack.size}:$s") {
                        when (s) {
                            Screen.Home -> HomeScreen()
                            Screen.Boards -> BoardsScreen()
                            Screen.Pick -> BoardsScreen(visiting = true)
                            is Screen.Board -> VisitScreen(s.board)
                            is Screen.Thread -> ThreadScreen(s)
                        }
                    }
                }

                nav.reel?.let { reel -> key(reel) { Viewer(reel) { nav.reel = null } } }

                Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 88.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    SnackbarHost(nav.snack)
                    DownloadPill(onlyProblems = nav.reel != null)
                }
            }
        }
    }
}

/** Floats up only while something is downloading, then says how it went and leaves. */
@Composable
fun DownloadPill(onlyProblems: Boolean) {
    val app = LocalApp.current
    val p by remember { Downloads.progress(app) }.collectAsState(Progress())

    LaunchedEffect(p.total, p.active, p.failed) {
        if (p.total > 0 && !p.active) { delay(if (p.failed > 0) 9000 else 2500); Downloads.clearFinished(app) }
    }

    AnimatedVisibility(p.total > 0 && (!onlyProblems || p.failed > 0), enter = fadeIn() + slideInVertically { it }, exit = fadeOut()) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 6.dp, modifier = Modifier.padding(horizontal = 24.dp)) {
            Row(Modifier.padding(start = 16.dp, end = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                if (p.active) CircularProgressIndicator(progress = { p.done / p.total.toFloat() }, Modifier.size(20.dp), strokeWidth = 3.dp, trackColor = T.dim.copy(.3f))
                else Icon(if (p.failed == 0) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, null, tint = if (p.failed == 0) T.green else T.red)

                Spacer(Modifier.width(12.dp))

                Text(when {
                    p.active && p.waiting -> "Waiting to save ${p.total - p.done - p.failed}"
                    p.active -> "Saving ${p.done + 1} of ${p.total}"
                    p.failed == 0 -> "Saved ${p.done}"
                    else -> "${p.failed} not saved. ${p.error.orEmpty()}"
                }, Modifier.weight(1f, false).padding(vertical = 8.dp))

                if (p.active) TextButton({ Downloads.cancel(app) }) { Text("Stop") } else Spacer(Modifier.width(8.dp))
            }
        }
    }
}

/** Returns a function that saves media, first asking for a folder on phones that need one. */
@Composable
fun rememberSaver(): (List<Media>) -> Unit {
    val app = LocalApp.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var waiting by remember { mutableStateOf<List<Media>>(emptyList()) }

    fun start(items: List<Media>) {
        val n = Downloads.enqueue(app, items, again = items.size == 1)
        if (n == 0) scope.launch { nav.snack.showSnackbar("Already downloaded") }
    }

    val pick = rememberFolderPicker { if (it) start(waiting); waiting = emptyList() }

    return { items ->
        if (Downloads.needsFolder(app.prefs.value)) { waiting = items; pick() } else start(items)
    }
}

@Composable
fun rememberFolderPicker(done: (Boolean) -> Unit = {}): () -> Unit {
    val app = LocalApp.current

    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val name = android.provider.DocumentsContract.getTreeDocumentId(uri).substringAfter(':').ifEmpty { "Storage" }
            app.prefs.update { it.copy(folder = uri.toString(), folderName = name) }
        }

        done(uri != null)
    }

    return { runCatching { launcher.launch(null) } }
}

fun android.content.Context.openWeb(url: String) {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

fun android.content.Context.shareText(text: String) {
    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
