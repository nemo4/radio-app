package io.github.nemo4.radio

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * 지금 방송 중인 프로그램 이름·이미지 (방송사 홈페이지가 쓰는 주소에서 받아 옴)
 * - SBS·KBS·EBS: '지금 방송' 응답을 그대로 씀
 * - MBC: 주간 편성표(요일·시작 시각·방송 시간), CBS: 오늘 편성표(시작·끝 시각)로 지금 시각에 맞는 프로그램을 계산
 * - 받은 이름은 그 프로그램이 끝날 때까지(최대 30분) 기억, 실패하면 5분 뒤 다시 시도
 * - 방송사 주소가 바뀌어 실패해도 이름만 안 나올 뿐 재생에는 영향 없음
 * - 네트워크를 쓰므로 화면 스레드가 아닌 곳에서 호출 (cached 제외)
 */
object ProgramGuide {
    private val SEOUL: TimeZone = TimeZone.getTimeZone("Asia/Seoul")
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android) NemoRadio/1.0"
    private const val MIN = 60_000L
    private const val DAYS = "일월화수목금토" // Calendar.SUNDAY(1)부터

    private class Entry(val title: String, val until: Long, val image: String?, val key: String?, val date: String?)

    /**
     * 받아 온 결과: 프로그램 이름, 끝나는 시각, 이미지 주소(없으면 null),
     * 선곡표용 프로그램 키(방송사마다 형식이 다름, Playlist 참고), 방송 날짜(yyyyMMdd)
     */
    private class Found(val title: String, val end: Long, val image: String?, val key: String? = null, val date: String? = null)

    /** 지금 프로그램 정보 (선곡표 화면용) */
    class Info(val title: String, val image: String?, val key: String?, val date: String)

    private val cache = ConcurrentHashMap<String, Entry>()

    // 편성표 (여러 채널이 같이 씀)
    @Volatile private var mbc: Pair<JSONArray, Long>? = null      // 편성표, 받은 시각
    @Volatile private var cbs: Pair<JSONObject, String>? = null   // 편성표, 날짜(yyyy-MM-dd)

    /** 기억해 둔 프로그램 이름 (네트워크 안 씀, 없으면 null) */
    fun cached(stationId: String?): String? = cache[stationId]?.title?.ifEmpty { null }

    /** 기억해 둔 프로그램 이미지 주소 (네트워크 안 씀, 없으면 null) */
    fun cachedImage(stationId: String?): String? = cache[stationId]?.takeIf { it.title.isNotEmpty() }?.image

    /** 지금 프로그램 정보 (필요하면 받아 옴, 모르면 null) — 네트워크를 쓰므로 화면 스레드가 아닌 곳에서 */
    fun info(station: Station): Info? {
        current(station)
        val e = cache[station.id] ?: return null
        if (e.title.isEmpty()) return null
        return Info(e.title, e.image, e.key, e.date ?: ymd(System.currentTimeMillis()))
    }

    /** 지금 프로그램 이름 (기억한 값이 있으면 그것, 없으면 받아 옴) */
    @Synchronized
    fun current(station: Station): String? {
        val now = System.currentTimeMillis()
        cache[station.id]?.let { if (now < it.until) return it.title.ifEmpty { null } }
        val found = try { fetch(station, now) } catch (e: Exception) { null }
        val entry = if (found != null && found.title.isNotBlank()) {
            // 끝나는 시각 30초 뒤에 다시 확인 (최소 1분, 최대 30분)
            val until = (found.end + 30_000).coerceIn(now + MIN, now + 30 * MIN)
            Entry(found.title.trim(), until, found.image?.takeIf { it.startsWith("https://") }, found.key, found.date)
        } else {
            val old = cache[station.id]
            Entry(old?.title ?: "", now + 5 * MIN, old?.image, old?.key, old?.date)
        }
        cache[station.id] = entry
        return entry.title.ifEmpty { null }
    }

    private fun fetch(s: Station, now: Long): Found? = when (s.id) {
        "sbs-power" -> sbs("S07", now)
        "sbs-love" -> sbs("S08", now)
        "mbc-sfm" -> mbc("STFM", now)
        "mbc-fm4u" -> mbc("FM4U", now)
        "mbc-chm" -> mbc("CHAM", now)
        "ebs-fm" -> ebs(now)
        "cbs-music" -> cbs("musicfm", now)
        else -> if (s.kind == Kind.KBS) kbs(s.source, now) else null
    }

    // SBS: 끝나는 시각을 주지 않으므로 10분마다 다시 확인
    // 이미지: thumbs.640 (640×360), 없으면 thumbimg
    private fun sbs(channel: String, now: Long): Found? {
        val json = JSONObject(get("https://apis.sbs.co.kr/play-api/1.0/onair/channel/$channel?v_type=2&platform=pcweb&protocol=hls&ssl=Y"))
        val info = json.optJSONObject("onair")?.optJSONObject("info") ?: return null
        val title = info.optString("title")
        val image = info.optJSONObject("thumbs")?.optString("640").orEmpty().ifEmpty { info.optString("thumbimg") }
        // 선곡표 키: programid의 첫 글자를 V로 바꾼 값 (SBS 홈페이지와 같은 규칙)
        val pid = info.optString("programid")
        val key = if (pid.length > 1) "V" + pid.substring(1) else null
        return if (title.isEmpty()) null else Found(title, now + 10 * MIN, image.ifEmpty { null }, key, ymd(now))
    }

    // KBS: service_start_time·service_end_time 형식 "HHmmssff" (예: 09570000 = 9시 57분), 이미지 image_w (640×360)
    private fun kbs(channelCode: String, now: Long): Found? {
        val arr = JSONArray(get("https://static.api.kbs.co.kr/mediafactory/v1/schedule/onair_now?rtype=json&local_station_code=00&channel_code=$channelCode"))
        val item = arr.optJSONObject(0)?.optJSONArray("schedules")?.optJSONObject(0) ?: return null
        val title = item.optString("program_title")
        val start = item.optString("service_start_time")
        val end = item.optString("service_end_time")
        var until = now + 10 * MIN
        if (end.length >= 4) {
            val day = dayStart(now, 0)
            var endAt = day + hhmm(end.substring(0, 4))
            if (start.length >= 4 && endAt <= day + hhmm(start.substring(0, 4))) endAt += 24 * 60 * MIN // 자정을 넘기는 프로그램
            if (endAt > now) until = endAt
        }
        // 선곡표 키: program_code, 날짜: program_planned_date(yyyyMMdd)
        val date = item.optString("program_planned_date").takeIf { it.length == 8 } ?: ymd(now)
        return if (title.isEmpty()) null else Found(title, until, item.optString("image_w").ifEmpty { null }, item.optString("program_code").ifEmpty { null }, date)
    }

    // EBS: nowProgram.title, end "HH:mm", 이미지 programThumbnail (경로만 있어 static.ebs.co.kr/images를 앞에 붙임)
    private fun ebs(now: Long): Found? {
        val p = JSONObject(get("https://www.ebs.co.kr/onair/cururentOnair.json?channelCd=RADIO")).optJSONObject("nowProgram") ?: return null
        val title = p.optString("title")
        var until = now + 10 * MIN
        val end = p.optString("end").replace(":", "")
        if (end.length == 4) {
            var endAt = dayStart(now, 0) + hhmm(end)
            if (endAt <= now - 12 * 60 * MIN) endAt += 24 * 60 * MIN
            if (endAt > now) until = endAt
        }
        val thumb = p.optString("programThumbnail").takeIf { it.startsWith("/") && it != "null" }
        // EBS는 선곡표를 게시판 글로만 올려서, 키 대신 프로그램 홈페이지 주소를 넣음 (선곡표 화면에서 브라우저로 열기)
        val home = p.optString("homepageUrl").takeIf { it.startsWith("https://") }
        return if (title.isEmpty()) null else Found(title, until, thumb?.let { "https://static.ebs.co.kr/images$it" }, home, ymd(now))
    }

    // MBC: 주간 편성표 Programs[] {Channel, LiveDays(월~일), StartTime(HHmm), RunningTime(분), ProgramTitle}
    // 이미지: ThumbnailPicture (240×240 정사각형), 없으면 Picture
    private fun mbc(channel: String, now: Long): Found? {
        val list = mbc?.takeIf { now - it.second < 6 * 60 * MIN }?.first
            ?: JSONObject(get("https://miniunit.imbc.com/Schedule?rtype=json")).getJSONArray("Programs").also { mbc = it to now }
        // 어제 시작해 자정을 넘긴 프로그램도 찾도록 어제·오늘 둘 다 봄
        for (offset in intArrayOf(0, -1)) {
            val day = dayStart(now, offset)
            val dayName = dayName(day)
            for (i in 0 until list.length()) {
                val p = list.optJSONObject(i) ?: continue
                if (p.optString("Channel") != channel || p.optString("LiveDays") != dayName) continue
                val st = p.optString("StartTime")
                val run = p.optString("RunningTime").toIntOrNull() ?: continue
                if (st.length != 4) continue
                val startAt = day + hhmm(st)
                val endAt = startAt + run * MIN
                if (now in startAt until endAt) {
                    val image = p.optString("ThumbnailPicture").ifEmpty { p.optString("Picture") }
                    // 선곡표 키: "BroadCastID|ProgramGroupID", 날짜: 그 프로그램이 시작한 날
                    val key = p.optString("BroadCastID") + "|" + p.optString("ProgramGroupID")
                    return Found(p.optString("ProgramTitle"), endAt, image.ifEmpty { null }?.replace("http://", "https://"), key, ymd(day))
                }
            }
        }
        return null
    }

    // CBS: 오늘 편성표 {fm, musicfm, joy4u}[] {startTime, endTime("HH:mm"), name}
    // 이미지: program.image.radioProfil (400×400), 없으면 vod (경로만 있어 www.cbs.co.kr을 앞에 붙임)
    private fun cbs(media: String, now: Long): Found? {
        val today = dateText(now)
        val json = cbs?.takeIf { it.second == today }?.first
            ?: JSONObject(post("https://www.cbs.co.kr/schedule/radio/ajax")).also { cbs = it to today }
        val list = json.optJSONArray(media) ?: return null
        val day = dayStart(now, 0)
        for (i in 0 until list.length()) {
            val p = list.optJSONObject(i) ?: continue
            val st = p.optString("startTime").replace(":", "")
            var en = p.optString("endTime").replace(":", "")
            if (st.length != 4 || en.length != 4) continue
            if (en == "2359") en = "2400" // 마지막 프로그램은 23:59로 끝남
            val startAt = day + hhmm(st)
            var endAt = day + hhmm(en)
            if (endAt <= startAt) endAt += 24 * 60 * MIN
            if (now in startAt until endAt) {
                val img = p.optJSONObject("program")?.optJSONObject("image")
                val path = img?.optString("radioProfil").orEmpty().ifEmpty { img?.optString("vod").orEmpty() }
                // 선곡표 키: program.id (예: cbs_P000635)
                val key = p.optJSONObject("program")?.optString("id")?.ifEmpty { null }
                return Found(p.optString("name"), endAt, if (path.startsWith("/")) "https://www.cbs.co.kr$path" else null, key, ymd(now))
            }
        }
        return null
    }

    // ===== 시간 계산 (서울 기준) =====
    private fun hhmm(t: String): Long = (t.substring(0, 2).toLong() * 60 + t.substring(2, 4).toLong()) * MIN

    private fun calendar(at: Long) = Calendar.getInstance(SEOUL).apply { timeInMillis = at }

    /** 오늘(+offset일) 0시 */
    private fun dayStart(now: Long, offset: Int): Long = calendar(now).apply {
        add(Calendar.DAY_OF_MONTH, offset)
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun dayName(at: Long): String = DAYS[calendar(at).get(Calendar.DAY_OF_WEEK) - 1].toString()

    /** yyyyMMdd (서울 기준) */
    fun ymd(at: Long): String = calendar(at).let {
        "%04d%02d%02d".format(it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1, it.get(Calendar.DAY_OF_MONTH))
    }

    private fun dateText(at: Long): String = calendar(at).let {
        "%04d-%02d-%02d".format(it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1, it.get(Calendar.DAY_OF_MONTH))
    }

    // ===== 네트워크 =====
    private fun get(address: String) = request(address, "GET")

    private fun post(address: String) = request(address, "POST")

    private fun request(address: String, method: String): String {
        val conn = URL(address).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/json")
            if (method == "POST") {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(0)
                conn.outputStream.close()
            }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code ($address)")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
