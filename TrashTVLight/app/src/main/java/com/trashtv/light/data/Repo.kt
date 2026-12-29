package com.trashtv.light.data

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Xml
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

const val UA = "TrashTVLight/1.0"

// Au lancement, les données plus récentes que cela ne sont pas retéléchargées
private const val CONTENT_MAX_AGE = 12 * 3600_000L
private const val EPG_MAX_AGE = 4 * 3600_000L

data class PlayReq(
    val id: String,
    val kind: String,              // LIVE | VOD | EP
    val title: String,
    val sub: String?,
    val poster: String?,
    val url: String,
    val startMs: Long = 0,
    val zap: List<Item> = emptyList(),
    val epgId: String? = null,
)

data class Ep(val id: String, val title: String, val num: Int, val season: Int, val ext: String, val img: String?, val durSec: Int)
data class Meta(val plot: String?, val genre: String?, val year: String?, val rating: String?, val duration: String?)
data class SeriesInfo(val meta: Meta, val seasons: Map<Int, List<Ep>>)
/** Programme passé disponible en replay ; serverStart est l'heure de début telle que le serveur la donne. */
data class ReplayProg(val title: String, val descr: String?, val start: Long, val stop: Long, val serverStart: String)

private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf { it.isNotBlank() }

class Repo(private val ctx: Context) {
    // Migration 2 -> 3 : conserve favoris et progression
    private val addArchive = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("ALTER TABLE item ADD COLUMN archive INTEGER NOT NULL DEFAULT 0")
    }
    val db = Room.databaseBuilder(ctx, Db::class.java, "ttl.db").addMigrations(addArchive).fallbackToDestructiveMigration().build()
    val dao = db.dao()
    val prefs = Prefs(ctx)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val account = MutableStateFlow(prefs.loadAccount())
    val syncMsg = MutableStateFlow<String?>(null)
    val epgMsg = MutableStateFlow<String?>(null)
    val error = MutableStateFlow<String?>(null)
    private val mutex = Mutex()

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true).build()

    init {
        if (account.value != null) scope.launch {
            val content = dao.countOnce() == 0 || isOld(prefs.lastSync, CONTENT_MAX_AGE)
            if (content || isOld(prefs.lastEpg, EPG_MAX_AGE)) syncAll(contentToo = content)
        }
    }

    /** Une date dans le futur (horloge de la TV déréglée) compte comme périmée. */
    private fun isOld(t: Long, maxAge: Long) = System.currentTimeMillis() - t !in 0 until maxAge

    // ---------- URLs ----------
    private fun get(url: String): okhttp3.Response {
        val r = http.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute()
        if (!r.isSuccessful) { val c = r.code; r.close(); error("Erreur serveur HTTP $c") }
        return r
    }

    private fun normServer(s: String): String {
        var x = s.trim().trimEnd('/')
        if (!x.startsWith("http://") && !x.startsWith("https://")) x = "http://$x"
        return x
    }

    private fun api(a: Account, action: String? = null, extra: String = "") =
        "${a.server}/player_api.php?username=${Uri.encode(a.user)}&password=${Uri.encode(a.pass)}" + (action?.let { "&action=$it" } ?: "") + extra

    fun urlOf(i: Item): String {
        i.url?.let { return it }
        val a = account.value!!
        val u = Uri.encode(a.user); val p = Uri.encode(a.pass)
        return when (i.kind) {
            "LIVE" -> "${a.server}/live/$u/$p/${i.rid}.${prefs.liveFmt}"
            else -> "${a.server}/movie/$u/$p/${i.rid}.${i.ext ?: "mp4"}"
        }
    }

    fun episodeUrl(ep: Ep): String {
        val a = account.value!!
        return "${a.server}/series/${Uri.encode(a.user)}/${Uri.encode(a.pass)}/${ep.id}.${ep.ext}"
    }

    fun liveReq(i: Item, list: List<Item>) =
        PlayReq(i.id, "LIVE", i.name, null, i.icon, urlOf(i), 0, list, i.epgId)

    // ---------- Login ----------
    suspend fun login(type: String, server: String, user: String, pass: String, m3u: String): String? = withContext(Dispatchers.IO) {
        prefs.saveDraft(Account(type, server.trim(), user.trim(), pass.trim(), m3u.trim()))
        try {
            val a = if (type == "XTREAM") {
                require(server.isNotBlank() && user.isNotBlank() && pass.isNotBlank()) { "Remplissez tous les champs" }
                Account(type, normServer(server), user.trim(), pass.trim(), "")
            } else {
                require(m3u.isNotBlank()) { "Saisissez l'URL de la playlist" }
                Account(type, "", "", "", m3u.trim())
            }
            if (a.isXtream) {
                get(api(a)).use { r ->
                    val o = Json.parseToJsonElement(r.body!!.string()).jsonObject
                    val ui = o["user_info"]?.jsonObject ?: error("Réponse inattendue du serveur")
                    if (ui.s("auth") != "1") error("Identifiants refusés")
                    if (ui.s("status")?.equals("Active", true) == false) error("Abonnement : ${ui.s("status")}")
                }
            } else {
                get(a.m3u).use { r ->
                    val first = r.body!!.source().peek().readUtf8(64)
                    if (!first.contains("#EXTM3U")) error("Ce lien n'est pas une playlist M3U")
                }
            }
            db.clearAllTables()
            account.value = a   // avant saveAccount : une synchro de l'ancien compte ne peut plus écrire ses dates
            prefs.saveAccount(a)
            scope.launch { syncAll(true) }
            null
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
    }

    fun logout() {
        scope.launch {
            prefs.saveAccount(null)
            db.clearAllTables()
            account.value = null
        }
    }

    // ---------- Sync ----------
    fun refresh() { scope.launch { syncAll(true) } }

    private suspend fun syncAll(contentToo: Boolean) = mutex.withLock {
        val a = account.value ?: return
        error.value = null
        try {
            if (contentToo) {
                syncMsg.value = "Connexion…"
                val complete = if (a.isXtream) syncXtream(a) else syncM3u(a)
                if (complete && account.value == a) prefs.lastSync = System.currentTimeMillis()
            }
        } catch (e: Exception) {
            error.value = "Chargement impossible : ${e.message}"
        } finally { syncMsg.value = null }
        if (account.value != a) return   // compte changé entre-temps
        try {
            epgMsg.value = "Guide TV en cours de mise à jour…"
            prefs.lastEpg = 0   // guide interrompu en cours de route : à reprendre au prochain lancement
            syncEpg(a)
            if (account.value == a) prefs.lastEpg = System.currentTimeMillis()
        } catch (_: Exception) { } finally { epgMsg.value = null }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun streamArray(url: String, block: (JsonObject) -> Unit) {
        get(url).use { r ->
            Json.decodeToSequence(r.body!!.byteStream(), JsonObject.serializer()).forEach(block)
        }
    }

    /** Renvoie false si une réponse du serveur semble incomplète. */
    private suspend fun syncXtream(a: Account): Boolean {
        var complete = true
        val defs = listOf(
            Triple("LIVE", "get_live_categories", "get_live_streams") to "chaînes",
            Triple("VOD", "get_vod_categories", "get_vod_streams") to "films",
            Triple("SERIES", "get_series_categories", "get_series") to "séries",
        )
        for ((d, label) in defs) {
            val (kind, catAct, listAct) = d
            syncMsg.value = "Chargement des $label…"
            val hidden = dao.catsOnce(kind).filter { it.hidden }.map { it.rid }.toSet()
            val cats = ArrayList<Cat>()
            streamArray(api(a, catAct)) { o ->
                val id = o.s("category_id") ?: return@streamArray
                cats += Cat(kind, id, o.s("category_name") ?: id, id in hidden, cats.size)
            }
            val known = cats.map { it.rid }.toMutableSet()
            val oldCats = dao.catsOnce(kind)
            val oldIds = dao.itemIds(kind).toHashSet()
            val seen = HashSet<String>()
            dao.insCats(cats)
            val batch = ArrayList<Item>(1000)
            var n = 0
            val extra = ArrayList<Cat>()
            streamArray(api(a, listAct)) { o ->
                val name = o.s("name") ?: return@streamArray
                val cid = o.s("category_id") ?: "0"
                if (known.add(cid)) extra += Cat(kind, cid, "Autres", cid in hidden, 9999)
                val item = when (kind) {
                    "LIVE" -> { val sid = o.s("stream_id") ?: return@streamArray
                        Item("L:$sid", kind, sid, name, cid, o.s("stream_icon"), o.s("num")?.toIntOrNull() ?: ++n, o.s("epg_channel_id")?.lowercase(), null, null, null,
                            archive = if (o.s("tv_archive") == "1") (o.s("tv_archive_duration")?.toIntOrNull() ?: 1).coerceAtLeast(1) else 0) }
                    "VOD" -> { val sid = o.s("stream_id") ?: return@streamArray
                        Item("V:$sid", kind, sid, name, cid, o.s("stream_icon"), 0, null, null, o.s("container_extension"), o.s("rating"), o.s("added")?.toLongOrNull() ?: 0) }
                    else -> { val sid = o.s("series_id") ?: return@streamArray
                        Item("S:$sid", kind, sid, name, cid, o.s("cover"), 0, null, null, null, o.s("rating"), o.s("last_modified")?.toLongOrNull() ?: 0) }
                }
                batch += item; seen += item.id
                if (batch.size >= 1000) { runBlocking { dao.insItems(batch.toList()) }; batch.clear() }
            }
            if (batch.isNotEmpty()) dao.insItems(batch.toList())
            if (extra.isNotEmpty()) dao.insCats(extra)
            if (!purge(kind, oldIds, seen, oldCats, known)) complete = false
        }
        return complete
    }

    /** Supprime ce qui a disparu du serveur, une fois la mise à jour terminée avec succès. Renvoie false si la réponse semble incomplète. */
    private suspend fun purge(kind: String, oldIds: Set<String>, seen: Set<String>, oldCats: List<Cat>, newCatRids: Set<String>): Boolean {
        // Garde-fou : une réponse vide ou très réduite du serveur (erreur, limite de connexions…)
        // ne doit jamais vider le catalogue.
        // Vide sans catégorie ni ancien contenu : l'abonnement n'en propose simplement pas.
        if (seen.isEmpty()) return oldIds.isEmpty() && newCatRids.isEmpty()
        if (oldIds.size >= 50 && seen.size < oldIds.size / 2) return false
        (oldIds - seen).chunked(500).forEach { dao.delItemsByIds(it) }
        oldCats.filter { it.rid !in newCatRids }.forEach { dao.delCat(kind, it.rid) }
        return true
    }

    private suspend fun syncM3u(a: Account): Boolean {
        syncMsg.value = "Chargement de la playlist…"
        val hidden = HashSet<String>()
        for (k in listOf("LIVE", "VOD", "SERIES")) dao.catsOnce(k).filter { it.hidden }.forEach { hidden += "$k|${it.rid}" }
        val kinds = listOf("LIVE", "VOD", "SERIES")
        val oldCats = kinds.associateWith { dao.catsOnce(it) }
        val oldIds = kinds.associateWith { dao.itemIds(it).toHashSet() }
        val seen = HashSet<String>()
        val cats = LinkedHashMap<String, Cat>()
        val batch = ArrayList<Item>(1000)
        val attr = Regex("([\\w-]+)=\"([^\"]*)\"")
        var n = 0
        get(a.m3u).use { r ->
            BufferedReader(InputStreamReader(r.body!!.byteStream(), Charsets.UTF_8), 65536).use { br ->
                var pending: Triple<Map<String, String>, String, Boolean>? = null
                var epgUrl: String? = null
                var line = br.readLine()
                while (line != null) {
                    val t = line.trim()
                    if (t.startsWith("#EXTM3U")) {
                        val at = attr.findAll(t).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                        epgUrl = at["url-tvg"] ?: at["x-tvg-url"]
                    } else if (t.startsWith("#EXTINF")) {
                        val at = attr.findAll(t).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                        val name = t.substringAfterLast(',', "").trim().ifBlank { at["tvg-name"] ?: "?" }
                        pending = Triple(at, name, true)
                    } else if (t.isNotEmpty() && !t.startsWith("#") && pending != null) {
                        val (at, name, _) = pending
                        pending = null
                        val lower = t.lowercase()
                        val kind = when {
                            "/movie/" in lower || lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".avi") -> "VOD"
                            "/series/" in lower -> "VOD"
                            else -> "LIVE"
                        }
                        val group = at["group-title"]?.ifBlank { null } ?: "Autres"
                        val ck = "$kind|$group"
                        if (ck !in cats) cats[ck] = Cat(kind, group, group, ck in hidden, cats.size)
                        val id = (if (kind == "LIVE") "L:" else "V:") + "%08x%08x".format(t.hashCode(), name.hashCode())
                        seen += id
                        batch += Item(id, kind, id.substring(2), name, group, at["tvg-logo"]?.ifBlank { null },
                            if (kind == "LIVE") ++n else 0, (at["tvg-id"])?.lowercase()?.ifBlank { null }, t, null, null)
                        if (batch.size >= 1000) { dao.insItems(batch.toList()); batch.clear() }
                    }
                    line = br.readLine()
                }
                if (account.value == a) prefs.m3uEpg = epgUrl?.split(',')?.first()?.trim()?.ifBlank { null }
            }
        }
        if (batch.isNotEmpty()) dao.insItems(batch.toList())
        dao.insCats(cats.values.toList())
        return kinds.map { k -> purge(k, oldIds[k]!!, seen, oldCats[k]!!, cats.values.filter { it.kind == k }.map { it.rid }.toSet()) }.all { it }
    }

    // ---------- EPG ----------
    private fun parseTime(s: String): Long {
        val d = s.trim()
        val ldt = LocalDateTime.of(d.substring(0, 4).toInt(), d.substring(4, 6).toInt(), d.substring(6, 8).toInt(),
            d.substring(8, 10).toInt(), d.substring(10, 12).toInt(), d.substring(12, 14).toInt())
        var ep = ldt.toEpochSecond(ZoneOffset.UTC)
        val rest = d.substring(14).trim()
        if (rest.length >= 5 && (rest[0] == '+' || rest[0] == '-')) {
            val off = rest.substring(1, 3).toInt() * 3600 + rest.substring(3, 5).toInt() * 60
            ep -= if (rest[0] == '+') off else -off
        }
        return ep * 1000
    }

    private suspend fun syncEpg(a: Account) {
        val url = if (a.isXtream) "${a.server}/xmltv.php?username=${Uri.encode(a.user)}&password=${Uri.encode(a.pass)}" else (prefs.m3uEpg ?: return)
        val ids = dao.epgIds().toHashSet()
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        get(url).use { r ->
            var input: InputStream = BufferedInputStream(r.body!!.byteStream(), 65536)
            input.mark(2)
            val b0 = input.read(); val b1 = input.read(); input.reset()
            if (b0 == 0x1f && b1 == 0x8b) input = GZIPInputStream(input, 65536)
            val p = Xml.newPullParser()
            p.setInput(input, null)
            val batch = ArrayList<Epg>(2000)
            var first = true
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && p.name == "programme") {
                    val ch = p.getAttributeValue(null, "channel")?.lowercase()
                    val st = p.getAttributeValue(null, "start"); val sp = p.getAttributeValue(null, "stop")
                    var title: String? = null; var desc: String? = null
                    var depth = 1
                    while (depth > 0) {
                        ev = p.next()
                        if (ev == XmlPullParser.START_TAG) {
                            depth++
                            if (p.name == "title" && title == null) title = runCatching { p.nextText() }.getOrNull().also { depth-- }
                            else if (p.name == "desc" && desc == null) desc = runCatching { p.nextText() }.getOrNull().also { depth-- }
                        } else if (ev == XmlPullParser.END_TAG) depth--
                    }
                    if (ch != null && ch in ids && st != null && sp != null && title != null) {
                        val s = runCatching { parseTime(st) }.getOrNull(); val e = runCatching { parseTime(sp) }.getOrNull()
                        if (s != null && e != null && e > now - 2 * 3600_000L && s < now + 60 * 3600_000L) {
                            batch += Epg(0, ch, s, e, title, desc?.take(400))
                            if (batch.size >= 2000) {
                                if (first) { dao.delEpg(); first = false }
                                dao.insEpg(batch.toList()); batch.clear()
                            }
                        }
                    }
                }
                ev = p.next()
            }
            if (first) dao.delEpg()
            if (batch.isNotEmpty()) dao.insEpg(batch.toList())
        }
    }

    suspend fun nowMap(cid: String): Map<String, Epg> {
        val now = System.currentTimeMillis()
        val l = if (cid == "__fav") (if (kids.value) dao.nowFavK(now) else dao.nowFav(now)) else dao.nowCat(cid, now)
        return l.associateBy { it.epgId }
    }

    suspend fun range(cid: String, from: Long, to: Long): Map<String, List<Epg>> {
        val l = if (cid == "__fav") (if (kids.value) dao.rangeFavK(from, to) else dao.rangeFav(from, to)) else dao.rangeCat(cid, from, to)
        return l.distinctBy { it.epgId + it.start }.groupBy { it.epgId }
    }

    // ---------- Replay (Xtream) ----------
    /** Programmes terminés encore disponibles sur la chaîne, du plus récent au plus ancien. null = échec. */
    suspend fun replayList(ch: Item): List<ReplayProg>? = withContext(Dispatchers.IO) {
        val a = account.value ?: return@withContext null
        runCatching {
            get(api(a, "get_simple_data_table", "&stream_id=${ch.rid}")).use { r ->
                val arr = Json.parseToJsonElement(r.body!!.string()).jsonObject["epg_listings"] as? JsonArray ?: return@use emptyList<ReplayProg>()
                val now = System.currentTimeMillis()
                val min = now - ch.archive * 86_400_000L
                fun text(s: String?) = s?.let { runCatching { String(Base64.decode(it, Base64.DEFAULT), Charsets.UTF_8) }.getOrDefault(it) }?.takeIf { it.isNotBlank() }
                arr.mapNotNull { e ->
                    val o = e as? JsonObject ?: return@mapNotNull null
                    val st = (o.s("start_timestamp")?.toLongOrNull() ?: return@mapNotNull null) * 1000
                    val sp = (o.s("stop_timestamp")?.toLongOrNull() ?: return@mapNotNull null) * 1000
                    val server = o.s("start") ?: return@mapNotNull null
                    if (sp > now || st < min || sp <= st || server.length < 16) return@mapNotNull null
                    ReplayProg(text(o.s("title")) ?: "Programme", text(o.s("description")), st, sp, server)
                }.distinctBy { it.start }.sortedByDescending { it.start }
            }
        }.getOrNull()
    }

    fun replayReq(ch: Item, p: ReplayProg): PlayReq {
        val a = account.value!!
        // Format attendu par le serveur : AAAA-MM-JJ:HH-MM, dans son propre fuseau
        val start = p.serverStart.substring(0, 10) + ":" + p.serverStart.substring(11, 16).replace(':', '-')
        val url = "${a.server}/timeshift/${Uri.encode(a.user)}/${Uri.encode(a.pass)}/${(p.stop - p.start) / 60000}/$start/${ch.rid}.${prefs.liveFmt}"
        return PlayReq("R:${ch.rid}:${p.start}", "VOD", p.title, ch.name, ch.icon, url)
    }

    // ---------- Mode Kids ----------
    val kids = MutableStateFlow(false)

    fun setKids(on: Boolean) {
        scope.launch {
            if (on && prefs.kidsCats().isEmpty()) suggestKids()
            kids.value = on
        }
    }

    /** Coche les catégories dont le nom évoque les enfants (modifiable ensuite dans les réglages). */
    suspend fun suggestKids() {
        val good = Regex("enfant|kid|jeunesse|junior|cartoon|dessin|gulli|boomerang|tiji|canal j|baby|b[eé]b[eé]|peppa|toon", RegexOption.IGNORE_CASE)
        val bad = Regex("adult|xxx|18\\+|\\+18|erot|porn", RegexOption.IGNORE_CASE)
        val set = HashSet<String>()
        for (k in listOf("LIVE", "VOD", "SERIES")) dao.catsOnce(k).forEach { if (good.containsMatchIn(it.name) && !bad.containsMatchIn(it.name)) set += "$k|${it.rid}" }
        prefs.setKidsCats(set)
    }

    /** Contenu autorisé : catégories entières, et titres cochés un par un dans les catégories de [partial]. */
    private class KidScope(val whole: Set<String>, val picks: Set<String>, val partial: Set<String>) {
        val cids = (whole + partial).toList()
        fun allows(i: Item) = i.cid in whole || i.id in picks
    }
    private fun kidScope(kind: String): KidScope {
        val picks = prefs.kidsItems().map { it.split('|', limit = 3) }.filter { it.size == 3 && it[0] == kind }
        return KidScope(
            prefs.kidsCats().filter { it.startsWith("$kind|") }.map { it.substringAfter('|') }.toSet(),
            picks.map { it[1] }.toSet(), picks.map { it[2] }.toSet())
    }

    /** Dans une catégorie non autorisée en entier, ne garde que les titres cochés. */
    fun kidKeep(kind: String, cid: String, list: List<Item>): List<Item> {
        if (!kids.value || "$kind|$cid" in prefs.kidsCats()) return list
        val ids = prefs.kidsItems().mapNotNull { e -> e.split('|', limit = 3).takeIf { it.size == 3 && it[0] == kind && it[2] == cid }?.get(1) }.toSet()
        return list.filter { it.id in ids }
    }

    /** Les favoris et l'historique du mode Kids sont stockés avec l'id préfixé « K~ ». */
    fun pid(id: String) = if (kids.value && !id.startsWith("K~")) "K~$id" else id

    fun cats(kind: String): Flow<List<Cat>> = combine(dao.cats(kind), kids) { l, k ->
        if (!k) l else {
            val whole = prefs.kidsCats()
            val part = prefs.kidsItems().mapNotNull { e -> e.split('|', limit = 3).takeIf { it.size == 3 && it[0] == kind }?.get(2) }.toSet()
            l.filter { "$kind|${it.rid}" in whole || it.rid in part }
        }
    }
    fun favIds(): Flow<List<String>> = combine(dao.favIds(), kids) { l, k ->
        if (k) l.filter { it.startsWith("K~") }.map { it.removePrefix("K~") } else l.filter { !it.startsWith("K~") }
    }
    fun favs(kind: String) = if (kids.value) dao.favsK(kind) else dao.favs(kind)
    fun continueList() = if (kids.value) dao.continueListK() else dao.continueList()
    fun recentLive() = if (kids.value) dao.recentLiveK() else dao.recentLive()
    fun latest(kind: String): Flow<List<Item>> {
        if (!kids.value) return dao.latest(kind)
        val k = kidScope(kind)
        val whole = dao.latestIn(kind, k.whole.toList())
        val partial = (k.partial - k.whole).toList()
        if (partial.isEmpty()) return whole
        // Titres cochés un par un : on ne lit que les identifiants, puis les 30 fiches utiles
        val picked = dao.latestIdsIn(kind, partial).map { ids -> dao.itemsByIds(ids.asSequence().filter { it in k.picks }.take(30).toList()) }
        return combine(whole, picked) { w, p -> (w + p).sortedByDescending { it.added }.take(30) }.flowOn(Dispatchers.Default)
    }
    fun searchIndex(kind: String): Flow<List<Search.Entry>> {
        val items = if (kids.value) { val k = kidScope(kind); dao.searchableIn(kind, k.cids).map { l -> l.filter(k::allows) } } else dao.searchable(kind)
        return items.map { l -> l.map { Search.Entry(it) } }.flowOn(Dispatchers.Default)
    }
    fun prog(id: String) = dao.prog(pid(id))
    fun progLike(prefix: String) = dao.progLike(pid(prefix))
    suspend fun delProg(id: String) = dao.delProg(pid(id))
    suspend fun delProgLike(prefix: String) = dao.delProgLike(pid(prefix))

    // ---------- Contenu ----------
    suspend fun allLive(): List<Item> {
        if (!kids.value) return dao.visibleLive()
        val k = kidScope("LIVE")
        return dao.liveIn(k.cids).filter(k::allows)
    }
    /**
     * Chaîne tapée à la télécommande : le numéro TNT d'abord, sinon celui du fournisseur.
     * Entre plusieurs versions d'une chaîne : le favori, puis la catégorie en cours, puis la HD.
     */
    suspend fun liveByNum(n: Int, cid: String? = null): Item? {
        val tnt = allLive().filter { Tnt.number(it.name) == n }
        if (tnt.isNotEmpty()) {
            val favs = favIds().first()
            val hd = Regex("\\bHD\\b", RegexOption.IGNORE_CASE)
            return tnt.minByOrNull { c ->
                val f = favs.indexOf(c.id)
                if (f >= 0) 0 else if (c.cid == cid) 1 else if (hd.containsMatchIn(c.name)) 2 else 3
            }
        }
        if (!kids.value) return dao.liveByNum(n)
        val k = kidScope("LIVE")
        return dao.liveByNumIn(n, k.cids).firstOrNull(k::allows)
    }

    suspend fun toggleFav(id: String, isFav: Boolean) {
        val k = pid(id)
        if (isFav) dao.delFav(k) else dao.insFav(Fav(k, System.currentTimeMillis()))
    }

    suspend fun touchRecent(i: Item) {
        dao.upsertProg(Prog(pid(i.id), "LIVE", i.name, null, i.icon, urlOf(i), 0, 0, System.currentTimeMillis(), false))
    }

    suspend fun saveProgress(r: PlayReq, pos: Long, dur: Long) {
        if (r.kind == "LIVE" || dur <= 0 || pos < 5000) return
        val done = pos > dur * 0.95 || dur - pos < 30_000
        dao.upsertProg(Prog(pid(r.id), r.kind, r.title, r.sub, r.poster, r.url, pos, dur, System.currentTimeMillis(), done))
    }

    suspend fun vodMeta(rid: String): Meta? = withContext(Dispatchers.IO) {
        val a = account.value ?: return@withContext null
        if (!a.isXtream) return@withContext null
        runCatching {
            get(api(a, "get_vod_info", "&vod_id=$rid")).use { r ->
                val info = Json.parseToJsonElement(r.body!!.string()).jsonObject["info"]?.jsonObject ?: return@use null
                Meta(info.s("plot") ?: info.s("description"), info.s("genre"), (info.s("releasedate") ?: info.s("release_date"))?.take(4), info.s("rating"), info.s("duration"))
            }
        }.getOrNull()
    }

    suspend fun seriesInfo(rid: String): SeriesInfo? = withContext(Dispatchers.IO) {
        val a = account.value ?: return@withContext null
        runCatching {
            get(api(a, "get_series_info", "&series_id=$rid")).use { r ->
                val root = Json.parseToJsonElement(r.body!!.string()).jsonObject
                val info = root["info"] as? JsonObject
                val meta = Meta(info?.s("plot"), info?.s("genre"), (info?.s("releaseDate") ?: info?.s("release_date"))?.take(4), info?.s("rating"), null)
                fun parse(arr: JsonArray, season: Int) = arr.mapNotNull { e ->
                    val o = e as? JsonObject ?: return@mapNotNull null
                    val id = o.s("id") ?: return@mapNotNull null
                    val inf = o["info"] as? JsonObject
                    Ep(id, o.s("title") ?: "Épisode", o.s("episode_num")?.toIntOrNull() ?: 0, o.s("season")?.toIntOrNull() ?: season,
                        o.s("container_extension") ?: "mp4", inf?.s("movie_image"), inf?.s("duration_secs")?.toIntOrNull() ?: 0)
                }
                val seasons = sortedMapOf<Int, List<Ep>>()
                when (val eps = root["episodes"]) {
                    is JsonObject -> eps.forEach { (k, v) -> (v as? JsonArray)?.let { seasons[k.toIntOrNull() ?: 0] = parse(it, k.toIntOrNull() ?: 0) } }
                    is JsonArray -> eps.forEachIndexed { i, v -> (v as? JsonArray)?.let { seasons[i + 1] = parse(it, i + 1) } }
                    else -> {}
                }
                SeriesInfo(meta, seasons)
            }
        }.getOrNull()
    }
}
