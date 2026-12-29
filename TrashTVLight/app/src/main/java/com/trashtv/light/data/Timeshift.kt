package com.trashtv.light.data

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

    /** Le flux n'est pas du TS (HLS…) : à lire directement, sans tampon. */
    @Volatile var unsupported = false
        private set
    @Volatile var error: String? = null
        private set

    private val thread = Thread({ download() }, "timeshift")

    init {
        dir.deleteRecursively(); dir.mkdirs()
        thread.start()
    }

    private fun seg(n: Long) = File(dir, "$n.ts")

    fun close() {
        synchronized(lock) { closed = true; call?.cancel(); lock.notifyAll() }
        thread.interrupt()
    }

    private fun download() {
        val buf = ByteArray(64 * 1024)
        var out: RandomAccessFile? = null
        var outSeg = -1L
        var fails = 0
        try {
            while (!synchronized(lock) { closed }) {
                var got = 0L
                try {
                    val c = client.newCall(Request.Builder().url(url).header("User-Agent", UA).build())
                    synchronized(lock) { if (closed) return; call = c }
                    c.execute().use { r ->
                        if (!r.isSuccessful) throw IOException("Erreur serveur HTTP ${r.code}")
                        val input = r.body!!.byteStream()
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n == 0) continue
                            if (end == 0L && buf[0] != 0x47.toByte()) { unsupported = true; return }
                            if (got == 0L && end > 0) synchronized(lock) { cuts += end }
                            var done = 0
                            while (done < n) {
                                val s = end / SEG
                                if (s != outSeg) { out?.close(); out = RandomAccessFile(seg(s), "rw"); outSeg = s }
                                val len = minOf((n - done).toLong(), SEG - end % SEG).toInt()
                                out!!.seek(end % SEG); out!!.write(buf, done, len)
                                done += len
                                synchronized(lock) {
                                    val t = SystemClock.elapsedRealtime()
                                    if (times.isEmpty() || t - times.last()[0] >= 500) times += longArrayOf(t, end)
                                    end += len
                                    while (end - first > maxBytes) {
                                        seg(first / SEG).delete()
                                        first = (first / SEG + 1) * SEG
                                        while (times.size > 1 && times[1][1] <= first) times.removeAt(0)
                                        cuts.removeAll { it <= first }
                                    }
                                    lock.notifyAll()
                                }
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
                // Flux coupé : on se reconnecte, de moins en moins souvent si rien n'arrive
                fails = if (got > 0) 0 else fails + 1
                Thread.sleep(if (got > 0) 500L else minOf(fails * 2000L, 10_000L))
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        } finally {
            runCatching { out?.close() }
            if (synchronized(lock) { closed }) dir.listFiles()?.forEach { it.delete() }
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

    /** Instant de réception d'une position. */
    fun timeAt(off: Long): Long = synchronized(lock) {
        var i = times.binarySearch { it[1].compareTo(off) }
        if (i < 0) i = (-i - 2).coerceAtLeast(0)
        times.getOrNull(i)?.get(0) ?: SystemClock.elapsedRealtime()
    }

    /** Début de la connexion suivante après cette position, ou null. */
    fun nextCut(off: Long): Long? = synchronized(lock) { cuts.firstOrNull { it > off } }

    private fun align(o: Long): Long {
        val base = cuts.lastOrNull { it <= o } ?: 0L
        var a = base + (o - base) / 188 * 188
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
        private val client by lazy {
            OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true).followSslRedirects(true).build()
        }

        /** Tampon d'environ 30 min en HD ; null si la TV manque de place. */
        fun open(url: String, cache: File): Timeshift? {
            if (url.substringBefore('?').endsWith(".m3u8", true)) return null
            val dir = File(cache, "timeshift")
            dir.deleteRecursively()
            val max = minOf(1500L * 1024 * 1024, cache.usableSpace / 2)
            return if (max < 100L * 1024 * 1024) null else Timeshift(url, dir, max)
        }
    }
}
