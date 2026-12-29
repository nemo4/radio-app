package io.github.nemo4.radio

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes

/**
 * 방송 목록 (웹 radio.html과 같은 방송, 목록은 코드에 고정)
 * - SBS·KBS·MBC: 재생할 때마다 방송사 API(MBC는 운영자 n8n 중계)에서 토큰이 붙은 m3u8 주소를 받아 옴
 * - EBS·CBS: 토큰 없는 고정 주소
 */
enum class Kind { SBS, KBS, MBC, DIRECT }

data class Station(
    val id: String,       // 저장·재생 요청용 고유값 (바꾸지 말 것)
    val brand: String,    // 방송사
    val channel: String,  // 채널 이름
    val freq: String,     // 서울 기준 주파수 표시
    val kind: Kind,
    val source: String    // SBS: 채널 경로, KBS: 채널 번호, MBC: 채널 코드, DIRECT: 스트림 주소
) {
    val title: String get() = "$brand $channel"

    /** 컨트롤러(화면)가 서비스에 보내는 요청용: 주소 없이 id와 표시 정보만 */
    fun toRequestItem(): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(metadata(ProgramGuide.cached(id), ProgramGuide.cachedImage(id)))
        .build()

    /**
     * 서비스가 실제로 재생할 항목
     * - API 방송은 nemo://<id> 가짜 주소를 넣고, 플레이어가 불러오기 직전에 StreamResolver가 진짜 주소로 바꿈
     *   (토큰이 만료돼 오류가 나면 다시 받아 오기 쉬움)
     */
    fun toPlayableItem(): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setUri(if (kind == Kind.DIRECT) Uri.parse(source) else Uri.parse("nemo://$id"))
        .setMimeType(MimeTypes.APPLICATION_M3U8)
        .setMediaMetadata(metadata(ProgramGuide.cached(id), ProgramGuide.cachedImage(id)))
        .build()

    /** 캐스트로 보낼 항목: 수신기(구글 홈)는 nemo:// 주소를 모르므로 미리 받아 둔 진짜 주소를 넣음 */
    fun toCastItem(streamUrl: String): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setUri(Uri.parse(streamUrl))
        .setMimeType(MimeTypes.APPLICATION_M3U8)
        .setMediaMetadata(metadata(ProgramGuide.cached(id), ProgramGuide.cachedImage(id)))
        .build()

    /** 재생 정보: 첫 줄 방송 이름, 둘째 줄 지금 프로그램(모르면 주파수), 그림은 프로그램 이미지(알림·잠금 화면) */
    fun metadata(program: String? = null, image: String? = null): MediaMetadata = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(program ?: freq)
        .setArtworkUri(image?.let { Uri.parse(it) })
        .setStation(title)
        .setIsPlayable(true)
        .setIsBrowsable(false)
        .build()
}

object Stations {
    val ALL: List<Station> = listOf(
        Station("sbs-power", "SBS", "파워FM", "FM 107.7", Kind.SBS, "powerpc/powerfm"),
        Station("sbs-love", "SBS", "러브FM", "FM 103.5", Kind.SBS, "lovepc/lovefm"),
        Station("kbs-1radio", "KBS", "1라디오", "FM 97.3", Kind.KBS, "21"),
        Station("kbs-happy", "KBS", "2라디오 (해피FM)", "FM 106.1", Kind.KBS, "22"),
        Station("kbs-classic", "KBS", "클래식FM (1FM)", "FM 93.1", Kind.KBS, "24"),
        Station("kbs-cool", "KBS", "쿨FM (2FM)", "FM 89.1", Kind.KBS, "25"),
        Station("mbc-sfm", "MBC", "표준FM", "FM 95.9", Kind.MBC, "sfm"),
        Station("mbc-fm4u", "MBC", "FM4U", "FM 91.9", Kind.MBC, "mfm"),
        Station("mbc-chm", "MBC", "올댓뮤직", "인터넷 전용", Kind.MBC, "chm"),
        // EBS FM은 보이는 라디오(영상) 스트림이라 데이터를 약 0.6Mbps 씀 (소리만 재생)
        Station("ebs-fm", "EBS", "FM", "FM 104.5", Kind.DIRECT, "https://ebsonair.ebs.co.kr/fmradiofamilypc/familypc1m/playlist.m3u8"),
        Station("cbs-music", "CBS", "음악FM", "FM 93.9", Kind.DIRECT, "https://m-aac.cbs.co.kr/mweb_cbs939/_definst_/cbs939.stream/playlist.m3u8")
    )

    fun byId(id: String?): Station? = ALL.firstOrNull { it.id == id }
}
