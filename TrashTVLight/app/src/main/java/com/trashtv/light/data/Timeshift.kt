package com.trashtv.light.data

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

/**
 * Contrôle du direct : le flux TS de la chaîne est copié dans un tampon tournant sur disque, et le
 * lecteur lit ce tampon. On peut ainsi mettre en pause et revenir en arrière avec une seule
 * connexion au fournisseur. Les positions sont des octets depuis l'ouverture de la chaîne.
 */
class Timeshift(private val url: String, private val dir: File, private val maxBytes: Long) {
    private val lock = Object()
    private var closed = false
    private var call: Call? = null
    private var end = 0L                              // octets écrits
    private var first = 0L                            // plus ancien octet encore sur disque
    private val times = ArrayList<LongArray>()        // (instant, position), environ 2 par seconde
    private val cuts = ArrayList<Long>()              // débuts des reconnexions
    private var base = 0L                             // début de connexion le plus récent déjà sorti du tampon
    private var limit = maxBytes                      // taille permise, réduite si la TV manque de place
    private var out: RandomAccessFile? = null         // segment en cours d'écriture (fil de téléchargement)
    private var outSeg = -1L

    /** Flux qui n'est pas du TS (HLS…) ou disque inutilisable : à lire directement, sans tampon. */
    @Volatile var unsupported = false
        private set
    @Volatile var error: String? = null
        private set

    private val thread = Thread({ download() }, "timeshift")

    init {
        dir.mkdirs()
        thread.start()
    }

    private fun seg(n: Long) = File(dir, "$n.ts")

    fun close() {
        synchronized(lock) { closed = true; call?.cancel(); lock.notifyAll() }
        thread.interrupt()
    }

    private fun closeOut() { runCatching { out?.close() }; out = null; outSeg = -1 }

    /** Efface les plus vieux segments au-delà de la taille permise. À appeler sous le verrou. */
    private fun trim() {
        while (end - first > limit) {
            seg(first / SEG).delete()
            first = (first / SEG + 1) * SEG
            while (times.size > 1 && times[1][1] <= first) times.removeAt(0)
            cuts.lastOrNull { it <= first }?.let { base = it }
            cuts.removeAll { it <= first }
        }
    }

    /** Fichiers effacés par le système ou un nettoyeur : le tampon repart de zéro au prochain paquet TS. */
    private fun restart() {
        closeOut()
        dir.mkdirs()
        synchronized(lock) {
            val b = cuts.lastOrNull() ?: base
            first = b + ((end - b) / 188 + 1) * 188   // toujours après [end] : l'ancien lecteur est ainsi prévenu
            base = first
            times.clear(); cuts.clear()
        }
    }

    private fun put(b: ByteArray, off: Int, len: Int) {
        val s = end / SEG
        if (s != outSeg) {
            closeOut()
            if (dir.usableSpace < RESERVE) synchronized(lock) { limit = minOf(limit, maxOf(end - first - SEG, MIN)); trim() }
            out = RandomAccessFile(seg(s), "rw"); outSeg = s
        }
        out!!.seek(end % SEG); out!!.write(b, off, len)
    }

    /** Écrit dans le tampon. Renvoie false si le disque reste inutilisable après avoir fait de la place. */
    private fun store(b: ByteArray, off: Int, len: Int): Boolean {
        try { put(b, off, len); return true } catch (_: IOException) { }
        if (outSeg < 0 && !dir.exists()) restart()
        else synchronized(lock) { limit = maxOf((end - first) / 2, MIN); trim() }
        return try { put(b, off, len); true } catch (_: IOException) { false }
    }

    private fun download() {
        val buf = ByteArray(64 * 1024)
        var fails = 0
        try {
            while (!synchronized(lock) { closed }) {
                var got = 0L
                var refused = false
                var since = SystemClock.elapsedRealtime()
                try {
                    val c = client.newCall(Request.Builder().url(url).header("User-Agent", UA).build())
                    synchronized(lock) { if (closed) return; call = c }
                    c.execute().use { r ->
                        if (!r.isSuccessful) { refused = true; throw IOException("Erreur serveur HTTP ${r.code}") }
                        val type = r.body!!.contentType()
                        val input = r.body!!.byteStream()
                        since = SystemClock.elapsedRealtime()
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n == 0) continue
                            if (end == 0L && buf[0] != 0x47.toByte()) { unsupported = true; return }
                            // Page d'erreur envoyée à la place du flux lors d'une reconnexion
                            if (got == 0L && end > 0 && buf[0] != 0x47.toByte() && (type?.type == "text" || type?.subtype == "json")) {
                                refused = true; throw IOException("Réponse du serveur sans vidéo")
                            }
                            if (got == 0L && end > 0) synchronized(lock) { cuts += end }
                            var done = 0
                            while (done < n) {
                                val len = minOf((n - done).toLong(), SEG - end % SEG).toInt()
                                if (!store(buf, done, len)) { if (!synchronized(lock) { closed }) unsupported = true; return }
                                done += len
                                var check = false
                                synchronized(lock) {
                                    val t = SystemClock.elapsedRealtime()
                                    if (times.isEmpty() || t - times.last()[0] >= 500) { times += longArrayOf(t, end); check = true }
                                    end += len
                                    trim()
                                    lock.notifyAll()
                                }
                                if (check && !seg(outSeg).exists()) restart()
                            }
                            got += n
                            error = null
                        }
                    }
                    if (got == 0L) throw IOException("Flux vide")
                } catch (e: IOException) {
                    if (synchronized(lock) { closed }) return
                    if (got == 0L) error = e.message ?: e.toString()
                }
                // Flux coupé : on se reconnecte, de moins en moins souvent si rien n'arrive. Un refus vient souvent
                // de l'ancienne connexion, encore comptée par le fournisseur : on lui laisse plus de temps.
                fails = if (got > 0 && SystemClock.elapsedRealtime() - since > 10_000) 0 else fails + 1
                Thread.sleep(when {
                    fails == 0 -> 1000L
                    got > 0 -> minOf(fails * 1000L, 5000L)
                    refused -> minOf(fails * 5000L, 20_000L)
                    else -> minOf(fails * 2000L, 10_000L)
                })
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        } finally {
            closeOut()
            if (unsupported || synchronized(lock) { closed }) dir.deleteRecursively()
        }
    }

    /** Âge (ms) du plus ancien moment disponible. */
    fun depthMs(): Long = synchronized(lock) { if (times.isEmpty()) 0 else SystemClock.elapsedRealtime() - times.first()[0] }

    /** Position (alignée sur un paquet TS) de ce qui a été reçu à l'instant donné. */
    fun offsetAt(t: Long): Long = synchronized(lock) {
        var i = times.binarySearch { it[0].compareTo(t) }
        if (i < 0) i = (-i - 2).coerceAtLeast(0)
        val o = times.getOrNull(i)?.get(1) ?: 0L
        align(maxOf(o, first))
    }

    /** Position la plus proche du direct, sans revenir avant la dernière reconnexion. */
    fun liveOffset(): Long = synchronized(lock) { maxOf(offsetAt(SystemClock.elapsedRealtime() - 2000), cuts.lastOrNull() ?: 0L) }

    /** Instant de réception d'une position. */
    fun timeAt(off: Long): Long = synchronized(lock) {
        var i = times.binarySearch { it[1].compareTo(off) }
        if (i < 0) i = (-i - 2).coerceAtLeast(0)
        times.getOrNull(i)?.get(0) ?: SystemClock.elapsedRealtime()
    }

    /** Début de la connexion suivante après cette position, ou null. */
    fun nextCut(off: Long): Long? = synchronized(lock) { cuts.firstOrNull { it > off } }

    private fun align(o: Long): Long {
        val b = cuts.lastOrNull { it <= o } ?: base
        var a = b + (o - b) / 188 * 188
        if (a < first) a += 188
        return a
    }

    /** Attend des données à partir de [pos]. Renvoie -1 à la fin d'une connexion (reconnexion). */
    private fun read(pos: Long, b: ByteArray, off: Int, len: Int, src: Reader): Int {
        synchronized(lock) {
            while (true) {
                if (closed) return -1
                if (pos < first) throw IOException("Passage effacé du tampon")
                val cut = cuts.firstOrNull { it > src.start }
                if (cut != null && pos >= cut) return -1
                if (pos < end) {
                    val max = minOf(end - pos, (cut ?: end) - pos, SEG - pos % SEG, len.toLong()).toInt()
                    return src.file(pos / SEG).run { seek(pos % SEG); read(b, off, max) }
                }
                try { lock.wait(500) } catch (_: InterruptedException) { throw InterruptedIOException() }
            }
        }
        @Suppress("UNREACHABLE_CODE") return -1
    }

    @OptIn(UnstableApi::class)
    private inner class Reader : BaseDataSource(false) {
        var start = 0L
        private var pos = 0L
        private var raf: RandomAccessFile? = null
        private var rafSeg = -1L
        private var uri: Uri? = null

        fun file(s: Long): RandomAccessFile {
            if (s != rafSeg) { raf?.close(); raf = RandomAccessFile(seg(s), "r"); rafSeg = s }
            return raf!!
        }

        override fun open(dataSpec: DataSpec): Long {
            uri = dataSpec.uri
            transferInitializing(dataSpec)
            start = dataSpec.uri.lastPathSegment!!.toLong()
            pos = start + dataSpec.position
            transferStarted(dataSpec)
            return C.LENGTH_UNSET.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val n = read(pos, buffer, offset, length, this)
            if (n < 0) return C.RESULT_END_OF_INPUT
            pos += n
            bytesTransferred(n)
            return n
        }

        override fun getUri() = uri

        override fun close() {
            raf?.close(); raf = null; rafSeg = -1
            if (uri != null) { uri = null; transferEnded() }
        }
    }

    @OptIn(UnstableApi::class)
    fun factory() = DataSource.Factory { Reader() }

    /** Adresse interne lue par le lecteur à partir de la position donnée. */
    fun uri(off: Long): Uri = Uri.parse("timeshift://live/$off")

    companion object {
        private const val SEG = 8L * 1024 * 1024
        private const val MIN = 64L * 1024 * 1024
        /** Place laissée libre : sous 500 Mo environ, Android se dit à court de stockage. */
        private const val RESERVE = 600L * 1024 * 1024
        private val client by lazy {
            OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true).followSslRedirects(true).build()
        }

        /** Hors du cache : Android peut vider le cache pendant la lecture (erreur ENOENT). */
        private fun root(ctx: Context) = File(ctx.noBackupFilesDir, "timeshift")

        /** Au démarrage de l'appli : efface un tampon laissé par un arrêt brutal, et celui des anciennes versions. */
        fun clean(ctx: Context) { root(ctx).deleteRecursively(); File(ctx.cacheDir, "timeshift").deleteRecursively() }

        /** Tampon d'environ 30 min en HD ; null si la TV manque de place. */
        fun open(url: String, ctx: Context): Timeshift? {
            if (url.substringBefore('?').endsWith(".m3u8", true)) return null
            val root = root(ctx)
            root.deleteRecursively()
            val free = ctx.noBackupFilesDir.usableSpace
            val max = minOf(1500L * 1024 * 1024, free / 2, free - RESERVE)
            // Un dossier par chaîne : le ménage de la chaîne précédente ne touche pas à la nouvelle
            return if (max < 100L * 1024 * 1024) null else Timeshift(url, File(root, "${SystemClock.elapsedRealtimeNanos()}"), max)
        }
    }
}
