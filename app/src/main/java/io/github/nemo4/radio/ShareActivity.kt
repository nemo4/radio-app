package io.github.nemo4.radio

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * 공유 받기: Shazam·YouTube Music 등에서 [공유 → NEMO 라디오]로 보낸 곡을 '저장한 곡'에 담는 화면
 * - 곡 정보 읽기
 *   - Shazam: 공유 문구 "제목(가수 제공) 링크" (영어는 "… by …")에서 읽음
 *     (Shazam 곡 페이지는 곡과 상관없는 기본 데이터를 보내고 자동 접속을 막아 쓰지 않음)
 *   - YouTube·YouTube Music 링크: 공개 oEmbed(제목·채널·썸네일)
 *   - 그 밖: "A - B" 형식, 못 읽으면 문구 전체를 제목 칸에
 *   - 앨범 이미지가 없으면 애플 공개 iTunes 검색 API로 찾음 (가수 이름이 맞을 때만)
 * - 저장 전에 제목·가수를 고칠 수 있음 (⇅로 서로 바꾸기)
 * - 마지막으로 들은 방송과 지금 프로그램을 '어디서 들었는지'로 함께 저장 (체크 해제 가능)
 */
class ShareActivity : AppCompatActivity() {

    companion object {
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android) NemoRadio/1.0"
        private val COLOR_BG = Color.parseColor("#0F1012")
        private val COLOR_SUB = Color.parseColor("#ADB5BD")
        private val COLOR_CARD = Color.parseColor("#1E2125")
        private val COLOR_ACCENT = Color.parseColor("#845EF7")
        private val URL_RE = Regex("""https?://\S+""")
    }

    /** 공유에서 읽어 낸 곡 정보 */
    private class Found(val title: String, val artist: String, val image: String?)

    private val background = Executors.newSingleThreadExecutor()

    private lateinit var image: ImageView
    private lateinit var status: TextView
    private lateinit var titleEdit: EditText
    private lateinit var artistEdit: EditText
    private lateinit var fromCheck: CheckBox

    private var foundImage: String? = null
    private var station: Station? = null
    private var program: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        val text = intent?.takeIf { it.action == Intent.ACTION_SEND }?.getStringExtra(Intent.EXTRA_TEXT)?.trim()
        if (text.isNullOrEmpty()) {
            Toast.makeText(this, "공유받은 내용이 없습니다", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()
        setContentView(buildUi())

        // 먼저 문구만으로 채워 두고, 링크에서 더 정확한 정보를 받으면 바꿈
        fill(parseText(text, subject))
        // 어디서 들었는지: 마지막으로 들은 방송
        station = Stations.byId(
            getSharedPreferences("radio", MODE_PRIVATE).getString("recent", "")?.split(',')?.firstOrNull()
        )
        updateFrom()

        status.text = "곡 정보를 확인하는 중…"
        background.execute {
            val url = URL_RE.find(text)?.value?.trimEnd('.', ',', ')')
            val parsed = parseText(text, subject)
            val fromLink = url?.let { runCatching { fromLink(it) }.getOrNull() }
            val best = fromLink ?: parsed
            // 앨범 이미지 찾기 (링크에서 못 받았을 때)
            val art = best.image ?: runCatching { itunesImage(best.title, best.artist) }.getOrNull()
            val info = station?.let { runCatching { ProgramGuide.info(it) }.getOrNull() }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (fromLink != null) fill(fromLink)
                if (art != null && foundImage == null) {
                    foundImage = art
                    ImageLoader.load(art, image) { }
                }
                status.text = if (best.artist.isNotEmpty()) "곡 정보를 읽었습니다. 맞는지 보고 저장하세요."
                else "제목·가수를 맞게 고친 뒤 저장하세요."
                program = info?.title
                updateFrom()
            }
        }
    }

    override fun onDestroy() {
        background.shutdownNow()
        super.onDestroy()
    }

    private fun fill(f: Found) {
        titleEdit.setText(f.title)
        artistEdit.setText(f.artist)
        if (f.image != null) {
            foundImage = f.image
            ImageLoader.load(f.image, image) { }
        }
    }

    private fun updateFrom() {
        val s = station
        if (s == null) {
            fromCheck.visibility = View.GONE
            fromCheck.isChecked = false
            return
        }
        fromCheck.visibility = View.VISIBLE
        fromCheck.text = "들은 방송도 함께 저장: " + listOfNotNull(s.title, program).joinToString(" · ")
    }

    private fun save() {
        val title = titleEdit.text.toString().trim()
        val artist = artistEdit.text.toString().trim()
        if (title.isEmpty()) {
            titleEdit.error = "제목을 입력하세요"
            return
        }
        val withFrom = fromCheck.isChecked && station != null
        val now = System.currentTimeMillis()
        val hm = SimpleDateFormat("HH:mm", Locale.KOREA).apply { timeZone = TimeZone.getTimeZone("Asia/Seoul") }.format(Date(now))
        SongStore.add(this, SongStore.Saved(
            title, artist, foundImage,
            if (withFrom) station!!.title else "",
            if (withFrom) program else null,
            ProgramGuide.ymd(now), hm, now
        ))
        Toast.makeText(this, "저장한 곡에 담았습니다", Toast.LENGTH_SHORT).show()
        finish()
    }

    // ===== 공유 문구 읽기 =====

    /** 링크 없이 문구만으로 추측 */
    private fun parseText(text: String, subject: String?): Found {
        val plain = URL_RE.replace(text, "").replace(Regex("""\s+"""), " ").trim()
        // Shazam 한국어 문구: "<제목>(<가수> 제공)"
        Regex("""^(.+)\((.+?) 제공\)$""").find(plain)?.let {
            return Found(it.groupValues[1].trim(), it.groupValues[2].trim(), null)
        }
        // Shazam 영어 문구: "I used Shazam to discover <제목> by <가수>."
        Regex("""discover (.+) by (.+?)\.?$""", RegexOption.IGNORE_CASE).find(plain)?.let {
            return Found(it.groupValues[1].trim(), it.groupValues[2].trim(), null)
        }
        val candidate = listOfNotNull(subject, plain).firstOrNull { it.isNotBlank() } ?: ""
        // "<제목> - <가수>" 형식
        val dash = candidate.split(" - ", limit = 2)
        if (dash.size == 2) return Found(dash[0].trim(), dash[1].trim(), null)
        return Found(candidate, "", null)
    }

    /** 링크로 정확한 정보 받기 (못 받으면 null) */
    private fun fromLink(url: String): Found? {
        val host = runCatching { URL(url).host.lowercase() }.getOrNull() ?: return null
        return when {
            "youtube.com" in host || host == "youtu.be" -> fromYoutube(url)
            else -> null
        }
    }

    /** iTunes 검색으로 앨범 이미지 (가수 이름이 맞는 첫 결과, 600px) */
    private fun itunesImage(title: String, artist: String): String? {
        if (title.isBlank() || artist.isBlank()) return null
        val q = URLEncoder.encode("$title $artist", "UTF-8")
        val results = JSONObject(get("https://itunes.apple.com/search?entity=song&limit=10&term=$q")).optJSONArray("results") ?: return null
        val want = artist.lowercase().replace(" ", "")
        for (i in 0 until results.length()) {
            val o = results.optJSONObject(i) ?: continue
            val name = o.optString("artistName").lowercase().replace(" ", "")
            if (name.isEmpty() || !(name.contains(want) || want.contains(name))) continue
            return o.optString("artworkUrl100").ifEmpty { null }?.replace("100x100bb", "600x600bb")
        }
        return null
    }

    private fun fromYoutube(url: String): Found? {
        val json = JSONObject(get("https://www.youtube.com/oembed?format=json&url=" + URLEncoder.encode(url, "UTF-8")))
        var title = json.optString("title").trim()
        val artist = json.optString("author_name").removeSuffix(" - Topic").trim()
        if (title.isEmpty()) return null
        // "가수 - 제목 (Official Video)" 같은 영상 제목 정리
        val parts = title.split(" - ", limit = 2)
        if (parts.size == 2 && parts[0].trim().equals(artist, ignoreCase = true)) title = parts[1].trim()
        title = title.replace(Regex("""\s*[(\[](official|mv|m/v|lyric|audio|visualizer|4k)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE), "").trim()
        return Found(title, artist, json.optString("thumbnail_url").ifEmpty { null })
    }

    private fun htmlDecode(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&#x27;", "'").replace("&lt;", "<").replace("&gt;", ">")

    private fun get(address: String): String {
        val conn = URL(address).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", USER_AGENT)
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    // ===== 화면 구성 =====
    private fun buildUi(): View {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(text("←", 22f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            contentDescription = "닫기"
            isClickable = true
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        top.addView(text("저장한 곡에 담기", 19f, Color.WHITE, bold = true))
        content.addView(top, matchWidth().apply { bottomMargin = dp(16) })

        // 앨범 이미지
        val art = FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(COLOR_CARD) }
            clipToOutline = true
        }
        art.addView(text("♪", 36f, COLOR_SUB).apply { gravity = Gravity.CENTER },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        art.addView(image, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        content.addView(art, LinearLayout.LayoutParams(dp(120), dp(120)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(12)
        })

        status = text("", 13f, COLOR_SUB).apply { gravity = Gravity.CENTER }
        content.addView(status, matchWidth().apply { bottomMargin = dp(16) })

        content.addView(text("제목", 13f, COLOR_SUB), matchWidth())
        titleEdit = edit()
        content.addView(titleEdit, matchWidth().apply { bottomMargin = dp(12) })

        // 가수 + ⇅(제목과 바꾸기)
        val artistHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        artistHead.addView(text("가수", 13f, COLOR_SUB), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        artistHead.addView(text("⇅ 제목과 바꾸기", 13f, COLOR_ACCENT).apply {
            isClickable = true
            setPadding(dp(8), dp(4), 0, dp(4))
            setOnClickListener {
                val t = titleEdit.text.toString()
                titleEdit.setText(artistEdit.text.toString())
                artistEdit.setText(t)
            }
        })
        content.addView(artistHead, matchWidth())
        artistEdit = edit()
        content.addView(artistEdit, matchWidth().apply { bottomMargin = dp(12) })

        fromCheck = CheckBox(this).apply {
            isChecked = true
            setTextColor(COLOR_SUB)
            textSize = 13f
        }
        content.addView(fromCheck, matchWidth().apply { bottomMargin = dp(20) })

        content.addView(text("저장", 16f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(14))
            background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(COLOR_ACCENT) }
            isClickable = true
            setOnClickListener { save() }
        }, matchWidth())

        val scroll = ScrollView(this).apply {
            setBackgroundColor(COLOR_BG)
            isFillViewport = true
            addView(content)
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        return scroll
    }

    private fun edit() = EditText(this).apply {
        setTextColor(Color.WHITE)
        setHintTextColor(COLOR_SUB)
        textSize = 16f
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT
    }

    private fun text(value: String, sizeSp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = sizeSp
        setTextColor(color)
        includeFontPadding = false
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun matchWidth() =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
