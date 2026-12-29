package io.github.nemo4.radio

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 프로그램 선곡표 (방송사 홈페이지의 선곡표 화면이 쓰는 주소에서 받아 옴)
 * - KBS: kong2017 select_song_list (program_code, 날짜 yyyyMMdd) — 나온 시각 있음
 * - SBS: radio-api/playlist/{vodId}/{yyyyMMdd} — 나온 시각 있음
 * - MBC: miniapi music/trackList (bid·gid, 날짜 yyyy-MM-dd) — 순서만 있음
 * - CBS: program/playlist/{프로그램 id} (날짜 yyyy-MM-dd) — 나온 시각 있음, 앨범 이미지 주소는 쓸 수 없는 형식이라 뺌
 * - EBS: 게시판 글로만 올라와 지원 안 함 (화면에서 프로그램 홈페이지를 열게 함)
 * - 결과는 최근 곡이 위로 오게 정렬. 네트워크를 쓰므로 화면 스레드가 아닌 곳에서 호출
 */
object Playlist {
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android) NemoRadio/1.0"

    /** 곡 하나: 나온 시각(HH:mm, 모르면 null), 앨범 이미지(없으면 null), sort는 정렬용(클수록 최근) */
    class Song(val title: String, val artist: String, val time: String?, val image: String?, val sort: String = "")

    /** 이 방송사가 앱 안 선곡표를 지원하는지 */
    fun supported(station: Station) = station.brand in setOf("KBS", "SBS", "MBC", "CBS")

    /** key·date는 ProgramGuide.Info에서 받은 값 (date: yyyyMMdd) */
    fun fetch(station: Station, key: String, date: String): List<Song> = when (station.brand) {
        "KBS" -> kbs(key, date)
        "SBS" -> sbs(key, date)
        "MBC" -> mbc(key, date)
        "CBS" -> cbs(key, date)
        else -> emptyList()
    }

    // KBS: items[] {song_title, artist, timestamp(yyyyMMddHHmmss), album_image}
    private fun kbs(programCode: String, date: String): List<Song> {
        val json = JSONObject(get("https://kong2017.kbs.co.kr/api/mobile/select_song_list?program_code=${enc(programCode)}&rtype=json&request_date=$date&page=1&page_size=100"))
        return list(json.optJSONArray("items")) {
            Song(it.optString("song_title"), it.optString("artist"), hhmmFromStamp(it.optString("timestamp")), it.optString("album_image").https(), it.optString("timestamp"))
        }
    }

    // SBS: data.playlist[] {SONG_TITLE, ARTIST_NAME, START_TIME(yyyyMMddHHmmss), ALBUM_IMG}
    private fun sbs(vodId: String, date: String): List<Song> {
        val json = JSONObject(get("https://apis.sbs.co.kr/radio-api/playlist/${enc(vodId)}/$date"))
        return list(json.optJSONObject("data")?.optJSONArray("playlist")) {
            Song(it.optString("SONG_TITLE"), it.optString("ARTIST_NAME"), hhmmFromStamp(it.optString("START_TIME")), it.optString("ALBUM_IMG").https(), it.optString("START_TIME"))
        }
    }

    // MBC: tList[] {TrackTitle, ArtistName, TR_IDX(순서), AlbumImageUrl}, key = "BroadCastID|ProgramGroupID"
    private fun mbc(key: String, date: String): List<Song> {
        val bid = key.substringBefore('|')
        val gid = key.substringAfter('|', "")
        val day = "${date.substring(0, 4)}-${date.substring(4, 6)}-${date.substring(6, 8)}"
        val json = JSONObject(get("https://miniapi.imbc.com/music/trackList?bid=${enc(bid)}&gid=${enc(gid)}&BroadDate=$day"))
        return list(json.optJSONArray("tList")) {
            Song(it.optString("TrackTitle"), it.optString("ArtistName"), null, it.optString("AlbumImageUrl").https(), "%06d".format(it.optInt("TR_IDX")))
        }
    }

    // CBS: songList[] {title, artist, startTime(HH:mm:ss)}
    private fun cbs(programId: String, date: String): List<Song> {
        val day = "${date.substring(0, 4)}-${date.substring(4, 6)}-${date.substring(6, 8)}"
        val json = JSONObject(get("https://www.cbs.co.kr/program/playlist/${enc(programId)}?order=desc&date=$day&returnType=ajax"))
        return list(json.optJSONArray("songList")) {
            val t = it.optString("startTime")
            Song(it.optString("title").trim(), it.optString("artist").trim(), if (t.length >= 5) t.substring(0, 5) else null, null, t)
        }
    }

    // ===== 도우미 =====
    /** JSON 배열 → 곡 목록 (제목 없는 항목은 빼고, 최근 곡이 위로) */
    private fun list(arr: JSONArray?, map: (JSONObject) -> Song): List<Song> {
        if (arr == null) return emptyList()
        val songs = (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(map) }.filter { it.title.isNotBlank() }
        return songs.sortedByDescending { it.sort }
    }

    /** yyyyMMddHHmmss → HH:mm */
    private fun hhmmFromStamp(s: String): String? = if (s.length >= 12) "${s.substring(8, 10)}:${s.substring(10, 12)}" else null

    private fun String.https(): String? = when {
        startsWith("https://") -> this
        startsWith("http://") -> "https://" + removePrefix("http://")
        else -> null
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun get(address: String): String {
        val conn = URL(address).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
