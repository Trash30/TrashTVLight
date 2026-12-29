package com.trashtv.light.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.ViewModel
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.trashtv.light.data.Item
import com.trashtv.light.data.PlayReq
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object KidsTheme { var on by mutableStateOf(false) }
val Bg: Color get() = if (KidsTheme.on) Color(0xFF16112E) else Color(0xFF0D1013)
val Surf: Color get() = if (KidsTheme.on) Color(0xFF231C47) else Color(0xFF171B20)
val SurfHi: Color get() = if (KidsTheme.on) Color(0xFF362B66) else Color(0xFF242A31)
val Accent: Color get() = if (KidsTheme.on) Color(0xFFFFC857) else Color(0xFF7FD1C7)
val PosterW: Dp get() = if (KidsTheme.on) 160.dp else 150.dp
val TextHi = Color(0xFFE8ECEF)
val TextLo = Color(0xFF8A949E)
val Warn = Color(0xFFE6B86A)

class UiVm : ViewModel() {
    var tab by mutableIntStateOf(0)
    var play by mutableStateOf<PlayReq?>(null)
    var detail by mutableStateOf<Item?>(null)
    var liveCat by mutableStateOf<String?>(null)
    var replayCh by mutableStateOf<String?>(null)
    var guideCat by mutableStateOf<String?>(null)
    var guideWin by mutableIntStateOf(2)
    var movieCat by mutableStateOf<String?>(null)
    var seriesCat by mutableStateOf<String?>(null)
    var movieQ by mutableStateOf("")
    var seriesQ by mutableStateOf("")

    fun resetNav() {
        tab = 0; detail = null; liveCat = null; replayCh = null; guideCat = null; movieCat = null; seriesCat = null; movieQ = ""; seriesQ = ""
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Accent, onPrimary = Bg, background = Bg, surface = Surf, onSurface = TextHi, onBackground = TextHi)) {
        Box(Modifier.fillMaxSize().background(Bg)) { content() }
    }
}

@Composable
fun T(s: String, size: Int = 16, color: Color = TextHi, weight: FontWeight = FontWeight.Normal, maxLines: Int = 1, modifier: Modifier = Modifier) =
    Text(s, modifier, color = color, fontSize = size.sp, fontWeight = weight, maxLines = maxLines, overflow = TextOverflow.Ellipsis)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun Tile(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLong: (() -> Unit)? = null,
    shape: Shape = RoundedCornerShape(10.dp),
    base: Color = Surf,
    selected: Boolean = false,
    scale: Float = 1.03f,
    onFocus: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    content: @Composable BoxScope.(Boolean) -> Unit,
) {
    var f by remember { mutableStateOf(false) }
    var m = modifier
    if (focusRequester != null) m = m.focusRequester(focusRequester)
    m = m.onFocusChanged { st -> if (st.hasFocus && !f) onFocus?.invoke(); f = st.hasFocus }
    Surface(
        onClick = onClick,
        onLongClick = onLong,
        modifier = m,
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) SurfHi else base, contentColor = TextHi,
            focusedContainerColor = SurfHi, focusedContentColor = TextHi,
            pressedContainerColor = SurfHi, pressedContentColor = TextHi,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = scale),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(2.dp, Accent), shape = shape)),
    ) { content(f) }
}

@Composable
fun Img(url: String?, modifier: Modifier, letter: String = "", w: Int = 300, h: Int = 450, fit: Boolean = false) {
    Box(modifier.background(SurfHi), contentAlignment = Alignment.Center) {
        if (letter.isNotEmpty()) T(letter.take(2).uppercase(), 18, TextLo, FontWeight.Bold)
        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(url).size(w, h).crossfade(false).build(),
                contentDescription = null,
                contentScale = if (fit) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
fun Bar(frac: Float, modifier: Modifier = Modifier, h: Dp = 4.dp) {
    Box(modifier.fillMaxWidth().height(h).background(Color(0x44FFFFFF))) {
        Box(Modifier.fillMaxWidth(frac.coerceIn(0f, 1f)).fillMaxHeight().background(Accent))
    }
}

@Composable
fun PosterCard(title: String, sub: String?, img: String?, progress: Float?, onClick: () -> Unit, onLong: (() -> Unit)? = null) {
    Column(Modifier.width(PosterW)) {
        Tile(onClick, Modifier.size(PosterW, PosterW * 1.5f), onLong, scale = 1.06f) {
            Box(Modifier.fillMaxSize()) {
                Img(img, Modifier.fillMaxSize(), title, 300, 450)
                if (progress != null) Bar(progress, Modifier.align(Alignment.BottomStart), 5.dp)
            }
        }
        Spacer(Modifier.height(8.dp))
        T(title, 13, TextHi, FontWeight.Medium, 2)
        if (sub != null) T(sub, 12, TextLo)
    }
}

@Composable
fun ChannelCard(name: String, icon: String?, sub: String?, onClick: () -> Unit, onLong: (() -> Unit)? = null) {
    Tile(onClick, Modifier.size(226.dp, 127.dp), onLong, scale = 1.05f) {
        Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Img(icon, Modifier.size(40.dp).clip(RoundedCornerShape(9.dp)), name, 96, 96, fit = true)
            Column {
                T(name, 14, TextHi, FontWeight.SemiBold)
                if (sub != null) T(sub, 12, TextLo)
            }
        }
    }
}

@Composable
fun Section(title: String, content: LazyListScope.() -> Unit) {
    Column {
        T(title, 20, TextHi, FontWeight.SemiBold)
        androidx.compose.foundation.lazy.LazyRow(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 14.dp),
            content = content,
        )
    }
}

@Composable
fun CatList(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier, header: LazyListScope.() -> Unit = {}) {
    var pending by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pending) { val p = pending; if (p != null) { delay(250); onSelect(p) } }
    LazyColumn(modifier.width(260.dp), verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
        header()
        items(options, key = { it.first }) { (id, name) ->
            Tile({ onSelect(id) }, Modifier.fillMaxWidth(), selected = id == selected, onFocus = { pending = id }, scale = 1.0f) {
                T(name, 16, if (id == selected) TextHi else TextLo, modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp))
            }
        }
    }
}

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit, onFocus: (() -> Unit)? = null, focusRequester: FocusRequester? = null) {
    Tile(onClick, shape = RoundedCornerShape(50), base = if (selected) Accent else Surf, onFocus = onFocus, focusRequester = focusRequester, scale = 1.0f) { f ->
        T(text, 15, if (selected && !f) Bg else TextHi, if (selected) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp))
    }
}

@Composable
fun Button(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, focusRequester: FocusRequester? = null, primary: Boolean = false) {
    Tile(onClick, modifier, focusRequester = focusRequester, base = if (primary) Accent else Surf, scale = 1.04f) { f ->
        T(text, 16, if (primary && !f) Bg else TextHi, FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 22.dp, vertical = 11.dp))
    }
}

@Composable
fun Field(value: String, onChange: (String) -> Unit, label: String, password: Boolean = false, modifier: Modifier = Modifier,
          focusRequester: FocusRequester? = null, onSearch: (() -> Unit)? = null) {
    var f by remember { mutableStateOf(false) }
    val fm = androidx.compose.ui.platform.LocalFocusManager.current
    Column(modifier) {
        T(label, 14, TextLo)
        Spacer(Modifier.height(6.dp))
        BasicTextField(
            value, onChange, singleLine = true,
            textStyle = TextStyle(color = TextHi, fontSize = 18.sp),
            cursorBrush = SolidColor(Accent),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(imeAction = if (onSearch != null) ImeAction.Search else ImeAction.Next,
                keyboardType = if (password) KeyboardType.Password else if (onSearch != null) KeyboardType.Text else KeyboardType.Uri),
            keyboardActions = if (onSearch != null) KeyboardActions(onSearch = { onSearch() }) else KeyboardActions.Default,
            modifier = Modifier.fillMaxWidth()
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .androidx_keys(fm)
                .onFocusChanged { f = it.isFocused }
                .background(Surf, RoundedCornerShape(10.dp))
                .border(2.dp, if (f) Accent else Color.Transparent, RoundedCornerShape(10.dp))
                .padding(16.dp),
        )
    }
}

@Composable
fun ConfirmDialog(text: String, ok: String, onOk: () -> Unit, onCancel: () -> Unit) {
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { fr.requestFocus() } }
    Dialog(onDismissRequest = onCancel) {
        Column(Modifier.background(Surf, RoundedCornerShape(14.dp)).padding(28.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            T(text, 20, TextHi, maxLines = 3)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(ok, onOk, focusRequester = fr, primary = true)
                Button("Annuler", onCancel)
            }
        }
    }
}

private val hm = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
fun fmtTime(ms: Long): String = hm.format(Instant.ofEpochMilli(ms))
fun fmtDur(ms: Long): String {
    val s = ms / 1000; val h = s / 3600; val m = (s % 3600) / 60; val x = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, x) else "%d:%02d".format(m, x)
}

private fun Modifier.androidx_keys(fm: androidx.compose.ui.focus.FocusManager): Modifier =
    this.onPreviewKeyEvent { ev ->
        if (ev.type != androidx.compose.ui.input.key.KeyEventType.KeyDown) false
        else when (ev.key) {
            androidx.compose.ui.input.key.Key.DirectionUp -> { fm.moveFocus(androidx.compose.ui.focus.FocusDirection.Up); true }
            androidx.compose.ui.input.key.Key.DirectionDown -> { fm.moveFocus(androidx.compose.ui.focus.FocusDirection.Down); true }
            else -> false
        }
    }
