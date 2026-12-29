package com.trashtv.light.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.trashtv.light.data.Item
import com.trashtv.light.data.Repo
import com.trashtv.light.data.Tnt
import kotlinx.coroutines.delay

/** Liste des favoris par-dessus le direct (flèche gauche), ouverte sur la chaîne en cours. */
@Composable
fun BoxScope.FavPanel(repo: Repo, favs: List<Item>, current: String, onPick: (Item) -> Unit) {
    val start = favs.indexOfFirst { it.id == current }.coerceAtLeast(0)
    val state = rememberLazyListState((start - 3).coerceAtLeast(0))
    val focus = remember { FocusRequester() }
    LaunchedEffect(favs.isEmpty()) { delay(80); runCatching { focus.requestFocus() } }

    Column(Modifier.align(Alignment.CenterStart).fillMaxHeight().width(430.dp).background(Color(0xF00D1013)).padding(horizontal = 24.dp, vertical = 30.dp)) {
        T("★ FAVORIS", 12, TextLo, FontWeight.SemiBold, modifier = Modifier.padding(bottom = 10.dp))
        if (favs.isEmpty()) T("Aucune chaîne favorite. Appuyez sur ▶ pour ouvrir le menu et ajouter celle-ci.", 15, TextLo, maxLines = 3)
        LazyColumn(state = state, verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
            itemsIndexed(favs, key = { _, c -> c.id }) { i, c ->
                var now by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(c.epgId) {
                    val t = System.currentTimeMillis()
                    now = c.epgId?.let { id -> repo.dao.nowNext(id, t).firstOrNull { it.start <= t }?.title }
                }
                Tile({ onPick(c) }, Modifier.fillMaxWidth(), selected = c.id == current, scale = 1.0f, focusRequester = if (i == start) focus else null) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        T(Tnt.dial(c)?.toString() ?: "", 15, TextLo, modifier = Modifier.width(30.dp))
                        Img(c.icon, Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)), c.name, 96, 96, fit = true)
                        Column(Modifier.weight(1f)) {
                            T(c.name, 15, TextHi, FontWeight.SemiBold)
                            now?.let { T(it, 12, TextLo) }
                        }
                    }
                }
            }
        }
    }
}
