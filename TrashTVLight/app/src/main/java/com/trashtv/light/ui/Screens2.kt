package com.trashtv.light.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.trashtv.light.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------------------------------------------------------------- Films / Séries
@Composable
fun BrowseScreen(repo: Repo, vm: UiVm, kind: String) {
    val isVod = kind == "VOD"
    val cats by remember(kind) { repo.cats(kind) }.collectAsState(emptyList())
    val options = remember(cats) { listOf("__fav" to "★ Favoris") + cats.filter { !it.hidden }.map { it.rid to it.name } }
    val saved = if (isVod) vm.movieCat else vm.seriesCat
    val sel = options.firstOrNull { it.first == saved }?.first ?: options.getOrNull(1)?.first ?: "__fav"
    val q = if (isVod) vm.movieQ else vm.seriesQ
    val listed by remember(kind, sel) {
        if (sel == "__fav") repo.favs(kind) else repo.dao.items(kind, sel)
    }.collectAsState(emptyList())
    // Recherche : l'index des titres n'est chargé que pendant qu'on cherche, puis filtré à chaque frappe
    var editing by remember { mutableStateOf(false) }
    val wanted = editing || q.isNotBlank()
    val index by produceState<List<Search.Entry>?>(null, kind, wanted) {
        if (wanted) repo.searchIndex(kind).collect { value = it } else value = null
    }
    val found by produceState<Pair<String, List<Item>>?>(null, index, q) {
        val i = index
        if (i == null || q.isBlank()) { value = null; return@produceState }
        delay(150)
        value = q to withContext(Dispatchers.Default) { Search.find(i, q) }
    }
    val raw = if (q.isBlank()) listed else found?.second ?: emptyList()
    var sort by remember(kind) { mutableIntStateOf(repo.prefs.sortOf(kind)) }
    val base = remember(raw, sel, q) { if (q.isBlank() && sel != "__fav") repo.kidKeep(kind, sel, raw) else raw }
    val items = remember(base, sort) {
        if (sort == 0) {
            val col = java.text.Collator.getInstance(java.util.Locale.FRENCH).apply { strength = java.text.Collator.PRIMARY }
            base.sortedWith(compareBy(col) { it.name.trimStart { c -> !c.isLetterOrDigit() } })
        } else base.sortedByDescending { it.added }
    }
    val field = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val setQ = { s: String -> if (isVod) vm.movieQ = s else vm.seriesQ = s }

    Row(Modifier.fillMaxSize().padding(horizontal = 56.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        CatList(options, sel, { if (isVod) vm.movieCat = it else vm.seriesCat = it; setQ("") }, Modifier.fillMaxHeight(),
            header = {
                item(key = "__search") {
                    if (editing) {
                        var had by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) { runCatching { field.requestFocus() }; keyboard?.show() }
                        Field(q, { setQ(it) }, "Titre à rechercher",
                            modifier = Modifier.onFocusChanged { if (it.hasFocus) had = true else if (had) editing = false },
                            focusRequester = field,
                            onSearch = { keyboard?.hide(); focus.moveFocus(FocusDirection.Right) })
                    } else Tile({ editing = true }, Modifier.fillMaxWidth(), scale = 1.0f) {
                        T(if (q.isBlank()) "🔍 Rechercher…" else "🔍 $q", 16, if (q.isBlank()) TextLo else TextHi,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp))
                    }
                }
            })
        LazyVerticalGrid(GridCells.Adaptive(PosterW), Modifier.weight(1f).fillMaxHeight(),
            contentPadding = PaddingValues(vertical = 12.dp, horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "__sort") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    T("Trier :", 15, TextLo)
                    Chip("A → Z", sort == 0, { sort = 0; repo.prefs.setSort(kind, 0) })
                    Chip("Plus récents", sort == 1, { sort = 1; repo.prefs.setSort(kind, 1) })
                    if (q.isNotBlank()) {
                        Spacer(Modifier.width(16.dp))
                        Button("Effacer", { setQ("") })
                        T("« $q »", 16, TextHi, FontWeight.SemiBold)
                    }
                }
            }
            if (items.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                T(if (q.isNotBlank()) (if (found?.first == q) "Aucun résultat." else "Recherche…") else if (sel == "__fav") "Aucun favori pour l'instant." else "Vide.", 16, TextLo)
            }
            items(items, key = { it.id }) { m ->
                PosterCard(m.name, m.rating?.takeIf { it.isNotBlank() && it != "0" }?.let { "★ $it" }, m.icon, null, { vm.detail = m })
            }
        }
    }
}

// ---------------------------------------------------------------- Fiche
@Composable
fun DetailScreen(repo: Repo, vm: UiVm, item: Item) {
    val isSeries = item.kind == "SERIES"
    val scope = rememberCoroutineScope()
    val favIds by remember { repo.favIds() }.collectAsState(emptyList())
    val isFav = item.id in favIds
    var meta by remember(item.id) { mutableStateOf<Meta?>(null) }
    var info by remember(item.id) { mutableStateOf<SeriesInfo?>(null) }
    var season by remember(item.id) { mutableIntStateOf(-1) }
    val prog by remember(item.id) { repo.prog(item.id) }.collectAsState(null)
    val epProgs by remember(item.id) { repo.progLike("E:${item.rid}:%") }.collectAsState(emptyList())
    val fr = remember { FocusRequester() }

    LaunchedEffect(item.id) {
        if (isSeries) info = repo.seriesInfo(item.rid).also { i -> if (i != null && season < 0) season = i.seasons.keys.firstOrNull() ?: 0 }
        else meta = repo.vodMeta(item.rid)
    }
    LaunchedEffect(Unit) { delay(120); runCatching { fr.requestFocus() } }

    val m = if (isSeries) info?.meta else meta
    val resume: Prog? = if (isSeries) epProgs.filter { !it.done && it.pos > 5000 }.maxByOrNull { it.updated } else prog?.takeIf { !it.done && it.pos > 5000 }
    val hasProg = if (isSeries) epProgs.isNotEmpty() else prog != null

    fun playEp(ep: Ep) {
        val p = epProgs.firstOrNull { it.id == repo.pid("E:${item.rid}:${ep.id}") }
        vm.play = PlayReq("E:${item.rid}:${ep.id}", "EP", item.name, "S${ep.season}E${ep.num} · ${ep.title}", item.icon,
            repo.episodeUrl(ep), if (p != null && !p.done) (p.pos - 3000).coerceAtLeast(0) else 0)
    }

    Row(Modifier.fillMaxSize().padding(horizontal = 70.dp, vertical = 30.dp), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
        Img(item.icon, Modifier.size(250.dp, 375.dp).clip(RoundedCornerShape(12.dp)), item.name, 500, 750)
        LazyColumn(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item { T(item.name, 38, TextHi, FontWeight.Light, 2) }
            item {
                val bits = listOfNotNull(item.rating?.takeIf { it.isNotBlank() && it != "0" }?.let { "★ $it" }, m?.year, m?.genre, m?.duration)
                if (bits.isNotEmpty()) T(bits.joinToString("   "), 15, TextLo, modifier = Modifier.padding(vertical = 6.dp))
            }
            item { m?.plot?.let { T(it, 16, androidx.compose.ui.graphics.Color(0xFFC3CAD0), maxLines = 5, modifier = Modifier.padding(bottom = 12.dp)) } }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 14.dp)) {
                    val label = when {
                        resume != null -> "▶ Reprendre" + (resume.sub?.let { " · ${it.substringBefore(" ·")}" } ?: "")
                        else -> "▶ Lire"
                    }
                    Button(label, {
                        if (resume != null) vm.play = PlayReq(resume.id, resume.kind, resume.title, resume.sub, resume.poster, resume.url, (resume.pos - 3000).coerceAtLeast(0))
                        else if (isSeries) info?.seasons?.values?.firstOrNull()?.firstOrNull()?.let { playEp(it) }
                        else vm.play = PlayReq(item.id, "VOD", item.name, null, item.icon, repo.urlOf(item))
                    }, focusRequester = fr, primary = true)
                    Button(if (isFav) "★ Retirer des favoris" else "☆ Ajouter aux favoris", { scope.launch { repo.toggleFav(item.id, isFav) } })
                    if (hasProg) Button("Effacer la progression", {
                        scope.launch { if (isSeries) repo.delProgLike("E:${item.rid}:%") else repo.delProg(item.id) }
                    })
                }
            }
            if (isSeries) {
                val seasons = info?.seasons.orEmpty()
                if (info == null) item { T("Chargement des épisodes…", 15, TextLo) }
                else if (seasons.isEmpty()) item { T("Aucun épisode disponible.", 15, TextLo) }
                else {
                    item {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                            items(seasons.keys.toList()) { s -> Chip("Saison $s", s == season, { season = s }, { season = s }) }
                        }
                    }
                    items(seasons[season].orEmpty(), key = { it.id }) { ep ->
                        val p = epProgs.firstOrNull { it.id == repo.pid("E:${item.rid}:${ep.id}") }
                        Tile({ playEp(ep) }, Modifier.fillMaxWidth().height(54.dp), scale = 1.01f) {
                            Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                T("E${ep.num}", 14, TextLo, modifier = Modifier.width(46.dp))
                                T(ep.title, 15, TextHi, modifier = Modifier.weight(1f))
                                if (p?.done == true) T("✓ Vu", 13, Accent)
                                else if (ep.durSec > 0) T("${ep.durSec / 60} min", 13, TextLo)
                            }
                            if (p != null && !p.done && p.dur > 0) Bar(p.pos.toFloat() / p.dur, Modifier.align(Alignment.BottomStart))
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Réglages
private val KINDS = listOf("LIVE" to "Live", "VOD" to "Films", "SERIES" to "Séries")

@Composable
fun SettingsScreen(repo: Repo) {
    val p = repo.prefs
    var page by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    var liveFmt by remember { mutableStateOf(p.liveFmt) }
    var buffer by remember { mutableIntStateOf(p.bufferSec) }
    var resize by remember { mutableIntStateOf(p.resize) }
    var audio by remember { mutableStateOf(p.audioLang) }
    var sub by remember { mutableStateOf(p.subLang) }
    var logout by remember { mutableStateOf(false) }
    val syncMsg by repo.syncMsg.collectAsState()
    val epgMsg by repo.epgMsg.collectAsState()
    val err by repo.error.collectAsState()
    androidx.activity.compose.BackHandler(page != 0) { page = 0 }

    if (page == 1) { HidePage(repo); return }
    if (page == 2) { KidsPage(repo); return }

    fun <V> cycle(list: List<V>, cur: V): V = list[(list.indexOf(cur) + 1).mod(list.size)]
    val langs = listOf("fr", "en", "es", "de", "it", "pt", "ar", "")
    val langName = { l: String -> when (l) { "fr" -> "Français"; "en" -> "Anglais"; "es" -> "Espagnol"; "de" -> "Allemand"; "it" -> "Italien"; "pt" -> "Portugais"; "ar" -> "Arabe"; else -> "Automatique" } }
    val a = repo.account.value
    val last = p.lastSync.let { if (it == 0L) "jamais" else "${(System.currentTimeMillis() - it) / 60000 / 60} h" }

    @Composable fun Row2(label: String, value: String, onClick: () -> Unit, first: Boolean = false) {
        Tile(onClick, Modifier.fillMaxWidth().height(56.dp), scale = 1.01f) {
            Row(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                T(label, 17, TextHi, modifier = Modifier.weight(1f))
                T(value, 16, Accent)
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 150.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { Row2("Masquer des catégories", "Choisir ›", { page = 1 }) }
        item { Row2("Mode Kids : catégories autorisées", "${p.kidsCats().size + (if (p.kidsItems().isEmpty()) 0 else 1)} réglage(s) ›", { page = 2 }) }
        item { Row2("Actualiser les données", when { syncMsg != null -> syncMsg!!; epgMsg != null -> "Guide en cours…"; err != null -> "Erreur"; else -> "Dernière : il y a $last" }, { repo.refresh() }) }
        item { Row2("Format du flux en direct", if (liveFmt == "ts") "TS (rapide)" else "HLS (m3u8)", { liveFmt = cycle(listOf("ts", "m3u8"), liveFmt); p.liveFmt = liveFmt }) }
        item { Row2("Mémoire tampon", "$buffer s", { buffer = cycle(listOf(10, 25, 60), buffer); p.bufferSec = buffer }) }
        item { Row2("Format d'image par défaut", listOf("Ajusté", "Zoom", "Étiré")[resize], { resize = (resize + 1) % 3; p.resize = resize }) }
        item { Row2("Langue audio préférée", langName(audio), { audio = cycle(langs, audio); p.audioLang = audio }) }
        item { Row2("Sous-titres", if (sub.isEmpty()) "Désactivés" else langName(sub), { sub = cycle(listOf("", "fr", "en"), sub); p.subLang = sub }) }
        item { Row2("Changer de compte", if (a?.isXtream == true) "Xtream · ${a.server.removePrefix("http://").take(24)} ›" else "Lien M3U ›", { logout = true }) }
        item { T("Les changements de lecture s'appliquent au prochain flux lancé.", 13, TextLo, modifier = Modifier.padding(top = 10.dp)) }
    }
    if (logout) ConfirmDialog("Se déconnecter ? Favoris et progression seront effacés.", "Changer de compte", { logout = false; repo.logout() }, { logout = false })
}

@Composable
private fun HidePage(repo: Repo) {
    var kind by remember { mutableStateOf("LIVE") }
    val cats by remember(kind) { repo.dao.cats(kind) }.collectAsState(emptyList())
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(120); runCatching { first.requestFocus() } }
    Column(Modifier.fillMaxSize().padding(horizontal = 150.dp, vertical = 8.dp)) {
        T("Masquer des catégories", 22, TextHi, FontWeight.SemiBold)
        T("Une catégorie masquée disparaît de Live, Programme, Films et Séries.", 14, TextLo, modifier = Modifier.padding(bottom = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 10.dp)) {
            KINDS.forEachIndexed { i, (k, n) -> Chip(n, k == kind, { kind = k }, { kind = k }, if (i == 0) first else null) }
            Button("Tout masquer", { scope.launch { repo.dao.setAllHidden(kind, true) } })
            Button("Tout afficher", { scope.launch { repo.dao.setAllHidden(kind, false) } })
        }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(cats, key = { it.rid }) { c ->
                Tile({ scope.launch { repo.dao.setHidden(kind, c.rid, !c.hidden) } }, Modifier.fillMaxWidth().height(50.dp), scale = 1.01f) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                        T(c.name, 16, if (c.hidden) TextLo else TextHi, modifier = Modifier.weight(1f))
                        T(if (c.hidden) "Masquée" else "Visible", 14, if (c.hidden) Warn else Accent)
                    }
                }
            }
        }
    }
}

@Composable
private fun KidsPage(repo: Repo) {
    var kind by remember { mutableStateOf("LIVE") }
    val cats by remember(kind) { repo.dao.cats(kind) }.collectAsState(emptyList())
    var whole by remember { mutableStateOf(repo.prefs.kidsCats()) }
    var picks by remember { mutableStateOf(repo.prefs.kidsItems()) }
    var picker by remember { mutableStateOf<Cat?>(null) }
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    androidx.activity.compose.BackHandler(picker != null) { picker = null; whole = repo.prefs.kidsCats(); picks = repo.prefs.kidsItems() }
    picker?.let { KidsPicker(repo, kind, it); return }
    LaunchedEffect(Unit) { delay(120); runCatching { first.requestFocus() } }
    Column(Modifier.fillMaxSize().padding(horizontal = 150.dp, vertical = 8.dp)) {
        T("Mode Kids : contenus autorisés", 22, TextHi, FontWeight.SemiBold)
        T("Ouvrez une catégorie pour cocher toute la catégorie, ou seulement certaines chaînes ou certains titres.", 14, TextLo, maxLines = 2, modifier = Modifier.padding(bottom = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 10.dp)) {
            KINDS.forEachIndexed { i, (k, n) -> Chip(n, k == kind, { kind = k }, { kind = k }, if (i == 0) first else null) }
            Button("Pré-cocher selon les noms", { scope.launch { repo.suggestKids(); whole = repo.prefs.kidsCats() } })
            Button("Tout décocher", { repo.prefs.setKidsCats(emptySet()); repo.prefs.setKidsItems(emptySet()); whole = emptySet(); picks = emptySet() })
        }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(cats, key = { it.rid }) { c ->
                val all = "$kind|${c.rid}" in whole
                val n = picks.count { e -> e.split('|', limit = 3).let { it.size == 3 && it[0] == kind && it[2] == c.rid } }
                Tile({ picker = c }, Modifier.fillMaxWidth().height(50.dp), scale = 1.01f) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                        T(c.name, 16, if (all || n > 0) TextHi else TextLo, modifier = Modifier.weight(1f))
                        T(when { all -> "✓ Toute la catégorie ›"; n > 0 -> "$n choisi(s) ›"; else -> "—  ›" }, 14, if (all || n > 0) Accent else TextLo)
                    }
                }
            }
        }
    }
}

@Composable
private fun KidsPicker(repo: Repo, kind: String, cat: Cat) {
    val list by remember { repo.dao.items(kind, cat.rid) }.collectAsState(emptyList())
    var whole by remember { mutableStateOf("$kind|${cat.rid}" in repo.prefs.kidsCats()) }
    var picks by remember {
        mutableStateOf(repo.prefs.kidsItems().filter { e -> e.split('|', limit = 3).let { it.size == 3 && it[0] == kind && it[2] == cat.rid } }.toSet())
    }
    val first = remember { FocusRequester() }
    fun entry(i: Item) = "$kind|${i.id}|${cat.rid}"
    fun save() {
        val key = "$kind|${cat.rid}"
        repo.prefs.setKidsCats(if (whole) repo.prefs.kidsCats() + key else repo.prefs.kidsCats() - key)
        val others = repo.prefs.kidsItems().filterNot { e -> e.split('|', limit = 3).let { it.size == 3 && it[0] == kind && it[2] == cat.rid } }
        repo.prefs.setKidsItems((others + (if (whole) emptySet() else picks)).toSet())
    }
    LaunchedEffect(Unit) { delay(120); runCatching { first.requestFocus() } }
    Column(Modifier.fillMaxSize().padding(horizontal = 150.dp, vertical = 8.dp)) {
        T(cat.name, 22, TextHi, FontWeight.SemiBold)
        T("${list.size} éléments · cochez ceux qui sont autorisés en mode Kids.", 14, TextLo, modifier = Modifier.padding(bottom = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 10.dp)) {
            Button(if (whole) "✓ Toute la catégorie" else "Autoriser toute la catégorie", { whole = !whole; picks = emptySet(); save() }, focusRequester = first, primary = whole)
            Button("Tout décocher", { whole = false; picks = emptySet(); save() })
            Button("Tout cocher (un par un)", { whole = false; picks = list.map { entry(it) }.toSet(); save() })
        }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(list, key = { it.id }) { it2 ->
                val on = whole || entry(it2) in picks
                Tile({
                    if (whole) { whole = false; picks = list.filter { x -> x.id != it2.id }.map { x -> entry(x) }.toSet() }
                    else picks = if (on) picks - entry(it2) else picks + entry(it2)
                    save()
                }, Modifier.fillMaxWidth().height(50.dp), scale = 1.01f) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                        T(it2.name, 16, if (on) TextHi else TextLo, modifier = Modifier.weight(1f))
                        T(if (on) "✓" else "—", 16, if (on) Accent else TextLo)
                    }
                }
            }
        }
    }
}
