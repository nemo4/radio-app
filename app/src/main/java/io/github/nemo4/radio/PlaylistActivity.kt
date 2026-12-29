package io.github.nemo4.radio

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.concurrent.Executors

/**
 * 선곡표 화면: 지금(마지막으로 받은) 프로그램의 오늘 선곡표
 * - 위쪽: ← 뒤로 + 프로그램 이미지·이름·방송·날짜 + 새로고침
 * - 아래: 곡 목록 (최근 곡이 위, 앨범 이미지·제목·가수·나온 시각)
 * - EBS처럼 앱 안 선곡표가 안 되는 방송은 프로그램 홈페이지 열기 버튼을 보여 줌
 */
class PlaylistActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_STATION = "station"

        fun open(context: Context, stationId: String) {
            context.startActivity(Intent(context, PlaylistActivity::class.java).putExtra(EXTRA_STATION, stationId))
        }

        private val COLOR_BG = Color.parseColor("#0F1012")
        private val COLOR_SUB = Color.parseColor("#ADB5BD")
        private val COLOR_CARD = Color.parseColor("#1E2125")
        private val COLOR_LINE = Color.parseColor("#2A2D32")
        private val COLOR_ACCENT = Color.parseColor("#845EF7")
    }

    private val background = Executors.newSingleThreadExecutor()
    private lateinit var station: Station

    private lateinit var headImage: ImageView
    private lateinit var headTitle: TextView
    private lateinit var headSub: TextView
    private lateinit var listBox: LinearLayout
    private lateinit var message: TextView
    private lateinit var homeBtn: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        val found = Stations.byId(intent.getStringExtra(EXTRA_STATION))
        if (found == null) {
            finish()
            return
        }
        station = found
        setContentView(buildUi())
        load()
    }

    override fun onDestroy() {
        background.shutdownNow()
        super.onDestroy()
    }

    // ===== 불러오기 =====
    private fun load() {
        showMessage("선곡표를 불러오는 중…")
        homeBtn.visibility = View.GONE
        listBox.removeAllViews()
        background.execute {
            val info = ProgramGuide.info(station)
            val result: Result<List<Playlist.Song>>? = if (info?.key != null && Playlist.supported(station)) {
                runCatching { Playlist.fetch(station, info.key, info.date) }
            } else null
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                showHeader(info)
                when {
                    info == null -> showMessage("지금 프로그램 정보를 받지 못했습니다.\n잠시 뒤 새로고침해 보세요.")
                    !Playlist.supported(station) -> {
                        showMessage("${station.brand}는 선곡표를 홈페이지 게시판에만 올려서\n앱에서는 바로 볼 수 없습니다.")
                        info.key?.let { url -> showHomeButton(url) }
                    }
                    result == null -> showMessage("이 프로그램의 선곡표 정보를 찾지 못했습니다.")
                    result.isFailure -> showMessage("선곡표를 받지 못했습니다.\n잠시 뒤 새로고침해 보세요.")
                    else -> showSongs(result.getOrThrow())
                }
            }
        }
    }

    private fun showHeader(info: ProgramGuide.Info?) {
        headTitle.text = info?.title ?: station.title
        val date = info?.date?.let { "${it.substring(4, 6).toInt()}월 ${it.substring(6, 8).toInt()}일" } ?: ""
        headSub.text = listOf(station.title, station.freq, date).filter { it.isNotEmpty() }.joinToString(" · ")
        ImageLoader.load(info?.image, headImage) { }
    }

    private fun showSongs(songs: List<Playlist.Song>) {
        listBox.removeAllViews()
        if (songs.isEmpty()) {
            showMessage("아직 올라온 선곡표가 없습니다.\n방송 중이거나 끝난 뒤에 채워집니다.")
            return
        }
        message.visibility = View.GONE
        songs.forEachIndexed { i, song ->
            if (i > 0) listBox.addView(View(this).apply { setBackgroundColor(COLOR_LINE) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(64) })
            listBox.addView(songRow(song), matchWidth())
        }
    }

    private fun showMessage(text: String) {
        message.text = text
        message.visibility = View.VISIBLE
    }

    private fun showHomeButton(url: String) {
        homeBtn.visibility = View.VISIBLE
        homeBtn.setOnClickListener {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        }
    }

    // ===== 화면 구성 =====
    private fun buildUi(): View {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }

        // 위쪽 줄: ← 뒤로 · 선곡표 · 새로고침
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(iconButton("←", "뒤로") { finish() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        top.addView(text("선곡표", 19f, Color.WHITE, bold = true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(iconButton("↻", "새로고침") { load() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        content.addView(top, matchWidth().apply { bottomMargin = dp(8) })

        // 프로그램 머리: 이미지 + 이름 + 방송·날짜
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val art = FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(COLOR_CARD) }
            clipToOutline = true
        }
        art.addView(text(station.brand, 15f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        headImage = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        art.addView(headImage, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        head.addView(art, LinearLayout.LayoutParams(dp(72), dp(72)).apply { marginEnd = dp(14) })
        val headText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        headTitle = text(station.title, 18f, Color.WHITE, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        headSub = text("", 13f, COLOR_SUB).apply { setPadding(0, dp(4), 0, 0) }
        headText.addView(headTitle)
        headText.addView(headSub)
        head.addView(headText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(head, matchWidth().apply { bottomMargin = dp(16) })

        // 안내 문구 + (EBS) 홈페이지 버튼
        message = text("", 14f, COLOR_SUB).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(32), 0, dp(16))
            setLineSpacing(0f, 1.3f)
        }
        content.addView(message, matchWidth())
        homeBtn = text("홈페이지에서 선곡표 보기", 15f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), dp(12))
            background = GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(COLOR_ACCENT) }
            isClickable = true
            visibility = View.GONE
        }
        content.addView(homeBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })

        // 곡 목록
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(listBox, matchWidth())

        val scroll = ScrollView(this).apply {
            setBackgroundColor(COLOR_BG)
            isFillViewport = true
            addView(content)
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        return scroll
    }

    /** 곡 한 줄: 앨범 이미지 + 제목·가수 + 나온 시각 */
    private fun songRow(song: Playlist.Song): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        val art = FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setColor(COLOR_CARD) }
            clipToOutline = true
        }
        art.addView(text("♪", 18f, COLOR_SUB).apply { gravity = Gravity.CENTER },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        art.addView(img, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        ImageLoader.load(song.image, img) { }
        row.addView(art, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(16) })

        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(song.title, 15f, Color.WHITE, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        texts.addView(text(song.artist, 13f, COLOR_SUB).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(3), 0, 0)
        })
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        song.time?.let { row.addView(text(it, 12f, COLOR_SUB).apply { setPadding(dp(8), 0, 0, 0) }) }
        return row
    }

    private fun iconButton(label: String, desc: String, onClick: () -> Unit) = text(label, 22f, Color.WHITE).apply {
        gravity = Gravity.CENTER
        contentDescription = desc
        isClickable = true
        isFocusable = true
        val ripple = android.util.TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
        setBackgroundResource(ripple.resourceId)
        setOnClickListener { onClick() }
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
