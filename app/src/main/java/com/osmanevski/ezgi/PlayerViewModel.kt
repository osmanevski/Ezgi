package com.osmanevski.ezgi

import android.app.Application
import android.content.ComponentName
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

data class NowPlaying(
    val songId: Long? = null,         // telefondaki şarkı; akışta null
    val key: String? = null,          // her çalan öğe: şarkı kimliği ya da "yt:<video>"
    val artworkUrl: String? = null,   // akışta YouTube kapağı
    val title: String = "",
    val artist: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
)

class PlayerViewModel(app: Application) : AndroidViewModel(app) {
    private val store = PlaylistStore(app)

    private val _songs = MutableStateFlow<List<Song>>(emptyList())
    val songs: StateFlow<List<Song>> = _songs.asStateFlow()

    private val orderStore = SongOrderStore(app)
    private val _sortMode = MutableStateFlow(orderStore.mode)
    val sortMode: StateFlow<SortMode> = _sortMode.asStateFlow()
    private val _customOrder = MutableStateFlow<List<Long>>(emptyList())

    /** Şarkılar sekmesinde görünen sıra. */
    val sortedSongs: StateFlow<List<Song>> = combine(_songs, _sortMode, _customOrder) { songs, mode, custom ->
        sortSongs(songs, mode, custom)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun setSortMode(mode: SortMode) {
        orderStore.mode = mode
        _sortMode.value = mode
    }

    /** Elle düzenlenen sırayı kaydet; düzenleme özel sırayı da seçer. */
    fun saveCustomOrder(ids: List<Long>) {
        _customOrder.value = ids
        setSortMode(SortMode.CUSTOM)
        viewModelScope.launch { orderStore.saveOrder(ids) }
    }

    // ---- güncelleme ----
    private val _update = MutableStateFlow<UpdateState>(UpdateState.None)
    val update: StateFlow<UpdateState> = _update.asStateFlow()
    val version: String = Updater.currentVersion(app)

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()
    /** Elle denetlemenin sonucu ("Ezgi güncel" gibi); yeni sürüm varsa pencere açılır. */
    private val _updateNote = MutableStateFlow<String?>(null)
    val updateNote: StateFlow<String?> = _updateNote.asStateFlow()

    fun checkUpdate(manual: Boolean = false) {
        viewModelScope.launch {
            _checking.value = true
            val r = runCatching { Updater.check(version) }
            val rel = r.getOrNull()
            when {
                rel != null -> { _update.value = UpdateState.Available(rel); _updateNote.value = "Yeni sürüm var: ${rel.version}" }
                manual && r.isFailure -> _updateNote.value = "Bağlanılamadı, interneti kontrol et"
                manual -> _updateNote.value = "Ezgi güncel"
            }
            _checking.value = false
        }
    }

    /** Kaydedilmiş sözlerin sayısı; Ayarlar'dan silinebilir. */
    fun lyricsCacheCount(): Int = java.io.File(getApplication<Application>().filesDir, "sozler").listFiles()?.size ?: 0
    fun clearLyricsCache() { java.io.File(getApplication<Application>().filesDir, "sozler").deleteRecursively() }

    fun dismissUpdate() { _update.value = UpdateState.None }

    fun startUpdate() {
        val rel = when (val s = _update.value) {
            is UpdateState.Available -> s.release
            is UpdateState.Failed -> s.release
            is UpdateState.Ready -> { Updater.install(getApplication(), s.file); return }
            else -> return
        }
        viewModelScope.launch {
            _update.value = UpdateState.Downloading(rel, -1f)
            runCatching { Updater.download(getApplication(), rel) { p -> _update.value = UpdateState.Downloading(rel, p) } }
                .onSuccess { f -> _update.value = UpdateState.Ready(rel, f); Updater.install(getApplication(), f) }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    _update.value = UpdateState.Failed(rel, if (it is java.io.IOException) "İnternet bağlantısı yok gibi" else (it.message ?: "İndirilemedi"))
                }
        }
    }

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _playlists = MutableStateFlow<List<Playlist>>(emptyList())
    val playlists: StateFlow<List<Playlist>> = _playlists.asStateFlow()

    private val _now = MutableStateFlow(NowPlaying())
    val now: StateFlow<NowPlaying> = _now.asStateFlow()

    val downloads = DownloadCenter(app).apply {
        onFinished = { reloadLibrary() } // yeni şarkı Şarkılar sekmesine düşsün
    }

    private val _hits = MutableStateFlow<List<SearchHit>>(emptyList())
    val hits: StateFlow<List<SearchHit>> = _hits.asStateFlow()

    private val _searching = MutableStateFlow(false)
    val searching: StateFlow<Boolean> = _searching.asStateFlow()

    private val _searchError = MutableStateFlow<String?>(null)
    val searchError: StateFlow<String?> = _searchError.asStateFlow()

    private var searchJob: Job? = null

    private var controller: MediaController? = null
    private var ticker: Job? = null
    private val saveLock = Mutex()

    init {
        viewModelScope.launch { _playlists.value = store.load() }
        viewModelScope.launch { _customOrder.value = orderStore.loadOrder() }
        checkUpdate()
        Recommendations.init(app)
        Recommendations.refresh()
        viewModelScope.launch {
            val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
            val c = MediaController.Builder(app, token).buildAsync().await()
            controller = c
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = refresh()
            })
            refresh()
        }
    }

    fun reloadLibrary() {
        viewModelScope.launch {
            _loading.value = true
            _songs.value = MusicLibrary.load(getApplication())
            _loading.value = false
        }
    }

    // ---- YouTube ----

    fun search(query: String, songsOnly: Boolean) {
        val q = query.trim()
        if (q.isEmpty()) return
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _searching.value = true
            _searchError.value = null
            runCatching { YouTube.search(q, songsOnly) }
                .onSuccess { _hits.value = it }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    _searchError.value = if (it is java.io.IOException) "İnternet bağlantısı yok gibi"
                    else "Arama olmadı: ${it.message?.take(80) ?: it.javaClass.simpleName}"
                }
            _searching.value = false
        }
    }

    fun download(hit: SearchHit) = downloads.start(hit)

    /** Akış adresi çözülürken o satır "Açılıyor…" der. */
    private val _opening = MutableStateFlow<String?>(null)
    val opening: StateFlow<String?> = _opening.asStateFlow()

    /** İndirmeden dinle: en iyi ses akışı doğrudan çalara verilir. Adres birkaç saat geçerli. */
    fun stream(hit: SearchHit) {
        val c = controller ?: return
        recJob?.cancel()
        viewModelScope.launch {
            _opening.value = hit.url
            runCatching { YouTube.bestAudio(hit.url) }
                .onSuccess { src ->
                    val uri = android.net.Uri.parse(src.url)
                    val item = MediaItem.Builder()
                        .setMediaId("yt:" + (videoId(hit.url) ?: hit.url))
                        .setUri(uri)
                        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
                        .setMediaMetadata(
                            MediaMetadata.Builder().setTitle(hit.title).setArtist(hit.artist)
                                .setArtworkUri(hit.thumbnail?.let(android.net.Uri::parse)).setIsPlayable(true).build()
                        )
                        .build()
                    c.shuffleModeEnabled = false
                    c.setMediaItem(item)
                    c.prepare()
                    c.play()
                }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    android.widget.Toast.makeText(getApplication(),
                        if (it is java.io.IOException) "İnternet bağlantısı yok gibi" else "Bu şarkı açılamadı",
                        android.widget.Toast.LENGTH_SHORT).show()
                }
            _opening.value = null
        }
    }

    // ---- öneriler (Gemini) ----

    val recFeed = Recommendations.feed
    val recLoading = Recommendations.loading

    /** Açılmakta olan mix ya da şarkı (satırda/kartta "açılıyor" göstermek için). */
    private val _recOpening = MutableStateFlow<String?>(null)
    val recOpening: StateFlow<String?> = _recOpening.asStateFlow()
    private var recJob: Job? = null

    fun refreshRecs(force: Boolean = false) = Recommendations.refresh(force)

    /**
     * Önerilen şarkıları çal: ilki çözülür çözülmez başlar, gerisi sırayla kuyruğa eklenir.
     * Telefonda olan şarkı dosyadan, olmayan YouTube'dan (ses adresi çalınacağı an çözülür).
     */
    fun playRecs(list: List<RecSong>, start: Int = 0, shuffle: Boolean = false, tag: String? = null) {
        val c = controller ?: return
        if (list.isEmpty()) return
        val order = if (shuffle) list.shuffled() else list.drop(start.coerceIn(list.indices))
        recJob?.cancel()
        val myTag = tag ?: order.first().let { SongResolver.key(it.baslik, it.sanatci) }
        recJob = viewModelScope.launch {
          val scope = this
          try {
            _recOpening.value = myTag
            val lib = _songs.value
            // Hepsi paralel aranır (en çok 3 aynı anda), sırayla eklenir.
            val jobs = order.map { s -> scope.async { recItem(s, lib) } }
            var started = false
            for (j in jobs) {
                val item = j.await() ?: continue
                if (!started) {
                    c.shuffleModeEnabled = false
                    c.setMediaItem(item); c.prepare(); c.play()
                    started = true
                    _recOpening.value = null
                } else c.addMediaItem(item)
            }
            if (!started) toast("Şarkılar bulunamadı, interneti kontrol et")
          } finally { _recOpening.compareAndSet(myTag, null) }
        }
    }

    /** Sanatçı kartı: YouTube Music'te o sanatçının şarkıları. */
    fun playArtist(name: String) {
        val c = controller ?: return
        recJob?.cancel()
        val myTag = "sanatci:$name"
        recJob = viewModelScope.launch {
          try {
            _recOpening.value = myTag
            val a = SongResolver.norm(name)
            val hits = runCatching { YouTube.search(name, songsOnly = true) }.getOrDefault(emptyList())
            val mine = hits.filter { SongResolver.norm(it.artist).let { x -> x.isNotEmpty() && (x.contains(a) || a.contains(x)) } }
                .ifEmpty { hits }
            val items = mine.take(20).mapNotNull { h -> videoId(h.url)?.let { ytItem(SongResolver.Hit(it, h.title, h.artist, h.thumbnail)) } }
            if (items.isEmpty()) toast("Bu sanatçı açılamadı, interneti kontrol et")
            else { c.shuffleModeEnabled = false; c.setMediaItems(items, 0, 0L); c.prepare(); c.play() }
          } finally { _recOpening.compareAndSet(myTag, null) }
        }
    }

    private suspend fun recItem(s: RecSong, lib: List<Song>): MediaItem? =
        SongResolver.local(s, lib)?.toMediaItem() ?: SongResolver.find(s)?.let(::ytItem)

    private fun ytItem(h: SongResolver.Hit): MediaItem {
        val uri = android.net.Uri.parse("ezgi://yt/${h.video}")
        return MediaItem.Builder()
            .setMediaId("yt:${h.video}")
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(MediaMetadata.Builder().setTitle(h.title).setArtist(h.artist)
                .setArtworkUri(h.thumb?.let(android.net.Uri::parse)).setIsPlayable(true).build())
            .build()
    }

    /** Kart kapağı için: önbellekte yoksa arar (ekranda görünen kartlar için). */
    suspend fun recHit(s: RecSong): SongResolver.Hit? = SongResolver.cached(s) ?: SongResolver.find(s)

    private fun toast(t: String) =
        android.widget.Toast.makeText(getApplication(), t, android.widget.Toast.LENGTH_SHORT).show()

    // ---- silme ----

    /** Android 10+ başka uygulamanın dosyası için sistem onayı gerekir; UI bu isteği açar. */
    private val _deleteRequest = MutableStateFlow<android.content.IntentSender?>(null)
    val deleteRequest: StateFlow<android.content.IntentSender?> = _deleteRequest.asStateFlow()
    private var pendingDelete: Song? = null

    fun deleteSong(song: Song) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { app.contentResolver.delete(song.uri, null, null) }
            }
            val err = r.exceptionOrNull()
            when {
                err == null -> onDeleted(song.id)
                android.os.Build.VERSION.SDK_INT >= 30 && err is SecurityException -> {
                    pendingDelete = song
                    _deleteRequest.value = android.provider.MediaStore.createDeleteRequest(app.contentResolver, listOf(song.uri)).intentSender
                }
                android.os.Build.VERSION.SDK_INT == 29 && err is android.app.RecoverableSecurityException -> {
                    pendingDelete = song
                    _deleteRequest.value = err.userAction.actionIntent.intentSender
                }
                else -> android.widget.Toast.makeText(app, "Silinemedi", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Sistem onay penceresinin sonucu. Android 10'da onay yalnız izin verir; silmeyi yeniden dene. */
    fun onDeleteResult(ok: Boolean) {
        _deleteRequest.value = null
        val song = pendingDelete ?: return
        pendingDelete = null
        if (!ok) return
        if (android.os.Build.VERSION.SDK_INT == 29) deleteSong(song) else onDeleted(song.id)
    }

    private fun onDeleted(id: Long) {
        val app = getApplication<Application>()
        downloads.forget(id)
        java.io.File(app.filesDir, "kapak/$id.jpg").delete()
        java.io.File(app.filesDir, "sozler/$id.json").delete()
        if (_playlists.value.any { id in it.songIds }) editLists { lists -> lists.map { it.copy(songIds = it.songIds - id) } }
        controller?.let { c ->
            for (i in c.mediaItemCount - 1 downTo 0) if (c.getMediaItemAt(i).mediaId == id.toString()) c.removeMediaItem(i)
        }
        _songs.update { list -> list.filterNot { it.id == id } }
        android.widget.Toast.makeText(app, "Silindi", android.widget.Toast.LENGTH_SHORT).show()
    }

    /** İndirilmiş bir parçayı doğrudan çal. */
    fun playDownloaded(songId: Long) {
        val all = _songs.value
        val i = all.indexOfFirst { it.id == songId }
        if (i >= 0) play(all, i)
    }

    // ---- çalma ----

    fun play(queue: List<Song>, startIndex: Int, shuffle: Boolean = false) {
        val c = controller ?: return
        recJob?.cancel()
        if (queue.isEmpty()) return
        c.shuffleModeEnabled = shuffle
        val start = if (shuffle) queue.indices.random() else startIndex.coerceIn(queue.indices)
        c.setMediaItems(queue.map { it.toMediaItem() }, start, 0L)
        c.prepare()
        c.play()
    }

    fun togglePlay() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
        }
    }

    fun next() = controller?.seekToNextMediaItem()
    fun previous() = controller?.seekToPrevious()
    fun seekTo(ms: Long) = controller?.seekTo(ms)

    fun toggleShuffle() {
        controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    }

    fun cycleRepeat() {
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    private fun refresh() {
        val c = controller ?: return
        val item = c.currentMediaItem
        _now.value = NowPlaying(
            songId = item?.mediaId?.toLongOrNull(),
            key = item?.mediaId?.takeIf { it.isNotEmpty() },
            artworkUrl = item?.mediaMetadata?.artworkUri?.toString(),
            title = item?.mediaMetadata?.title?.toString().orEmpty(),
            artist = item?.mediaMetadata?.artist?.toString().orEmpty(),
            isPlaying = c.isPlaying,
            positionMs = c.currentPosition.coerceAtLeast(0),
            durationMs = c.duration.takeIf { it > 0 } ?: 0,
            shuffle = c.shuffleModeEnabled,
            repeatMode = c.repeatMode,
            hasNext = c.hasNextMediaItem(),
            hasPrevious = item != null,
        )
        if (c.isPlaying && ticker?.isActive != true) {
            ticker = viewModelScope.launch {
                while (isActive && controller?.isPlaying == true) {
                    _now.update { it.copy(positionMs = controller?.currentPosition ?: it.positionMs) }
                    delay(250) // sözlerin satır geçişi için sık
                }
            }
        }
    }

    // ---- listeler ----

    fun createPlaylist(name: String, firstSong: Song? = null) = editLists { lists ->
        lists + Playlist(UUID.randomUUID().toString(), name.trim(), listOfNotNull(firstSong?.id))
    }

    fun renamePlaylist(id: String, name: String) = editLists { lists ->
        lists.map { if (it.id == id) it.copy(name = name.trim()) else it }
    }

    fun deletePlaylist(id: String) = editLists { lists -> lists.filterNot { it.id == id } }

    fun addToPlaylist(id: String, song: Song) = editLists { lists ->
        lists.map { if (it.id == id && song.id !in it.songIds) it.copy(songIds = it.songIds + song.id) else it }
    }

    fun removeFromPlaylist(id: String, songId: Long) = editLists { lists ->
        lists.map { if (it.id == id) it.copy(songIds = it.songIds - songId) else it }
    }

    /** Listedeki kimlikleri telefondaki şarkılarla eşler; silinmiş dosyalar sessizce düşer. */
    fun songsOf(playlist: Playlist, all: List<Song>): List<Song> {
        val byId = all.associateBy { it.id }
        return playlist.songIds.mapNotNull { byId[it] }
    }

    private fun editLists(change: (List<Playlist>) -> List<Playlist>) {
        _playlists.update(change)
        // Kilit içinde en güncel hâli yaz: art arda iki düzenleme eski hâlin sona yazılmasına yol açmasın.
        viewModelScope.launch { saveLock.withLock { store.save(_playlists.value) } }
    }

    override fun onCleared() {
        controller?.release()
        controller = null
    }
}

private fun Song.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(id.toString())
    .setUri(uri)
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setAlbumTitle(album)
            .setIsPlayable(true)
            .build()
    )
    .build()
