package io.github.nemo4.radio

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * 방송사 API에서 실제 스트림(m3u8) 주소를 받아 옴 (플레이어의 불러오기 스레드에서 실행됨)
 * - 받은 주소는 30분 동안 기억해 둠: HLS는 몇 초마다 목록을 다시 받는데, 그때마다 API를 부르지 않도록
 * - 재생 오류가 나면 PlaybackService가 clearCache()로 지우고 다시 받게 함 (토큰 만료 대비)
 */
object StreamResolver {
    // MBC는 운영자 n8n 중계 서버를 거침 (웹 radio.html과 같은 주소). ngrok 무료 주소라 경고 페이지 건너뛰기 헤더 필요
    private const val MBC_RELAY = "https://dennise-radiotoxic-uninimically.ngrok-free.dev/webhook/radio/mbc"
    private const val CACHE_MS = 30 * 60 * 1000L
    private const val USER_AGENT = "NemoRadio/1.0 (Android)"

    private val cache = ConcurrentHashMap<String, Pair<String, Long>>()

    fun clearCache() = cache.clear()

    /** nemo://<방송 id> 주소를 진짜 스트림 주소로 바꿈 (그 밖의 주소는 그대로) */
    @OptIn(UnstableApi::class)
    fun resolveSpec(spec: DataSpec): DataSpec {
        if (spec.uri.scheme != "nemo") return spec
        val station = Stations.byId(spec.uri.host) ?: throw IOException("알 수 없는 방송: ${spec.uri}")
        return spec.withUri(Uri.parse(resolve(station)))
    }

    @Throws(IOException::class)
    fun resolve(station: Station): String {
        if (station.kind == Kind.DIRECT) return station.source
        cache[station.id]?.let { (url, at) ->
            if (System.currentTimeMillis() - at < CACHE_MS) return url
        }
        val url = when (station.kind) {
            // SBS: 응답이 주소 한 줄 (토큰 약 12시간 유효)
            Kind.SBS -> firstUrlLine(get("https://apis.sbs.co.kr/play-api/1.0/livestream/${station.source}?protocol=hls&ssl=Y"))
            // KBS: JSON channel_item 중 media_type 'radio'의 service_url (토큰 약 48시간 유효)
            Kind.KBS -> parseKbs(get("https://cfpwwwapi.kbs.co.kr/api/v1/landing/live/channel_code/${station.source}"))
            // MBC: 중계 서버 응답 JSON {"url": "…m3u8"}
            Kind.MBC -> parseMbc(get("$MBC_RELAY?ch=${station.source}", mapOf("ngrok-skip-browser-warning" to "1")))
            Kind.DIRECT -> station.source
        } ?: throw IOException("${station.title}: 스트림 주소를 찾지 못했습니다")
        cache[station.id] = url to System.currentTimeMillis()
        return url
    }

    private fun get(address: String, headers: Map<String, String> = emptyMap()): String {
        val conn = URL(address).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", USER_AGENT)
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code ($address)")
            return conn.inputStream.bufferedReader().use { it.readText() }.trim()
        } finally {
            conn.disconnect()
        }
    }

    private fun firstUrlLine(text: String): String? =
        text.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("http://") || it.startsWith("https://") }

    // 'bora'(보이는 라디오 영상)는 빼고 라디오 주소 우선
    private fun parseKbs(text: String): String? {
        val items = JSONObject(text).optJSONArray("channel_item") ?: return null
        var fallback: String? = null
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val url = item.optString("service_url")
            if (url.isEmpty()) continue
            if (item.optString("media_type") == "radio") return url
            if (fallback == null) fallback = url
        }
        return fallback
    }

    private fun parseMbc(text: String): String? {
        val url = JSONObject(text).optString("url")
        return if (url.startsWith("https://")) url else null
    }
}
