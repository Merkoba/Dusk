package app.dusk

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage

/** Tomorrow Night. */
object T {
    val fg = Color(0xFFC5C8C6); val dim = Color(0xFF969896)
    val red = Color(0xFFCC6666); val orange = Color(0xFFDE935F); val yellow = Color(0xFFF0C674)
    val green = Color(0xFFB5BD68); val aqua = Color(0xFF8ABEB7); val blue = Color(0xFF81A2BE); val purple = Color(0xFFB294BB)
    private val wheel = listOf(blue, green, purple, orange, aqua, yellow, red)

    /** Every board keeps its own colour, so a mixed feed is readable at a glance. */
    fun board(b: String) = wheel[(b.fold(7) { a, c -> a * 31 + c.code } and 0x7fffffff) % wheel.size]
}

val LocalApp = staticCompositionLocalOf<App> { error("no app") }
val LocalNav = staticCompositionLocalOf<Nav> { error("no nav") }

@Composable
fun DuskTheme(p: Prefs, content: @Composable () -> Unit) {
    val bg = if (p.black) Color.Black else Color(0xFF1D1F21)
    val card = if (p.black) Color(0xFF111213) else Color(0xFF282A2E)
    val high = if (p.black) Color(0xFF232527) else Color(0xFF373B41)
    val base = LocalDensity.current

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = T.blue, onPrimary = Color(0xFF1D1F21), primaryContainer = high, onPrimaryContainer = T.fg,
            secondary = T.orange, onSecondary = Color(0xFF1D1F21), secondaryContainer = high, onSecondaryContainer = T.fg,
            tertiary = T.purple, background = bg, onBackground = T.fg, surface = bg, onSurface = T.fg,
            surfaceVariant = card, onSurfaceVariant = T.dim, surfaceContainerLowest = bg, surfaceContainerLow = card,
            surfaceContainer = card, surfaceContainerHigh = card, surfaceContainerHighest = high,
            outline = T.dim, outlineVariant = high, error = T.red,
            inverseSurface = high, inverseOnSurface = T.fg, inversePrimary = T.blue,
        ),
        typography = Typography(
            bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp), bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
            titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
        ),
    ) {
        CompositionLocalProvider(LocalDensity provides Density(base.density, base.fontScale * p.textScale)) {
            Surface(color = bg, contentColor = T.fg, modifier = Modifier.fillMaxSize(), content = content)
        }
    }
}

@Composable
fun Thumb(m: Media, modifier: Modifier = Modifier, scale: ContentScale = ContentScale.Crop, saved: Boolean = false) {
    val hide = LocalApp.current.prefs.flow.collectAsState().value.blurThumbs || m.spoiler

    Box(modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        if (hide && android.os.Build.VERSION.SDK_INT < 31) {
            Text(if (m.spoiler) "Spoiler" else "Hidden", Modifier.align(Alignment.Center), color = T.dim, fontSize = 11.sp)
        } else AsyncImage(m.thumb, m.filename, Modifier.fillMaxSize().then(if (hide) Modifier.blur(18.dp) else Modifier), contentScale = scale)

        if (m.isVideo || m.ext == ".gif") Row(
            Modifier.align(Alignment.BottomStart).padding(5.dp).background(Color(0xB0000000), RoundedCornerShape(6.dp)).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (m.isVideo) Icon(Icons.Rounded.PlayArrow, "Video", Modifier.size(16.dp), tint = Color.White)
            else Text("GIF", color = Color.White, fontSize = 10.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold)
        }

        if (saved) Icon(Icons.Rounded.CheckCircle, "Downloaded", Modifier.align(Alignment.TopEnd).padding(5.dp).size(18.dp)
            .background(Color(0xB0000000), RoundedCornerShape(9.dp)), tint = T.green)
    }
}

@Composable
fun Tag(text: String, color: Color, modifier: Modifier = Modifier) = Text(
    text, modifier.background(color.copy(alpha = .16f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
    color = color, fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
)

@Composable
fun Meta(icon: ImageVector, text: String, label: String, color: Color = T.dim) = Row(verticalAlignment = Alignment.CenterVertically) {
    Icon(icon, label, Modifier.size(14.dp), tint = color)
    Spacer(Modifier.width(4.dp))
    Text(text, color = color, fontSize = 12.sp, lineHeight = 16.sp)
}

@Composable
fun Empty(title: String, text: String, action: String? = null, onAction: () -> Unit = {}) = Column(
    Modifier.fillMaxSize().padding(40.dp), Arrangement.Center, Alignment.CenterHorizontally,
) {
    Text(title, style = MaterialTheme.typography.titleLarge)
    Spacer(Modifier.height(8.dp))
    Text(text, color = T.dim, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    if (action != null) { Spacer(Modifier.height(20.dp)); Button(onAction) { Text(action) } }
}

@Composable
fun Action(icon: ImageVector, text: String, tint: Color = T.fg, onClick: () -> Unit) = ListItem(
    headlineContent = { Text(text) }, leadingContent = { Icon(icon, null, tint = tint) },
    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    modifier = Modifier.clip(RoundedCornerShape(12.dp)).then(Modifier.clickableRow(onClick)),
)

/** True until the reader scrolls down; scrolling up brings it back. Attach [modifier] around the scrolling content. */
class Reveal {
    var shown by mutableStateOf(true)

    val modifier = Modifier.nestedScroll(object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (available.y < -6) shown = false else if (available.y > 6) shown = true
            return Offset.Zero
        }
    })
}

@Composable
fun Reveal.Show(content: @Composable () -> Unit) = AnimatedVisibility(shown, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }) { content() }

@Composable
fun Sheet(close: () -> Unit, content: @Composable ColumnScope.() -> Unit) = ModalBottomSheet(
    close, containerColor = MaterialTheme.colorScheme.surfaceContainer,
    properties = ModalBottomSheetProperties(isAppearanceLightStatusBars = false, isAppearanceLightNavigationBars = false), content = content,
)
