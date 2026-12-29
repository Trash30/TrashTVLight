package com.trashtv.light

import android.app.Application
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.input.key.*
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache
import com.trashtv.light.data.Repo
import com.trashtv.light.data.Timeshift
import com.trashtv.light.data.UA
import com.trashtv.light.ui.*
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient

class App : Application(), ImageLoaderFactory {
    val repo by lazy { Repo(this) }

    override fun onCreate() { super.onCreate(); Timeshift.clean(this) }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .crossfade(false)
        .allowRgb565(true)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.15).build() }
        .okHttpClient { OkHttpClient.Builder().addInterceptor { it.proceed(it.request().newBuilder().header("User-Agent", UA).build()) }.build() }
        .build()
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        val repo = (application as App).repo
        val fromKids = intent?.component?.className?.endsWith("KidsAlias") == true
        if (fromKids) repo.setKids(true)
        setContent {
            AppTheme {
                var splash by remember { mutableStateOf(true) }
                LaunchedEffect(Unit) { delay(1300); splash = false }
                Box(Modifier.fillMaxSize()) {
                    Root(repo)
                    AnimatedVisibility(splash, exit = fadeOut(tween(350))) {
                        Image(painterResource(if (fromKids) R.drawable.kids_splash else R.drawable.splash_art), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                }
            }
        }
    }
}

@Composable
fun Root(repo: Repo) {
    val acct by repo.account.collectAsState()
    val vm: UiVm = viewModel()
    val count by remember { repo.dao.countItems() }.collectAsState(-1)
    val sync by repo.syncMsg.collectAsState()
    val err by repo.error.collectAsState()
    val play = vm.play
    val kids by repo.kids.collectAsState()
    KidsTheme.on = kids

    when {
        acct == null -> LoginScreen(repo)
        play != null -> PlayerScreen(repo, play) { vm.play = null }
        count == 0 && sync != null -> LoadingScreen(sync!!)
        count == 0 -> ErrorScreen(repo, err)
        count < 0 -> {}
        else -> key(kids) { Main(repo, vm, sync, kids) }
    }
}

private val TABS = listOf("Accueil", "Live", "Programme", "Films", "Séries", "Replay", "Réglages")

@Composable
fun Main(repo: Repo, vm: UiVm, sync: String?, kids: Boolean) {
    val detail = vm.detail
    BackHandler(detail != null || vm.tab != 0) { if (detail != null) vm.detail = null else vm.tab = 0 }
    if (detail != null) { DetailScreen(repo, vm, detail); return }

    var focusedTab by remember { mutableIntStateOf(-1) }
    var lastNav by remember { mutableLongStateOf(0L) }
    LaunchedEffect(focusedTab) { if (focusedTab >= 0 && focusedTab != vm.tab) { delay(200); vm.tab = focusedTab } }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().onPreviewKeyEvent { ev ->
            if (ev.type == KeyEventType.KeyDown && (ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight)) lastNav = System.currentTimeMillis()
            false
        }.padding(start = 56.dp, end = 56.dp, top = 22.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (kids) Image(painterResource(R.drawable.kids_tag), "Mode Kids", Modifier.height(56.dp), contentScale = ContentScale.Fit)
            else { T("TrashTV ", 17, TextHi, FontWeight.Bold); T("Light", 17, Accent, FontWeight.Bold) }
            Spacer(Modifier.width(8.dp))
            (if (kids) TABS.dropLast(2) else TABS).forEachIndexed { i, t ->
                Chip(t, vm.tab == i, { vm.tab = i }, { if (System.currentTimeMillis() - lastNav < 500) focusedTab = i })
            }
            Spacer(Modifier.weight(1f))
            if (sync != null) T(sync, 13, TextLo)
            if (kids) Chip("Quitter Kids", false, { vm.resetNav(); repo.kids.value = false })
            else Chip("Kids", false, { vm.resetNav(); repo.setKids(true) })
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (vm.tab) {
                0 -> HomeScreen(repo, vm)
                1 -> LiveScreen(repo, vm)
                2 -> GuideScreen(repo, vm)
                3 -> BrowseScreen(repo, vm, "VOD")
                4 -> BrowseScreen(repo, vm, "SERIES")
                5 -> ReplayScreen(repo, vm)
                else -> SettingsScreen(repo)
            }
        }
    }
}
