package com.trashtv.light.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.trashtv.light.data.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.ZonedDateTime

// ---------------------------------------------------------------- Connexion
@Composable
fun LoginScreen(repo: Repo) {
    val draft = remember { repo.prefs.loadDraft() }
    var type by remember { mutableStateOf(draft?.type ?: "XTREAM") }
    var server by remember { mutableStateOf(draft?.server ?: "") }
    var user by remember { mutableStateOf(draft?.user ?: "") }
    var pass by remember { mutableStateOf(draft?.pass ?: "") }
    var m3u by remember { mutableStateOf(draft?.m3u ?: "") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 220.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row { T("TrashTV ", 30, TextHi, FontWeight.Bold); T("Light", 30, Accent, FontWeight.Bold) }
        T("Connectez votre abonnement", 16, TextLo)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Chip("Xtream Codes", type == "XTREAM", { type = "XTREAM" }, { type = "XTREAM" })
            Chip("Lien M3U", type == "M3U", { type = "M3U" }, { type = "M3U" })
        }
        if (type == "XTREAM") {
            Field(server, { server = it }, "Serveur (ex. http://exemple.tv:8080)")
            Field(user, { user = it }, "Utilisateur")
            Field(pass, { pass = it }, "Mot de passe", password = true)
        } else {
            Field(m3u, { m3u = it }, "URL de la playlist M3U")
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Button(if (busy) "Connexion…" else "Se connecter", {
                if (!busy) {
                    busy = true; err = null
                    scope.launch { err = repo.login(type, server, user, pass, m3u); busy = false }
                }
            }, primary = true)
            err?.let { T(it, 16, Warn, maxLines = 2, modifier = Modifier.weight(1f)) }
        }
    }
}

@Composable
fun LoadingScreen(msg: String) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        T(msg, 22, TextHi)
        Spacer(Modifier.height(10.dp))
        T("Premier chargement, cela peut prendre une minute.", 15, TextLo)
    }
}

@Composable
fun ErrorScreen(repo: Repo, msg: String?) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        T(msg ?: "Aucun contenu trouvé pour ce compte.", 20, Warn, maxLines = 3)
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button("Réessayer", { repo.refresh() }, primary = true)
            Button("Changer de compte", { repo.logout() })
        }
    }
}

// ---------------------------------------------------------------- Accueil
@Composable
fun HomeScreen(repo: Repo, vm: UiVm) {
    val dao = repo.dao
    val cont by remember { repo.continueList() }.collectAsState(emptyList())
    val recent by remember { repo.recentLive() }.collectAsState(emptyList())
    val fl by remember { repo.favs("LIVE") }.collectAsState(emptyList())
    val fv by remember { repo.favs("VOD") }.collectAsState(emptyList())
    val fs by remember { repo.favs("SERIES") }.collectAsState(emptyList())
    val newV by remember { repo.latest("VOD") }.collectAsState(emptyList())
    val newS by remember { repo.latest("SERIES") }.collectAsState(emptyList())
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    val scope = rememberCoroutineScope()
    val epgMsg by repo.epgMsg.collectAsState()

    if (cont.isEmpty() && recent.isEmpty() && fl.isEmpty() && fv.isEmpty() && fs.isEmpty() && newV.isEmpty() && newS.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(80.dp), verticalArrangement = Arrangement.Center) {
            val kidsOn = repo.kids.value
            T(if (kidsOn) "Mode Kids" else "Bienvenue", 30, TextHi, FontWeight.Light)
            Spacer(Modifier.height(10.dp))
            if (kidsOn) { T("Aucun contenu Kids pour l'instant. Quittez ce mode, puis choisissez les catégories dans Réglages > Mode Kids.", 18, TextLo, maxLines = 3); return@Column }
            T("Ici apparaîtront vos lectures en cours et vos favoris.", 18, TextLo)
            T("Allez dans Live, Films ou Séries. L'étoile à droite d'une chaîne l'ajoute aux favoris.", 18, TextLo)
        }
        return
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 50.dp, vertical = 10.dp)) {
        if (cont.isNotEmpty()) item {
            Section("Reprendre") {
                items(cont, key = { it.id }) { p ->
                    PosterCard(p.title, p.sub ?: remaining(p), p.poster, if (p.dur > 0) p.pos.toFloat() / p.dur else null,
                        { vm.play = PlayReq(p.id, p.kind, p.title, p.sub, p.poster, p.url, (p.pos - 3000).coerceAtLeast(0)) },
                        { confirm = "Retirer « ${p.title} » de « Reprendre » ?" to { scope.launch { dao.delProg(p.id) } } })
                }
            }
        }
        if (fl.isNotEmpty()) item {
            Section("Chaînes favorites") {
                items(fl, key = { it.id }) { c ->
                    ChannelCard(c.name, c.icon, null, { vm.play = repo.liveReq(c, fl) },
                        { confirm = "Retirer « ${c.name} » des favoris ?" to { scope.launch { repo.toggleFav(c.id, true) } } })
                }
            }
        }
        if (fv.isNotEmpty()) item {
            Section("Films favoris") {
                items(fv, key = { it.id }) { m ->
                    PosterCard(m.name, null, m.icon, null, { vm.detail = m },
                        { confirm = "Retirer « ${m.name} » des favoris ?" to { scope.launch { repo.toggleFav(m.id, true) } } })
                }
            }
        }
        if (fs.isNotEmpty()) item {
            Section("Séries favorites") {
                items(fs, key = { it.id }) { m ->
                    PosterCard(m.name, null, m.icon, null, { vm.detail = m },
                        { confirm = "Retirer « ${m.name} » des favoris ?" to { scope.launch { repo.toggleFav(m.id, true) } } })
                }
            }
        }
        if (newV.isNotEmpty()) item {
            Section("Derniers films ajoutés") {
                items(newV, key = { "nv" + it.id }) { m -> PosterCard(m.name, m.rating?.takeIf { it.isNotBlank() && it != "0" }?.let { "★ $it" }, m.icon, null, { vm.detail = m }) }
            }
        }
        if (newS.isNotEmpty()) item {
            Section("Dernières séries") {
                items(newS, key = { "ns" + it.id }) { m -> PosterCard(m.name, m.rating?.takeIf { it.isNotBlank() && it != "0" }?.let { "★ $it" }, m.icon, null, { vm.detail = m }) }
            }
        }
        if (recent.isNotEmpty()) item {
            Section("Dernières chaînes regardées") {
                items(recent, key = { it.id }) { p ->
                    ChannelCard(p.title, p.poster, null, { vm.play = PlayReq(p.id.removePrefix("K~"), "LIVE", p.title, null, p.poster, p.url) },
                        { confirm = "Retirer « ${p.title} » de l'historique ?" to { scope.launch { dao.delProg(p.id) } } })
                }
            }
        }
        epgMsg?.let { item { T(it, 13, TextLo, modifier = Modifier.padding(top = 8.dp)) } }
    }
    confirm?.let { (txt, act) -> ConfirmDialog(txt, "Retirer", { act(); confirm = null }, { confirm = null }) }
}

private fun remaining(p: Prog): String? {
    if (p.dur <= 0) return null
    val min = ((p.dur - p.pos) / 60000).toInt()
    return if (min >= 60) "${min / 60} h ${min % 60} min restantes" else "$min min restantes"
}

// ---------------------------------------------------------------- Live
@Composable
fun LiveScreen(repo: Repo, vm: UiVm) {
    val cats by remember { repo.cats("LIVE") }.collectAsState(emptyList())
    val favIds by remember { repo.favIds() }.collectAsState(emptyList())
    val favSet = remember(favIds) { favIds.toHashSet() }
    val options = remember(cats) { listOf("__fav" to "★ Favoris") + cats.filter { !it.hidden }.map { it.rid to it.name } }
    val sel = options.firstOrNull { it.first == vm.liveCat }?.first
        ?: if (favIds.any { it.startsWith("L:") }) "__fav" else options.getOrNull(1)?.first ?: "__fav"
    val rawItems by remember(sel) { if (sel == "__fav") repo.favs("LIVE") else repo.dao.items("LIVE", sel) }.collectAsState(emptyList())
    val items = remember(rawItems, sel) { if (sel == "__fav") rawItems else repo.kidKeep("LIVE", sel, rawItems) }
    var now by remember { mutableStateOf<Map<String, Epg>>(emptyMap()) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(sel, items.size) { while (true) { now = repo.nowMap(sel); delay(60_000) } }

    Row(Modifier.fillMaxSize().padding(horizontal = 56.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        CatList(options, sel, { vm.liveCat = it }, Modifier.fillMaxHeight())
        LazyColumn(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
            if (items.isEmpty()) item { T(if (sel == "__fav") "Aucun favori. Sur une chaîne, flèche droite puis OK sur l'étoile pour l'ajouter." else "Aucune chaîne.", 16, TextLo, maxLines = 3) }
            items(items, key = { it.id }) { ch ->
                val e = ch.epgId?.let { now[it] }
                val fav = ch.id in favSet
                val toggle: () -> Unit = { scope.launch { repo.toggleFav(ch.id, fav) } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tile({ vm.play = repo.liveReq(ch, items) }, Modifier.weight(1f).height(62.dp), toggle, scale = 1.015f) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        T(Tnt.dial(ch)?.toString() ?: "", 15, TextLo, modifier = Modifier.width(42.dp))
                        Img(ch.icon, Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)), ch.name, 96, 96, fit = true)
                        Column(Modifier.weight(1f)) {
                            T(ch.name, 16, TextHi, FontWeight.SemiBold)
                            if (e != null) T("${e.title} · ${fmtTime(e.start)} – ${fmtTime(e.stop)}", 13, TextLo)
                        }
                        if (e != null) Bar(((System.currentTimeMillis() - e.start).toFloat() / (e.stop - e.start)), Modifier.width(140.dp))
                    }
                }
                // Étoile à part : flèche droite puis OK, quelle que soit la télécommande
                Tile(toggle, Modifier.size(62.dp), scale = 1.05f) {
                    T(if (fav) "★" else "☆", 24, if (fav) Warn else TextLo, modifier = Modifier.align(Alignment.Center))
                }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Programme TV
private fun windowRange(w: Int): Pair<Long, Long> {
    val z = ZoneId.systemDefault()
    val n = ZonedDateTime.now(z)
    val day = n.toLocalDate()
    fun ms(t: java.time.LocalDateTime) = t.atZone(z).toInstant().toEpochMilli()
    return when (w) {
        0 -> n.toInstant().toEpochMilli() to n.plusHours(4).toInstant().toEpochMilli()
        1 -> ms(day.atTime(9, 0)) to ms(day.atTime(18, 0))
        2 -> ms(day.atTime(20, 0)) to ms(day.plusDays(1).atStartOfDay())
        else -> ms(day.plusDays(1).atTime(20, 0)) to ms(day.plusDays(2).atStartOfDay())
    }
}

@Composable
fun GuideScreen(repo: Repo, vm: UiVm) {
    val cats by remember { repo.cats("LIVE") }.collectAsState(emptyList())
    val favIds by remember { repo.favIds() }.collectAsState(emptyList())
    val options = remember(cats) { listOf("__fav" to "★ Favoris") + cats.filter { !it.hidden }.map { it.rid to it.name } }
    val sel = options.firstOrNull { it.first == vm.guideCat }?.first
        ?: if (favIds.any { it.startsWith("L:") }) "__fav" else options.getOrNull(1)?.first ?: "__fav"
    val rawItems by remember(sel) { if (sel == "__fav") repo.favs("LIVE") else repo.dao.items("LIVE", sel) }.collectAsState(emptyList())
    val items = remember(rawItems, sel) { if (sel == "__fav") rawItems else repo.kidKeep("LIVE", sel, rawItems) }
    val win = vm.guideWin
    val (from, to) = remember(win) { windowRange(win) }
    var data by remember { mutableStateOf<Map<String, List<Epg>>>(emptyMap()) }
    LaunchedEffect(sel, win, items.size) { data = repo.range(sel, from, to) }
    val nowMs = System.currentTimeMillis()

    Column(Modifier.fillMaxSize().padding(horizontal = 56.dp, vertical = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf("Maintenant", "En journée", "Ce soir", "Demain soir").forEachIndexed { i, t -> Chip(t, win == i, { vm.guideWin = i }, { vm.guideWin = i }) }
        }
        Spacer(Modifier.height(10.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(options, key = { it.first }) { (id, name) -> Chip(name, id == sel, { vm.guideCat = id }, { vm.guideCat = id }) }
        }
        Spacer(Modifier.height(12.dp))
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items, key = { it.id }) { ch ->
                val progs = ch.epgId?.let { data[it] }.orEmpty()
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Tile({ vm.play = repo.liveReq(ch, items) }, Modifier.width(190.dp).height(62.dp), scale = 1.0f) {
                        Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Img(ch.icon, Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)), ch.name, 96, 96, fit = true)
                            T(ch.name, 14, TextHi, FontWeight.SemiBold)
                        }
                    }
                    if (progs.isEmpty()) T("Pas d'infos de programme", 14, TextLo)
                    else LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(progs, key = { it.id }) { p ->
                            val isNow = p.start <= nowMs && p.stop > nowMs
                            val w = (((p.stop - p.start) / 60000f) * 4f).coerceIn(150f, 420f).dp
                            Tile({ vm.play = repo.liveReq(ch, items) }, Modifier.width(w).height(62.dp), base = if (isNow) androidx.compose.ui.graphics.Color(0xFF1B2A2B) else Surf, scale = 1.0f) {
                                Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
                                    T("${fmtTime(p.start)} – ${fmtTime(p.stop)}", 12, if (isNow) Accent else TextLo)
                                    T(p.title, 14, TextHi, FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
