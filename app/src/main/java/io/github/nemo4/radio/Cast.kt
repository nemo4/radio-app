package io.github.nemo4.radio

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.cast.MediaItemConverter
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.CastMediaControlIntent
import androidx.mediarouter.media.MediaRouter
import androidx.mediarouter.media.MediaRouterParams
import org.json.JSONObject
import com.google.android.gms.cast.MediaMetadata as CastMetadata

/**
 * 구글 홈·크롬캐스트 설정 (AndroidManifest의 OPTIONS_PROVIDER_CLASS_NAME이 가리킴)
 * - 구글 기본 미디어 수신기 사용 (웹 radio.html의 캐스트와 같음)
 * - 캐스트 SDK의 자체 알림·미디어 세션은 끔 (알림은 Media3 재생 서비스 하나만 보이게)
 * - 출력 전환에서 '이 휴대폰'을 고르면 캐스트 → 휴대폰으로 넘겨받기 허용 (setRemoteToLocalEnabled)
 */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions {
        val mediaOptions = CastMediaOptions.Builder()
            .setMediaSessionEnabled(false)
            .setNotificationOptions(null)
            .build()
        return CastOptions.Builder()
            .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            .setCastMediaOptions(mediaOptions)
            .setStopReceiverApplicationWhenEndingSession(true)
            .setRemoteToLocalEnabled(true)
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/**
 * 출력 전환(Output Switcher) 켜기: 알림창·잠금 화면 미디어 플레이어의 '출력 기기' 버튼 목록에
 * 구글 홈·크롬캐스트가 나오고, 고르면 앱을 열지 않고 캐스트로 넘어감 (안드로이드 13 이상)
 * - 화면 스레드에서 호출 (재생 서비스·화면 시작 때)
 */
fun enableOutputSwitcher(context: Context) {
    try {
        MediaRouter.getInstance(context).setRouterParams(
            MediaRouterParams.Builder()
                .setOutputSwitcherEnabled(true)
                .setTransferToLocalEnabled(true) // 캐스트 → 휴대폰으로 되돌리기 허용
                .build()
        )
    } catch (e: Exception) {
        // 오래된 기기·구글 서비스 없음: 앱 안 캐스트 버튼만 사용
    }
}

/**
 * Media3 재생 항목 ↔ 캐스트 항목 변환
 * - 라디오라서 스트림 종류를 '생방송(LIVE)'으로 보냄 (웹 radio.html과 같음)
 * - 캐스트 쪽에는 방송 id를 customData로 같이 보내, 돌아올 때 어떤 방송인지 알 수 있게 함
 */
@OptIn(UnstableApi::class)
class CastItemConverter : MediaItemConverter {

    override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
        val uri = mediaItem.localConfiguration?.uri?.toString()
            ?: throw IllegalArgumentException("캐스트할 스트림 주소가 없습니다")
        val metadata = CastMetadata(CastMetadata.MEDIA_TYPE_MUSIC_TRACK).apply {
            putString(CastMetadata.KEY_TITLE, mediaItem.mediaMetadata.title?.toString() ?: "NEMO 라디오")
            putString(CastMetadata.KEY_ARTIST, mediaItem.mediaMetadata.artist?.toString() ?: "")
        }
        val info = MediaInfo.Builder(uri)
            .setStreamType(MediaInfo.STREAM_TYPE_LIVE)
            .setContentType("application/x-mpegurl")
            .setMetadata(metadata)
            .setCustomData(JSONObject().put("id", mediaItem.mediaId))
            .build()
        return MediaQueueItem.Builder(info).build()
    }

    override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem {
        val info = mediaQueueItem.media
        val id = info?.customData?.optString("id").orEmpty()
        val station = Stations.byId(id)
        val builder = MediaItem.Builder().setMediaId(id)
        val url = info?.contentUrl ?: info?.contentId
        if (url != null) builder.setUri(Uri.parse(url)).setMimeType(MimeTypes.APPLICATION_M3U8)
        if (station != null) builder.setMediaMetadata(station.metadata())
        return builder.build()
    }
}
