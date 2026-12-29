package app.dusk

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.SingletonImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun SettingsTab() {
    val app = LocalApp.current
    val nav = LocalNav.current
    val p by app.prefs.flow.collectAsState()
    val lib by app.library.flow.collectAsState()
    val scope = rememberCoroutineScope()
    val pick = rememberFolderPicker()
    fun set(f: (Prefs) -> Prefs) = app.prefs.update(f)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 32.dp)) {
        Text("Settings", Modifier.padding(4.dp, 14.dp), fontSize = 22.sp, fontWeight = FontWeight.Bold)

        Group("Downloads") {
            Row(Modifier.fillMaxWidth().clickable { pick() }.padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Folder")
                    Text(p.folderName ?: if (Downloads.needsFolder(p)) "Asks the first time" else "Download/Dusk", color = T.dim, fontSize = 13.sp)
                }

                Text("Change", color = T.blue)
            }

            Toggle("A folder for each board", null, p.perBoard) { v -> set { it.copy(perBoard = v) } }
            Toggle("A folder for each thread", null, p.perThread) { v -> set { it.copy(perThread = v) } }
            Toggle("Keep original file names", null, p.originalNames) { v -> set { it.copy(originalNames = v) } }
            val sample = Media("wg", 7891234, 1, "Mountain wallpapers", 1700000000000001, ".jpg", "sunset ridge", 1, 1, 1, "", false)

            Text("Example: " + (listOf(p.folderName ?: "Dusk") + Downloads.path(sample, p) + Downloads.fileName(sample, p)).joinToString("/"),
                Modifier.padding(16.dp, 4.dp, 16.dp, 14.dp), color = T.dim, fontSize = 13.sp, lineHeight = 18.sp)
        }

        Group("Watching") {
            Slide("Seconds per picture", "${p.slideSeconds}", p.slideSeconds.toFloat(), 2f..20f, 17) { v -> set { it.copy(slideSeconds = v.roundToInt()) } }
            Toggle("Start videos muted", null, p.muted) { v -> set { it.copy(muted = v) } }
            Toggle("Save mobile data", "Full-size files load only on Wi-Fi, or when you tap", p.wifiOnlyFull) { v -> set { it.copy(wifiOnlyFull = v) } }
            Slide("Gallery columns", "${p.columns}", p.columns.toFloat(), 2f..5f, 2) { v -> set { it.copy(columns = v.roundToInt()) } }
        }

        Group("Reading") {
            Slide("Text size", "${(p.textScale * 100).roundToInt()}%", p.textScale, .8f..1.5f, 6) { v -> set { it.copy(textScale = (v * 10).roundToInt() / 10f) } }
            Toggle("Pure black background", null, p.black) { v -> set { it.copy(black = v) } }
            Toggle("Blur thumbnails", "For reading around other people", p.blurThumbs) { v -> set { it.copy(blurThumbs = v) } }
        }

        Group("Muted words") {
            var word by remember { mutableStateOf("") }
            fun add() { val w = word.trim(); if (w.isNotEmpty()) set { it.copy(mutedWords = (it.mutedWords + w).distinct()) }; word = "" }
            Text("Threads and replies containing these are hidden.", Modifier.padding(16.dp, 12.dp, 16.dp, 0.dp), color = T.dim, fontSize = 13.sp)

            Row(Modifier.padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(word, { word = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Word or phrase") }, shape = RoundedCornerShape(14.dp),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { add() }), keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done))

                TextButton({ add() }, enabled = word.isNotBlank()) { Text("Add") }
            }

            if (p.mutedWords.isNotEmpty()) FlowRow(Modifier.padding(16.dp, 0.dp, 16.dp, 8.dp), Arrangement.spacedBy(8.dp)) {
                p.mutedWords.forEach { w -> InputChip(false, { set { it.copy(mutedWords = it.mutedWords - w) } }, { Text(w) }, trailingIcon = { Text("×") }) }
            }
        }

        Group("Storage") {
            if (lib.hidden.isNotEmpty()) Tap("Show ${lib.hidden.size} hidden threads again") { app.library.update { it.copy(hidden = emptyList()) } }

            Tap("Forget which files were downloaded") {
                app.library.update { it.copy(downloaded = emptyList()) }
                scope.launch { nav.snack.showSnackbar("Done. Your files are untouched.") }
            }

            Tap("Clear cached pictures") {
                scope.launch {
                    kotlinx.coroutines.withContext(Dispatchers.IO) { SingletonImageLoader.get(app).run { diskCache?.clear(); memoryCache?.clear() } }
                    nav.snack.showSnackbar("Picture cache cleared")
                }
            }
        }
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(title, Modifier.padding(6.dp, 16.dp, 6.dp, 8.dp), color = T.orange, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer), content = content)
}

@Composable
private fun Toggle(title: String, hint: String?, on: Boolean, set: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().clickable { set(!on) }.padding(16.dp, 6.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) { Text(title); if (hint != null) Text(hint, color = T.dim, fontSize = 13.sp, lineHeight = 18.sp) }
    Switch(on, null, Modifier.heightIn(min = 40.dp))
}

@Composable
private fun Slide(title: String, value: String, v: Float, range: ClosedFloatingPointRange<Float>, steps: Int, set: (Float) -> Unit) = Column(Modifier.padding(16.dp, 10.dp, 16.dp, 0.dp)) {
    Row { Text(title, Modifier.weight(1f)); Text(value, color = T.blue) }
    var live by remember(v) { mutableFloatStateOf(v) }
    Slider(live, { live = it }, valueRange = range, steps = steps, onValueChangeFinished = { set(live) })
}

@Composable
private fun Tap(title: String, onClick: () -> Unit) = Text(title, Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp, 14.dp))
