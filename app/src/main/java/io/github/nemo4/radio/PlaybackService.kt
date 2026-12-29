package io.github.nemo4.radio

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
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
import com.google.android.gms.cast.framework.CastContext
import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * 재생 서비스 (Media3 MediaSessionService)
 * - 재생하는 동안 '미디어 재생' 포그라운드 서비스 + 알림창 재생 바를 유지 →
 *   화면을 닫거나 최근 앱 '모두 닫기'를 해도 계속 재생됨
 * - 알림창·잠금 화면·블루투스 버튼으로 재생/정지 가능
 * - 캐스트 연결: 구글 홈에 연결되면 재생을 CastPlayer로 넘기고, 끊기면 휴대폰(ExoPlayer)으로 돌아옴
 * - 알림·실시간 정보 두 번째 줄에 지금 프로그램 이름, 그림에 프로그램 이미지 표시 (1분마다 확인, 바뀌면 갱신)
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var exoPlayer: ExoPlayer
    private var castPlayer: CastPlayer? = null

    // 방송사 API 호출(주소 받기)용 작업 스레드 — 캐스트는 진짜 주소를 미리 받아야 함
    private val worker = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
    private val uiExecutor by lazy { ContextCompat.getMainExecutor(this) }

    // 토큰 만료·일시적 끊김 때 주소를 새로 받아 다시 시도한 횟수 (재생되면 0으로)
    private var retries = 0
    // 마지막으로 요청받은 방송 (캐스트가 끊겨 휴대폰으로 돌아올 때 씀)
    private var lastStationId: String? = null

    // 프로그램 이름 확인 (재생 중일 때만, 1분마다)
    private val handler = Handler(Looper.getMainLooper())
    private val guideTick = object : Runnable {
        override fun run() {
            updateProgramInfo()
            handler.postDelayed(this, 60_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        exoPlayer = buildExoPlayer()

        // 캐스트: Google Play 서비스가 없는 기기면 캐스트 없이 동작
        val castContext = try { CastContext.getSharedInstance(this) } catch (e: Exception) { null }
        castPlayer = castContext?.let { CastPlayer(it, CastItemConverter()) }
        castPlayer?.setSessionAvailabilityListener(object : SessionAvailabilityListener {
            override fun onCastSessionAvailable() {
                castPlayer?.let { switchTo(it) }
            }

            override fun onCastSessionUnavailable() = switchTo(exoPlayer)
        })

        // 알림을 누르면 앱 화면 열기
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val startPlayer: Player = castPlayer?.takeIf { it.isCastSessionAvailable } ?: exoPlayer
        session = MediaSession.Builder(this, startPlayer)
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                // 화면(컨트롤러)이 보낸 항목에는 주소가 없으므로 방송 id로 재생 항목을 만듦
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>
                ): ListenableFuture<MutableList<MediaItem>> {
                    val stations = mediaItems.mapNotNull { Stations.byId(it.mediaId) }
                    stations.lastOrNull()?.let { lastStationId = it.id }
                    if (mediaSession.player !== castPlayer) {
                        return Futures.immediateFuture(stations.map { it.toPlayableItem() }.toMutableList())
                    }
                    // 캐스트 중: 수신기가 받아 갈 진짜 주소를 미리 받아서 넘김 (실패한 방송은 빼고)
                    return worker.submit(Callable {
                        stations.mapNotNull { s ->
                            try { s.toCastItem(StreamResolver.resolve(s)) } catch (e: Exception) { null }
                        }.toMutableList()
                    })
                }
            })
            .build()

        handler.post(guideTick)
    }

    private fun buildExoPlayer(): ExoPlayer {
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
                if (isPlaying) {
                    retries = 0
                    updateProgramInfo()
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // 프로그램 이름만 바꾼 경우(PLAYLIST_CHANGED)는 재시도 횟수를 그대로 둠
                if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) retries = 0
            }
        })
        return player
    }

    /**
     * 휴대폰 ↔ 캐스트 전환
     * - 휴대폰에서 듣던 중 캐스트 연결 → 같은 방송을 구글 홈에서 이어서 재생
     * - 캐스트가 끊김 → 같은 방송을 휴대폰에 '멈춘 상태'로 준비 (갑자기 휴대폰에서 소리 나지 않게)
     * - 멈춘 상태에서 전환되면 아무것도 틀지 않음
     */
    private fun switchTo(target: Player) {
        val s = session ?: return
        val current = s.player
        if (current === target) return
        val wasPlaying = current.playWhenReady && current.mediaItemCount > 0
        val station = Stations.byId(current.currentMediaItem?.mediaId ?: lastStationId)
        current.stop()
        current.clearMediaItems()
        s.player = target
        if (station == null || !wasPlaying) return

        if (target === castPlayer) {
            val future = worker.submit(Callable { StreamResolver.resolve(station) })
            Futures.addCallback(future, object : FutureCallback<String> {
                override fun onSuccess(url: String) {
                    if (s.player !== target) return
                    target.setMediaItem(station.toCastItem(url))
                    target.prepare()
                    target.play()
                }

                override fun onFailure(t: Throwable) { /* 주소를 못 받으면 캐스트는 빈 상태로 둠 */ }
            }, uiExecutor)
        } else {
            target.setMediaItem(station.toPlayableItem())
            target.prepare()
            target.playWhenReady = false
        }
    }

    /**
     * 지금 프로그램 이름을 받아 재생 항목 정보(알림·실시간 정보 두 번째 줄)에 넣음
     * - 주소가 같은 항목으로 바꾸므로 재생은 끊기지 않음 (정보만 갱신)
     * - 캐스트 중에는 수신기 쪽 항목을 다시 불러오게 되므로 하지 않음
     */
    private fun updateProgramInfo() {
        val p = session?.player ?: return
        if (p !== exoPlayer || !p.playWhenReady || p.mediaItemCount == 0) return
        val station = Stations.byId(p.currentMediaItem?.mediaId) ?: return
        worker.execute {
            val program = ProgramGuide.current(station)
            val image = ProgramGuide.cachedImage(station.id)
            uiExecutor.execute {
                val item = exoPlayer.currentMediaItem ?: return@execute
                if (session?.player !== exoPlayer || item.mediaId != station.id) return@execute
                val meta = station.metadata(program, image)
                if (item.mediaMetadata.artist?.toString() == meta.artist?.toString() &&
                    item.mediaMetadata.artworkUri == meta.artworkUri) return@execute
                exoPlayer.replaceMediaItem(
                    exoPlayer.currentMediaItemIndex,
                    item.buildUpon().setMediaMetadata(meta).build()
                )
            }
        }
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
        handler.removeCallbacks(guideTick)
        castPlayer?.setSessionAvailabilityListener(null)
        session?.release()
        session = null
        exoPlayer.release()
        castPlayer?.release()
        worker.shutdown()
        super.onDestroy()
    }
}
