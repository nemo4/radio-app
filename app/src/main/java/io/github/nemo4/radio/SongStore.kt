package io.github.nemo4.radio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 저장한 곡 (선곡표에서 ＋로 담은 곡, 나중에 들어 보기용)
 * - 이 기기에만 저장 (SharedPreferences "radio"의 "saved_songs", JSON 배열), 앱을 지우면 함께 지워짐
 * - 같은 곡(제목+가수)은 한 번만 저장, 최근에 저장한 곡이 앞
 * - 최대 500곡 (넘으면 오래된 곡부터 지움)
 */
object SongStore {
    private const val PREFS = "radio"
    private const val KEY = "saved_songs"
    private const val MAX = 500

    class Saved(
        val title: String,
        val artist: String,
        val image: String?,
        val station: String,   // 방송 이름 (예: SBS 파워FM)
        val program: String?,  // 프로그램 이름
        val date: String?,     // 방송 날짜 yyyyMMdd
        val time: String?,     // 나온 시각 HH:mm
        val savedAt: Long
    ) {
        val key: String get() = keyOf(title, artist)
    }

    fun keyOf(title: String, artist: String) = (title.trim() + "\u0000" + artist.trim()).lowercase()

    fun all(context: Context): List<Saved> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                Saved(
                    o.optString("title"), o.optString("artist"), o.optString("image").ifEmpty { null },
                    o.optString("station"), o.optString("program").ifEmpty { null },
                    o.optString("date").ifEmpty { null }, o.optString("time").ifEmpty { null },
                    o.optLong("savedAt")
                )
            }.filter { it.title.isNotBlank() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun keys(context: Context): Set<String> = all(context).map { it.key }.toSet()

    fun contains(context: Context, title: String, artist: String) = keyOf(title, artist) in keys(context)

    fun add(context: Context, song: Saved) {
        val list = listOf(song) + all(context).filter { it.key != song.key }
        save(context, list.take(MAX))
    }

    fun remove(context: Context, key: String) {
        save(context, all(context).filter { it.key != key })
    }

    private fun save(context: Context, list: List<Saved>) {
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(JSONObject().apply {
                put("title", s.title); put("artist", s.artist); put("image", s.image ?: "")
                put("station", s.station); put("program", s.program ?: "")
                put("date", s.date ?: ""); put("time", s.time ?: ""); put("savedAt", s.savedAt)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }
}
