package io.github.nemo4.radio

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * 재생 서비스 (Media3 MediaSessionService)
 * - 재생하는 동안 '미디어 재생' 포그라운드 서비스 + 알림창 재생 바를 유지 →
 *   화면을 닫거나 최근 앱 '모두 닫기'를 해도 계속 재생됨
 * - 알림창·잠금 화면·블루투스 버튼으로 재생/정지 가능
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    // 토큰 만료·일시적 끊김 때 주소를 새로 받아 다시 시도한 횟수 (재생되면 0으로)
    private var retries = 0

    override fun onCreate() {
        super.onCreate()

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("NemoRadio/1.0 (Android)")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(15_000)
        // nemo://<방송 id> → 방송사 API에서 받은 진짜 주소로 바꿔서 불러옴
        val resolving = ResolvingDataSource.Factory(http) { spec -> StreamResolver.resolveSpec(spec) }

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(resolving))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true) // 이어폰을 빼면 멈춤
            .setWakeMode(C.WAKE_MODE_NETWORK)  // 화면이 꺼져도 네트워크·CPU 유지
            .build()

        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // 토큰 만료 등으로 끊기면 주소를 새로 받아 최대 3번 다시 시도
                if (retries < 3 && player.mediaItemCount > 0) {
                    retries++
                    StreamResolver.clearCache()
                    player.seekToDefaultPosition()
                    player.prepare()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) retries = 0
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                retries = 0
            }
        })

        // 알림을 누르면 앱 화면 열기
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                // 화면(컨트롤러)이 보낸 항목에는 주소가 없으므로 방송 id로 재생 항목을 만듦
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>
                ): ListenableFuture<MutableList<MediaItem>> {
                    val items = mediaItems.mapNotNull { Stations.byId(it.mediaId)?.toPlayableItem() }
                    return Futures.immediateFuture(items.toMutableList())
                }
            })
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    // 최근 앱에서 지웠을 때: 재생 중이면 계속, 멈춘 상태면 서비스 종료
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
