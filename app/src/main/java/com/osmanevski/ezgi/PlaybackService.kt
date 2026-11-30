package com.osmanevski.ezgi

import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** Çalmanın asıl sahibi. Ekran kapanınca, uygulama arka plana geçince de çalar; bildirim Media3'ten gelir. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var tracker: PlayTracker? = null
    private var radio: AutoRadio? = null

    override fun onCreate() {
        super.onCreate()
        // İndirmeden dinleme: YouTube akışı indirmedeki tarayıcı kimliğiyle istenir.
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(YouTube.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(ResolvingDataSource.Factory(DefaultDataSource.Factory(this, http)) { spec ->
                // Önerilen şarkılar kuyruğa "ezgi://yt/<video>" olarak girer; ses adresi yalnız çalınacağı an
                // çözülür (adresler birkaç saatte eskir, 20 şarkıyı baştan çözmek de başlamayı geciktirir).
                val u = spec.uri
                if (u.scheme == "ezgi" && u.host == "yt") {
                    val id = u.lastPathSegment ?: throw java.io.IOException("kimlik yok")
                    val url = StreamCache.get(id) ?: try {
                        kotlinx.coroutines.runBlocking { YouTube.bestAudio(id) }.url.also { StreamCache.put(id, it) }
                    } catch (e: Exception) { throw java.io.IOException("YouTube akışı açılamadı", e) }
                    spec.withUri(android.net.Uri.parse(url))
                } else spec
            }))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true, // arama gelince ya da başka uygulama çalınca dur
            )
            .setHandleAudioBecomingNoisy(true) // kulaklık çıkınca hoparlörden bağırmasın
            .build()
        History.init(this)
        tracker = PlayTracker(this, player).also { player.addListener(it) }
        SongResolver.init(this)
        radio = AutoRadio(this, player).also { player.addListener(it) } // kuyruk bitince benzer şarkılar
        // Ekolayzer çalar oturumuna bağlanır; oturum değişirse yeniden bağlanır.
        SoundFx.attach(this, player.audioSessionId)
        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) = SoundFx.attach(this@PlaybackService, audioSessionId)
        })
        session = MediaSession.Builder(this, player)
            .setCallback(object : MediaSession.Callback {
                // Denetleyiciden gelen öğelerde dosya adresi taşınmayabilir; kimlikten yeniden kur.
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
                    mediaItems.map { item ->
                        val id = item.mediaId.toLongOrNull()
                        val stream = item.requestMetadata.mediaUri
                        when {
                            item.localConfiguration != null -> item
                            id != null -> item.buildUpon().setUri(songUri(id)).build()
                            stream != null -> item.buildUpon().setUri(stream).build() // YouTube akışı
                            else -> item
                        }
                    }.toMutableList()
                )
            })
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    // Uygulama son kullanılanlardan kaydırılınca: çalmıyorsa servisi de kapat.
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        tracker?.release()
        radio?.release()
        SoundFx.release()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
