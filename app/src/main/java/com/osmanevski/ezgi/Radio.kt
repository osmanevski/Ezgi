package com.osmanevski.ezgi

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Önerilen/radyo şarkısı için kuyruk öğesi; ses adresi çalınacağı an PlaybackService'te çözülür. */
fun ytMediaItem(h: SongResolver.Hit, extras: android.os.Bundle? = null): MediaItem {
    val uri = android.net.Uri.parse("ezgi://yt/${h.video}")
    return MediaItem.Builder()
        .setMediaId("yt:${h.video}")
        .setUri(uri)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
        .setMediaMetadata(MediaMetadata.Builder().setTitle(h.title).setArtist(h.artist)
            .setArtworkUri(h.thumb?.let(android.net.Uri::parse)).setExtras(extras).setIsPlayable(true).build())
        .build()
}

/**
 * Otomatik devam (Spotify'daki gibi): kuyruğun sonuna yaklaşınca çalan şarkının YouTube Music
 * radyosundan (RDAMVM) benzer şarkılar eklenir; müzik kesilmez. Telefondan YouTube'a gider,
 * sunucu ya da Gemini yok. Ayarlar'dan kapatılabilir ("ayarlar" / "otomatik_devam").
 */
class AutoRadio(private val context: Context, private val player: Player) : Player.Listener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var lastSeed: String? = null
    /** Son eklenen/çalınan şarkılar (ad|sanatçı); aynı şarkının başka yüklemesi tekrar gelmesin. */
    private val recent = ArrayDeque<String>()

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) check()
    }

    private fun check() {
        val item = player.currentMediaItem ?: return
        remember(item)
        if (!enabled(context) || job?.isActive == true || !nearEnd()) return
        val seedKey = item.mediaId
        if (seedKey == lastSeed) return
        job = scope.launch {
            // Önerilen mixler kuyruğa birkaç saniyede eklenir; o arada radyo araya girmesin.
            delay(15_000)
            val cur = player.currentMediaItem ?: return@launch
            if (!nearEnd() || cur.mediaId != seedKey || !enabled(context)) return@launch
            lastSeed = seedKey
            val inQueue = (0 until player.mediaItemCount).map { songKey(player.getMediaItemAt(it)) }.toSet()
            val items = runCatching { fetch(cur, inQueue) }.getOrDefault(emptyList())
            if (items.isNotEmpty() && player.mediaItemCount > 0 && player.repeatMode == Player.REPEAT_MODE_OFF) {
                player.addMediaItems(items)
                items.forEach { remember(it) }
            }
        }
    }

    /** Sıradaki en çok bir şarkı mı kaldı (tekrar kapalıyken)? */
    private fun nearEnd(): Boolean {
        if (player.repeatMode != Player.REPEAT_MODE_OFF || player.mediaItemCount == 0) return false
        val tl = player.currentTimeline
        val next = player.nextMediaItemIndex
        val left = when {
            next == C.INDEX_UNSET -> 0
            tl.getNextWindowIndex(next, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled) == C.INDEX_UNSET -> 1
            else -> 2
        }
        return left <= 1
    }

    private suspend fun fetch(seed: MediaItem, inQueue: Set<String>): List<MediaItem> = withContext(Dispatchers.IO) {
        val video = seedVideo(seed) ?: return@withContext emptyList()
        val related = YouTube.radio(video)
        val perArtist = HashMap<String, Int>()
        val seen = HashSet<String>(recent + inQueue)
        related.mapNotNull { it ->
            val id = videoId(it.url) ?: return@mapNotNull null
            if (id == video || it.duration > 12 * 60) return@mapNotNull null // tohum ve derlemeler
            val artist = cleanArtist(it.uploaderName.orEmpty())
            val title = cleanTitle(it.name, artist)
            val k = SongResolver.key(title, artist)
            val a = SongResolver.norm(artist)
            if (k in seen || (perArtist[a] ?: 0) >= 3) return@mapNotNull null
            seen += k
            perArtist[a] = (perArtist[a] ?: 0) + 1
            ytMediaItem(SongResolver.Hit(id, title, artist, it.thumbnails.maxByOrNull { t -> t.height }?.url))
        }.take(20)
    }

    /** Tohumun YouTube kimliği: akışsa kendisi, indirilmişse kaydı, değilse ad + sanatçı araması. */
    private suspend fun seedVideo(item: MediaItem): String? {
        val id = item.mediaId
        if (id.startsWith("yt:")) return id.removePrefix("yt:")
        id.toLongOrNull()?.let { History.videoForSong(context, it) }?.let { return it }
        val t = item.mediaMetadata.title?.toString().orEmpty()
        val a = item.mediaMetadata.artist?.toString().orEmpty().takeUnless { it == "<unknown>" }.orEmpty()
        if (t.isBlank()) return null
        return SongResolver.find(RecSong(t, a))?.video
    }

    private fun songKey(item: MediaItem) = SongResolver.key(
        item.mediaMetadata.title?.toString().orEmpty(), item.mediaMetadata.artist?.toString().orEmpty())

    private fun remember(item: MediaItem) {
        val k = songKey(item)
        if (k in recent) return
        recent.addLast(k)
        while (recent.size > 200) recent.removeFirst()
    }

    fun release() = scope.cancel()

    companion object {
        private const val KEY = "otomatik_devam"
        fun enabled(c: Context) = c.getSharedPreferences("ayarlar", Context.MODE_PRIVATE).getBoolean(KEY, true)
        fun setEnabled(c: Context, on: Boolean) =
            c.getSharedPreferences("ayarlar", Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()

        fun cleanArtist(s: String) = s.removeSuffix(" - Topic").removeSuffix(" - official channel")
            .removeSuffix(" Official").removeSuffix("VEVO").trim()

        /** "Hayko Cepkin - Görmüyorsun" → "Görmüyorsun"; sanatçı başta tekrarlanıyorsa at. */
        fun cleanTitle(name: String, artist: String): String {
            val i = name.indexOf(" - ")
            return if (i > 0 && SongResolver.norm(name.substring(0, i)) == SongResolver.norm(artist)) name.substring(i + 3).trim() else name
        }
    }
}
