package com.osmanevski.ezgi

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

// Sunucudaki Gemini'nin (ezgi_oneri.py) ürettiği biçim. Alan adları sunucuyla aynı.

@Serializable
data class RecSong(val baslik: String, val sanatci: String, val neden: String = "")

@Serializable
data class RecMix(val id: String, val ad: String, val aciklama: String = "", val renk: String = "#5B3A8C", val sarkilar: List<RecSong>)

@Serializable
data class RecArtist(val ad: String, val neden: String = "")

@Serializable
data class RecSection(
    val baslik: String,
    val aciklama: String = "",
    val gorunum: String,                 // mixler | kartlar | liste | sanatcilar
    val mixler: List<String> = emptyList(),
    val sarkilar: List<RecSong> = emptyList(),
    val sanatcilar: List<RecArtist> = emptyList(),
)

@Serializable
data class RecFeed(
    val selam: String = "",
    val mixler: List<RecMix> = emptyList(),
    val bolumler: List<RecSection> = emptyList(),
    val uretildi: Long = 0,
)

/**
 * Önerilen ekranının verisi. İstatistikler telefonda gösterilmez: sunucu dinleme geçmişinden
 * Gemini'ye sorar, buraya yalnız mixler ve bölümler gelir. Son hâl `files/oneri.json`'da saklanır,
 * internetsiz açılışta da görünür.
 */
object Recommendations {
    private const val API = "https://osmanevski.com/ezgi/v1/oneriler"
    private const val REFRESH_MS = 30 * 60_000L
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var lastFetch = 0L
    private lateinit var app: Context

    private val _feed = MutableStateFlow<RecFeed?>(null)
    val feed: StateFlow<RecFeed?> = _feed.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private fun file() = File(app.filesDir, "oneri.json")

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        runCatching { _feed.value = json.decodeFromString<RecFeed>(file().readText()) }
        SongResolver.init(app)
    }

    /** Gerekirse sunucudan tazele (en sık 30 dakikada bir; [force] ile hemen). */
    fun refresh(force: Boolean = false) {
        if (!::app.isInitialized) return
        if (!force && System.currentTimeMillis() - lastFetch < REFRESH_MS) return
        scope.launch {
            lock.withLock {
                val auth = History.authHeader() ?: return@withLock
                _loading.value = true
                runCatching {
                    val req = okhttp3.Request.Builder().url(API)
                        .header("Authorization", auth).header("User-Agent", "Ezgi").build()
                    YouTube.http.newCall(req).execute().use { r ->
                        if (!r.isSuccessful) return@use
                        val obj = json.parseToJsonElement(r.body.string()).jsonObject["oneri"]
                        lastFetch = System.currentTimeMillis()
                        if (obj is JsonObject) {
                            val f = json.decodeFromJsonElement<RecFeed>(obj)
                            _feed.value = f
                            file().writeText(json.encodeToString(RecFeed.serializer(), f))
                        }
                    }
                }
                _loading.value = false
            }
        }
    }
}

/**
 * Önerilen şarkıyı (ad + sanatçı) çalınabilir bir şeye çevirir: telefonda varsa o dosya, yoksa
 * YouTube Music'teki ilk şarkı sonucu. Arama sonucu (video + kapak) diskte saklanır; ses akışı
 * çalma anında PlaybackService'te çözülür (adresler birkaç saatte eskiyor).
 */
object SongResolver {
    @Serializable
    data class Hit(val video: String, val title: String, val artist: String, val thumb: String? = null)

    private val json = Json { ignoreUnknownKeys = true }
    private val cache = ConcurrentHashMap<String, Hit>()
    private val missing = ConcurrentHashMap.newKeySet<String>()
    private val gate = Semaphore(3) // YouTube'u boğma
    private val saveLock = Mutex()
    private var file: File? = null

    fun init(context: Context) {
        if (file != null) return
        val f = File(context.filesDir, "oneri_cozum.json").also { file = it }
        runCatching { json.decodeFromString<Map<String, Hit>>(f.readText()) }.getOrNull()?.let(cache::putAll)
    }

    fun key(title: String, artist: String) = norm(title) + "|" + norm(artist)

    fun cached(s: RecSong): Hit? = cache[key(s.baslik, s.sanatci)]

    suspend fun find(s: RecSong): Hit? {
        val k = key(s.baslik, s.sanatci)
        cache[k]?.let { return it }
        if (k in missing) return null
        val hit = gate.withPermit {
            runCatching { YouTube.search("${s.baslik} ${s.sanatci}", songsOnly = true) }.getOrNull()
        }?.let { hits -> pick(hits, s) } ?: run { missing += k; return null }
        val v = videoId(hit.url) ?: return null
        val h = Hit(v, hit.title, hit.artist, hit.thumbnail)
        cache[k] = h
        save()
        return h
    }

    /** Sanatçısı tutan ilk sonuç; tutan yoksa ilk sonuç. */
    private fun pick(hits: List<SearchHit>, s: RecSong): SearchHit? {
        val a = norm(s.sanatci)
        return hits.firstOrNull { norm(it.artist).let { x -> x.isNotEmpty() && (a.contains(x) || x.contains(a)) } }
            ?: hits.firstOrNull()
    }

    private suspend fun save() = withContext(Dispatchers.IO) {
        saveLock.withLock {
            runCatching { file?.writeText(json.encodeToString(kotlinx.serialization.builtins.MapSerializer(String.serializer(), Hit.serializer()), cache.toMap())) }
        }
    }

    /** Telefondaki şarkılardan eşleşeni bul (ad ve sanatçı, harf/aksan farkı gözetmeden). */
    fun local(s: RecSong, songs: List<Song>): Song? {
        val t = norm(s.baslik)
        val a = norm(s.sanatci)
        return songs.firstOrNull { norm(it.title) == t && norm(it.artist).let { x -> x.contains(a) || a.contains(x) } }
            ?: songs.firstOrNull { norm(it.title).startsWith(t) && t.length >= 4 && norm(it.artist).contains(a) && a.isNotEmpty() }
    }

    fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(java.util.Locale.forLanguageTag("tr")).replace('ı', 'i'), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("\\(.*?\\)|\\[.*?\\]|feat\\..*"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
}

/** YouTube ses akışı adresleri, video kimliğine göre; birkaç saat geçerli. Çalma servisi kullanır. */
object StreamCache {
    private data class Entry(val url: String, val at: Long)
    private val map = ConcurrentHashMap<String, Entry>()
    private const val TTL = 3 * 3600_000L

    fun get(video: String): String? = map[video]?.takeIf { System.currentTimeMillis() - it.at < TTL }?.url
    fun put(video: String, url: String) { map[video] = Entry(url, System.currentTimeMillis()) }
}
