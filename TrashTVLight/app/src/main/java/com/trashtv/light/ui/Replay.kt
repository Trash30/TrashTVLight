package com.trashtv.light.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.trashtv.light.data.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.FRENCH)
private fun dayOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

@Composable
fun ReplayScreen(repo: Repo, vm: UiVm) {
    val all by remember { repo.dao.replayChannels() }.collectAsState(null)
    val favIds by remember { repo.favIds() }.collectAsState(emptyList())
    val list = all ?: return
    if (list.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(80.dp), verticalArrangement = Arrangement.Center) {
            T("Aucune chaîne en replay", 28, TextHi, FontWeight.Light)
            Spacer(Modifier.height(10.dp))
            T("Votre abonnement n'annonce pas de replay, ou les données ne sont pas encore à jour (Réglages > Actualiser les données).", 17, TextLo, maxLines = 3)
        }
        return
    }
    // Chaînes favorites en tête
    val channels = remember(list, favIds) { list.sortedByDescending { it.id in favIds } }
    val ch = channels.firstOrNull { it.rid == vm.replayCh } ?: channels.first()
    var progs by remember { mutableStateOf<List<ReplayProg>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var day by remember { mutableStateOf<LocalDate?>(null) }
    LaunchedEffect(ch.id) {
        progs = null; failed = false
        val r = repo.replayList(ch)
        failed = r == null
        progs = r.orEmpty()
        day = r?.firstOrNull()?.let { dayOf(it.start) }
    }

    Row(Modifier.fillMaxSize().padding(horizontal = 56.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        CatList(channels.map { it.rid to ((if (it.id in favIds) "★ " else "") + it.name) }, ch.rid, { vm.replayCh = it }, Modifier.fillMaxHeight())
        Column(Modifier.weight(1f).fillMaxHeight()) {
            val l = progs
            if (l == null) T("Chargement des programmes…", 16, TextLo)
            else if (l.isEmpty()) T(if (failed) "Impossible de charger les programmes de cette chaîne." else "Aucun programme en replay sur cette chaîne.", 16, TextLo)
            else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(l.map { dayOf(it.start) }.distinct()) { d -> Chip(dayFmt.format(d), d == day, { day = d }, { day = d }) }
                }
                Spacer(Modifier.height(10.dp))
                LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(l.filter { dayOf(it.start) == day }, key = { it.start }) { p ->
                        Tile({ vm.play = repo.replayReq(ch, p) }, Modifier.fillMaxWidth().height(62.dp), scale = 1.01f) {
                            Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                T(fmtTime(p.start), 15, TextLo, modifier = Modifier.width(52.dp))
                                Column(Modifier.weight(1f)) {
                                    T(p.title, 16, TextHi, FontWeight.SemiBold)
                                    p.descr?.let { T(it, 13, TextLo) }
                                }
                                T("${(p.stop - p.start) / 60000} min", 13, TextLo)
                            }
                        }
                    }
                }
            }
        }
    }
}
