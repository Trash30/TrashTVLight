package com.trashtv.light.ui

import android.view.KeyEvent.*
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.trashtv.light.data.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/** Dolby Vision sans décodeur DV sur l'appareil : on retombe sur le décodeur HEVC (image lue en HDR10/SDR au lieu d'une erreur). */
@OptIn(UnstableApi::class)
private val dvSelector = androidx.media3.exoplayer.mediacodec.MediaCodecSelector { mime, secure, tunneling ->
    val all = androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
    // Émulateur : le décodeur virtuel « goldfish » échoue sur le HEVC, on préfère le décodeur logiciel
    val base = all.filter { !it.name.contains("goldfish") }.ifEmpty { all }
    if (mime == MimeTypes.VIDEO_DOLBY_VISION && base.isEmpty())
        androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT.getDecoderInfos(MimeTypes.VIDEO_H265, secure, tunneling)
    else base
}

private class Opt(val label: String, val on: Boolean, val act: () -> Unit)

private fun trackLabel(f: Format, i: Int): String {
    val lang = f.language?.takeIf { it != "und" }?.let { l -> Locale(l).displayLanguage.replaceFirstChar { it.uppercase() } }
    val base = f.label ?: lang ?: "Piste ${i + 1}"
    return base + if (f.channelCount > 2) " · 5.1" else ""
}

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(repo: Repo, req: PlayReq, onExit: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val isLive = req.kind == "LIVE"
    var cur by remember { mutableStateOf(req) }
    var zap by remember { mutableStateOf(req.zap) }
    var curItem by remember { mutableStateOf(req.zap.firstOrNull { it.id == req.id }) }
    var epgId by remember { mutableStateOf(req.epgId) }
    var infoTick by remember { mutableIntStateOf(1) }
    var showInfo by remember { mutableStateOf(true) }
    var menu by remember { mutableStateOf(false) }
    var menuTick by remember { mutableIntStateOf(0) }
    var favList by remember { mutableStateOf(false) }
    val favs by remember { repo.favs("LIVE") }.collectAsState(emptyList())
    var digits by remember { mutableStateOf("") }
    var errN by remember { mutableIntStateOf(0) }
    var err by remember { mutableStateOf(false) }
    var errMsg by remember { mutableStateOf("") }
    var resize by remember { mutableIntStateOf(repo.prefs.resize) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var nn by remember { mutableStateOf<List<Epg>>(emptyList()) }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    var playing by remember { mutableStateOf(true) }
    var dbg by remember { mutableStateOf("") }
    var loadingSince by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // Direct : tampon sur disque pour la pause et le retour arrière
    var ts by remember { mutableStateOf<Timeshift?>(null) }
    var tsStart by remember { mutableLongStateOf(0L) }   // position du tampon d'où part la lecture en cours
    var behind by remember { mutableLongStateOf(0L) }    // retard sur le direct, en ms
    var paused by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var stopped by remember { mutableStateOf(false) }
    val favIds by remember { repo.favIds() }.collectAsState(emptyList())
    val isFav = cur.id in favIds
    val fr = remember { FocusRequester() }
    val menuFr = remember { FocusRequester() }
    val curState by rememberUpdatedState(cur)

    val player = remember {
        val selector = DefaultTrackSelector(ctx)
        selector.setParameters(
            selector.buildUponParameters()
                .setPreferredAudioLanguage(repo.prefs.audioLang.ifBlank { null })
                .setPreferredTextLanguage(repo.prefs.subLang.ifBlank { null })
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, repo.prefs.subLang.isBlank())
        )
        val min = repo.prefs.bufferSec * 1000
        val lc = DefaultLoadControl.Builder().setBufferDurationsMs(min, min * 2, 1500, 3000).build()
        val http = DefaultHttpDataSource.Factory().setUserAgent(UA).setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000).setReadTimeoutMs(20000)
        ExoPlayer.Builder(ctx, DefaultRenderersFactory(ctx).setEnableDecoderFallback(true).setMediaCodecSelector(dvSelector))
            .setTrackSelector(selector).setLoadControl(lc)
            .setMediaSourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(http))
            .build().also { it.addAnalyticsListener(androidx.media3.exoplayer.util.EventLogger()) }
    }

    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { err = true; errN++; errMsg = (error.cause?.message ?: error.errorCodeName) + " (" + error.errorCodeName + ")" }
            override fun onTracksChanged(t: Tracks) { tracks = t; menuTick++ }
            override fun onIsPlayingChanged(p: Boolean) { playing = p }
            override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) { paused = !ready }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) err = false
                // Direct lu sans tampon : la fin du flux est une coupure
                else if (state == Player.STATE_ENDED && isLive && ts == null) { err = true; errN++; errMsg = "Flux coupé par le serveur" }
            }
        }
        player.addListener(l)
        onDispose {
            player.removeListener(l)
            val r = curState; val p = player.currentPosition; val d = player.duration
            if (r.kind != "LIVE") repo.scope.launch { repo.saveProgress(r, p, d.coerceAtLeast(0)) }
            player.release()
            ts?.close()
        }
    }

    // Appli quittée (Accueil, autre appli, veille) : on coupe le son et la connexion au flux
    val lifecycle = (ctx as androidx.activity.ComponentActivity).lifecycle
    DisposableEffect(player, lifecycle) {
        val obs = LifecycleEventObserver { _, ev ->
            if (ev == Lifecycle.Event.ON_STOP) {
                val r = curState; val p = player.currentPosition; val d = player.duration
                if (r.kind != "LIVE") {
                    repo.scope.launch { repo.saveProgress(r, p, d.coerceAtLeast(0)) }
                    player.playWhenReady = false   // au retour : en pause, là où on en était
                }
                player.stop()
                menu = false; favList = false
                if (r.kind == "LIVE") { ts?.close(); ts = null; stopped = true }
            } else if (ev == Lifecycle.Event.ON_START) {
                if (stopped) { stopped = false; reload++ }   // direct : on repart à l'instant présent
                else if (curState.kind != "LIVE" && player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) player.prepare()
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    @OptIn(UnstableApi::class)
    fun playFrom(t: Timeshift, off: Long, play: Boolean = true) {
        tsStart = off
        player.setMediaSource(ProgressiveMediaSource.Factory(t.factory()).createMediaSource(MediaItem.fromUri(t.uri(off))))
        player.prepare()
        player.playWhenReady = play
    }
    fun playDirect() {
        // Direct : position par défaut (en HLS, 0 serait le plus ancien segment, vite effacé par le serveur)
        if (isLive) player.setMediaItem(MediaItem.fromUri(cur.url)) else player.setMediaItem(MediaItem.fromUri(cur.url), cur.startMs.coerceAtLeast(0))
        player.prepare()
        player.playWhenReady = true
    }
    /** Moment (horloge du tampon) actuellement à l'écran. */
    fun shownAt(t: Timeshift) = t.timeAt(tsStart) + player.currentPosition

    var firstLoad by remember { mutableStateOf(true) }
    LaunchedEffect(cur.url, reload) {
        // Zapping rapide : on n'ouvre la chaîne qu'une fois les appuis terminés
        // (évite d'empiler les décodeurs vidéo, ce qui superposait plusieurs images).
        if (isLive && !firstLoad) { player.stop(); player.clearMediaItems(); ts?.close(); ts = null; delay(400) }
        firstLoad = false
        err = false; errN = 0; behind = 0; loadingSince = System.currentTimeMillis()
        val t = if (isLive) Timeshift.open(cur.url, ctx) else null
        ts = t
        if (t != null) playFrom(t, 0) else playDirect()
    }
    LaunchedEffect(errN) {
        if (errN in 1..6) {
            delay(3000)
            // Rien à faire si la lecture a été relancée entre-temps
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || (player.playerError == null && player.playbackState != Player.STATE_ENDED)) return@LaunchedEffect
            val t = ts
            when {
                // En différé après une pause : un essai au même endroit, puis retour au direct
                t != null -> playFrom(t, if (errN == 1 && behind > 15_000) t.offsetAt(shownAt(t) + 1000) else t.liveOffset(), player.playWhenReady)
                isLive -> playDirect()
                else -> player.prepare()
            }
        }
    }
    // Lecture stable : les erreurs passées ne comptent plus
    LaunchedEffect(playing, errN) { if (playing && errN > 0) { delay(10_000); if (player.isPlaying) errN = 0 } }
    // Surveillance du tampon : retard affiché, reconnexions, flux illisible par le tampon
    LaunchedEffect(ts) {
        val t = ts ?: return@LaunchedEffect
        var failed = false
        while (true) {
            delay(500)
            if (t.unsupported) { t.close(); ts = null; playDirect(); break }
            behind = (android.os.SystemClock.elapsedRealtime() - shownAt(t)).coerceAtLeast(0)
            if (player.playbackState == Player.STATE_ENDED) playFrom(t, t.nextCut(tsStart) ?: t.liveOffset(), player.playWhenReady)
            val e = t.error
            if (e != null && !player.isPlaying && player.playWhenReady) { err = true; errMsg = e; failed = true }
            else if (failed && e == null) { if (player.playerError == null) err = false; failed = false }
        }
    }

    LaunchedEffect(Unit) {
        if (isLive && zap.isEmpty()) zap = repo.allLive()
        if (curItem == null) curItem = zap.firstOrNull { it.id == req.id }
        if (epgId == null) epgId = curItem?.epgId
        fr.requestFocus()
    }
    LaunchedEffect(curItem) { curItem?.let { repo.touchRecent(it) } }
    LaunchedEffect(infoTick) { showInfo = true; delay(4500); showInfo = false }
    LaunchedEffect(epgId, infoTick) { nn = epgId?.let { repo.dao.nowNext(it, System.currentTimeMillis()) }.orEmpty() }
    LaunchedEffect(Unit) {
        var t = 0
        while (true) {
            delay(1000)
            pos = player.currentPosition; dur = player.duration.coerceAtLeast(0)
            val st = when (player.playbackState) { Player.STATE_IDLE -> "IDLE"; Player.STATE_BUFFERING -> "BUFFERING"; Player.STATE_READY -> "READY"; else -> "ENDED" }
            dbg = "$st · tampon ${(player.bufferedPosition - player.currentPosition) / 1000}s · vidéo ${player.videoFormat?.sampleMimeType ?: "—"} ${player.videoFormat?.let { "${it.width}x${it.height}" } ?: ""} · audio ${player.audioFormat?.sampleMimeType ?: "—"}"
            if (!isLive && ++t % 10 == 0) repo.saveProgress(curState, pos, dur)
        }
    }
    LaunchedEffect(digits) {
        if (digits.isNotEmpty()) {
            delay(1500)
            val n = digits.toIntOrNull(); val from = curItem?.cid
            // Recherche lancée à part : vider « digits » relance cet effet et l'annulerait
            if (n != null) scope.launch {
                repo.liveByNum(n, from)?.let { found ->
                    if (zap.none { z -> z.id == found.id }) zap = repo.allLive()
                    curItem = found; epgId = found.epgId; cur = repo.liveReq(found, zap); infoTick++
                }
            }
            digits = ""
        }
    }
    // La liste des favoris place elle-même sa sélection
    LaunchedEffect(menu, menuTick, favList) { delay(60); runCatching { if (menu) menuFr.requestFocus() else if (!favList) fr.requestFocus() } }

    fun zapBy(d: Int) {
        if (zap.isEmpty()) return
        val i = zap.indexOfFirst { it.id == cur.id }
        val it2 = zap[if (i < 0) 0 else (i + d).mod(zap.size)]
        curItem = it2; epgId = it2.epgId; cur = repo.liveReq(it2, zap); infoTick++
    }
    fun seek(ms: Long) { player.seekTo((player.currentPosition + ms).coerceIn(0, if (dur > 0) dur else Long.MAX_VALUE)); infoTick++ }
    fun togglePlay() {
        val t = ts
        if (!player.playWhenReady) {
            // Pause plus longue que le tampon : on reprend au plus ancien moment disponible
            if (t != null && behind > t.depthMs() - 5000) playFrom(t, t.offsetAt(android.os.SystemClock.elapsedRealtime() - t.depthMs() + 5000))
            else player.play()
        } else player.pause()
        infoTick++
    }
    fun goLive() {
        val t = ts
        if (t != null) playFrom(t, t.liveOffset()) else reload++
        behind = 0; infoTick++
    }

    BackHandler { if (menu) menu = false else if (favList) favList = false else onExit() }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .onPreviewKeyEvent { ev ->
                // Retour dans le menu : sans cela, le premier appui ne fait que retirer la sélection
                if (menu && ev.nativeKeyEvent.keyCode == KEYCODE_BACK) { if (ev.type == KeyEventType.KeyUp) menu = false; return@onPreviewKeyEvent true }
                val code = ev.nativeKeyEvent.keyCode
                // Liste des favoris : haut, bas et OK vont à la liste ; retour, gauche et droite la referment
                if (favList) {
                    if (code == KEYCODE_BACK) { if (ev.type == KeyEventType.KeyUp) favList = false; return@onPreviewKeyEvent true }
                    if (code == KEYCODE_DPAD_LEFT || code == KEYCODE_DPAD_RIGHT) { if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0) favList = false; return@onPreviewKeyEvent true }
                    return@onPreviewKeyEvent false
                }
                if (menu || ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val rep = ev.nativeKeyEvent.repeatCount
                when (code) {
                    in KEYCODE_0..KEYCODE_9 -> { if (isLive) { digits = (digits + (code - KEYCODE_0)).takeLast(4); true } else false }
                    in KEYCODE_NUMPAD_0..KEYCODE_NUMPAD_9 -> { if (isLive) { digits = (digits + (code - KEYCODE_NUMPAD_0)).takeLast(4); true } else false }
                    KEYCODE_DPAD_UP, KEYCODE_CHANNEL_UP, KEYCODE_MEDIA_NEXT -> { if (isLive) zapBy(1) else infoTick++; true }
                    KEYCODE_DPAD_DOWN, KEYCODE_CHANNEL_DOWN, KEYCODE_MEDIA_PREVIOUS -> { if (isLive) zapBy(-1) else menu = true; true }
                    // Direct : pas de navigation dans le flux, gauche ouvre les favoris, droite le menu
                    KEYCODE_DPAD_LEFT -> { if (isLive) { if (rep == 0) favList = true } else seek(-(10_000L + minOf(rep, 20) * 4000L)); true }
                    KEYCODE_DPAD_RIGHT -> { if (isLive) menu = true else seek(10_000L + minOf(rep, 20) * 4000L); true }
                    KEYCODE_MEDIA_REWIND -> { if (!isLive) seek(-30_000); true }
                    KEYCODE_MEDIA_FAST_FORWARD -> { if (!isLive) seek(30_000); true }
                    KEYCODE_DPAD_CENTER, KEYCODE_ENTER, KEYCODE_NUMPAD_ENTER -> {
                        if (err) { errN = 0; if (ts != null) goLive() else player.prepare() } else if (isLive) menu = true else togglePlay(); true
                    }
                    KEYCODE_MEDIA_PLAY_PAUSE -> { togglePlay(); true }
                    KEYCODE_MEDIA_PLAY -> { if (paused) togglePlay(); true }
                    KEYCODE_MEDIA_PAUSE -> { if (!paused) togglePlay(); true }
                    KEYCODE_MENU, KEYCODE_INFO, KEYCODE_CAPTIONS -> { menu = true; true }
                    else -> false
                }
            }
            .focusRequester(fr).focusable()
    ) {
        AndroidView(
            factory = { c ->
                PlayerView(c).apply {
                    useController = false
                    this.player = player
                    isFocusable = false; isFocusableInTouchMode = false
                    setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                    keepScreenOn = true
                }
            },
            update = { v ->
                v.resizeMode = when (resize) { 1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM; 2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL; else -> AspectRatioFrameLayout.RESIZE_MODE_FIT }
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (digits.isNotEmpty()) {
            Text2(digits, Modifier.align(Alignment.TopEnd).padding(40.dp).background(Color(0xB30D1013), RoundedCornerShape(12.dp)).padding(horizontal = 24.dp, vertical = 6.dp), 56)
        }
        if (!err && !playing && !paused && System.currentTimeMillis() - loadingSince > 6000 && dbg.isNotEmpty()) {
            T("Chargement… $dbg", 13, TextLo, modifier = Modifier.align(Alignment.BottomStart).padding(24.dp))
        }
        if (err) {
            Column(Modifier.align(Alignment.Center).background(Color(0xCC0D1013), RoundedCornerShape(12.dp)).padding(24.dp)) {
                T("Flux indisponible", 22, Warn, FontWeight.SemiBold)
                T(errMsg, 14, Warn, maxLines = 3)
                T(if (errN in 1..6) "Nouvelle tentative… ($errN/6)" else if (errN == 0) "Nouvelle tentative…" else "Appuyez sur OK pour réessayer.", 15, TextLo)
            }
        }

        val showBar = showInfo || (!isLive && !playing) || (isLive && paused)
        if (showBar && !menu && !favList) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000)))).padding(start = 56.dp, end = 56.dp, bottom = 40.dp, top = 80.dp)) {
                if (isLive) {
                    Row(horizontalArrangement = Arrangement.spacedBy(22.dp), verticalAlignment = Alignment.Bottom) {
                        T(curItem?.let { Tnt.dial(it) }?.toString() ?: "", 56, Accent, FontWeight.Light, modifier = Modifier.widthIn(min = 90.dp))
                        Img(cur.poster, Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)), cur.title, 128, 128, fit = true)
                        Column(Modifier.weight(1f)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                T(cur.title, 24, TextHi, FontWeight.SemiBold)
                                if (isFav) T("★", 18, Warn)
                                val late = behind > 8000
                                if (paused) T("❚❚ Pause", 16, Accent, FontWeight.SemiBold)
                                if (late) T("− ${fmtDur(behind)} sur le direct", 16, Accent)
                                else if (!paused) T("● Direct", 14, TextLo)
                            }
                            val now = nn.firstOrNull()
                            val nowMs = System.currentTimeMillis()
                            if (now != null && now.start <= nowMs) {
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { T(fmtTime(now.start), 15, TextLo, modifier = Modifier.width(52.dp)); T(now.title, 15, Color(0xFFC3CAD0)) }
                                Bar((nowMs - now.start).toFloat() / (now.stop - now.start), Modifier.padding(vertical = 8.dp))
                                nn.getOrNull(1)?.let { n -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { T(fmtTime(n.start), 15, TextLo, modifier = Modifier.width(52.dp)); T(n.title, 15, TextLo) } }
                            } else if (now != null) {
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { T(fmtTime(now.start), 15, TextLo, modifier = Modifier.width(52.dp)); T(now.title, 15, TextLo) }
                            }
                        }
                        T(if (paused) "OK menu, puis Reprendre" else "◀ favoris · ▲ ▼ chaîne · OK ou ▶ menu", 13, TextLo)
                    }
                } else {
                    Column {
                        T(cur.title, 22, TextHi, FontWeight.SemiBold)
                        cur.sub?.let { T(it, 15, TextLo) }
                        Spacer(Modifier.height(10.dp))
                        Bar(if (dur > 0) pos.toFloat() / dur else 0f, h = 6.dp)
                        Spacer(Modifier.height(6.dp))
                        Row { T(fmtDur(pos), 15, Color(0xFFC3CAD0), modifier = Modifier.weight(1f)); T(if (playing) "◀ ▶ ±10 s · ▼ langue & sous-titres" else "❚❚ Pause", 13, TextLo); Spacer(Modifier.width(20.dp)); T(fmtDur(dur), 15, Color(0xFFC3CAD0)) }
                    }
                }
            }
        }

        if (favList) {
            FavPanel(repo, favs, cur.id) { c ->
                // Ensuite, haut et bas zappent parmi les favoris
                favList = false; zap = favs
                if (c.id != cur.id) { curItem = c; epgId = c.epgId; cur = repo.liveReq(c, favs) }
                infoTick++
            }
        }

        if (menu) {
            val live = if (!isLive) emptyList() else listOfNotNull(
                Opt(if (paused) "▶ Reprendre" else "❚❚ Pause", false) { menu = false; togglePlay() },
                Opt(if (isFav) "★ Retirer des favoris" else "☆ Ajouter aux favoris", false) { val id = cur.id; val was = isFav; scope.launch { repo.toggleFav(id, was) } },
                if (behind > 8000) Opt("● Revenir au direct", false) { menu = false; goLive() } else null,
            )
            key(menuTick) { MenuPanel(player, tracks, resize, { resize = it }, isLive, live, menuFr, { menuTick++ }) }
        }
    }
}

@Composable
private fun Text2(s: String, modifier: Modifier, size: Int) {
    androidx.tv.material3.Text(s, modifier, color = TextHi, fontSize = size.sp, fontWeight = FontWeight.Light, letterSpacing = 4.sp)
}

@OptIn(UnstableApi::class)
@Composable
private fun BoxScope.MenuPanel(player: ExoPlayer, tracks: Tracks, resize: Int, setResize: (Int) -> Unit, isLive: Boolean, live: List<Opt>, firstFocus: FocusRequester, changed: () -> Unit) {
    fun select(g: Tracks.Group, i: Int) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(g.type, false)
            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
    }
    val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { g ->
        (0 until g.length).filter { g.isTrackSupported(it) }.map { i -> Opt(trackLabel(g.getTrackFormat(i), i), g.isTrackSelected(i)) { select(g, i); changed() } }
    }
    val textOff = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
    val subs = listOf(Opt("Désactivés", textOff) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build(); changed()
    }) + tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.flatMap { g ->
        (0 until g.length).filter { g.isTrackSupported(it) }.map { i -> Opt(trackLabel(g.getTrackFormat(i), i), !textOff && g.isTrackSelected(i)) { select(g, i); changed() } }
    }
    val sizes = listOf("Ajusté", "Zoom", "Étiré").mapIndexed { i, n -> Opt(n, resize == i) { setResize(i) } }
    val speeds = if (isLive) emptyList() else listOf(1f, 1.25f, 1.5f, 2f).map { s -> Opt("${s}×", player.playbackParameters.speed == s) { player.setPlaybackSpeed(s); changed() } }

    var first = true
    @Composable fun Group(title: String, l: List<Opt>) {
        if (l.isEmpty()) return
        T(title.uppercase(), 12, TextLo, FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
        l.forEach { o ->
            val m = if (first) Modifier.fillMaxWidth().focusRequester(firstFocus) else Modifier.fillMaxWidth()
            first = false
            Tile({ o.act() }, m, scale = 1.0f) { f ->
                Row(Modifier.padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    T(o.label, 16, TextHi, modifier = Modifier.weight(1f))
                    if (o.on) T("●", 12, Accent)
                }
            }
        }
    }
    Column(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(430.dp).background(Color(0xF00D1013)).padding(horizontal = 32.dp, vertical = 30.dp)) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Group("Chaîne", live); Group("Audio", audio); Group("Sous-titres", subs); Group("Format d'image", sizes); Group("Vitesse", speeds)
                }
            }
        }
    }
}
