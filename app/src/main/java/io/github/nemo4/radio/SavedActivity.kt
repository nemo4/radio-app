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
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * 저장한 곡 화면 (메인 위쪽 바 오른쪽 버튼으로 열림)
 * - 선곡표에서 ＋로 담은 곡, 최근에 담은 곡이 위
 * - 곡을 누르면: YouTube Music에서 듣기 / YouTube에서 찾기 / 삭제
 *   (검색 주소를 여는 방식이라 앱이 깔려 있으면 앱으로, 없으면 브라우저로 열림)
 */
class SavedActivity : AppCompatActivity() {

    companion object {
        fun open(context: Context) = context.startActivity(Intent(context, SavedActivity::class.java))

        private val COLOR_BG = Color.parseColor("#0F1012")
        private val COLOR_SUB = Color.parseColor("#ADB5BD")
        private val COLOR_CARD = Color.parseColor("#1E2125")
        private val COLOR_LINE = Color.parseColor("#2A2D32")
    }

    private lateinit var listBox: LinearLayout
    private lateinit var message: TextView
    private lateinit var countText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val songs = SongStore.all(this)
        countText.text = if (songs.isEmpty()) "" else "${songs.size}곡"
        listBox.removeAllViews()
        if (songs.isEmpty()) {
            message.visibility = View.VISIBLE
            return
        }
        message.visibility = View.GONE
        songs.forEachIndexed { i, s ->
            if (i > 0) listBox.addView(View(this).apply { setBackgroundColor(COLOR_LINE) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(64) })
            listBox.addView(row(s), matchWidth())
        }
    }

    // ===== 곡을 눌렀을 때 =====
    private fun showActions(s: SongStore.Saved) {
        val query = listOf(s.title, s.artist).filter { it.isNotBlank() }.joinToString(" ")
        AlertDialog.Builder(this)
            .setTitle(s.title)
            .setItems(arrayOf("YouTube Music에서 듣기", "YouTube에서 찾기", "삭제")) { _, which ->
                when (which) {
                    0 -> openUrl("https://music.youtube.com/search?q=" + Uri.encode(query))
                    1 -> openUrl("https://www.youtube.com/results?search_query=" + Uri.encode(query))
                    2 -> confirmDelete(s)
                }
            }
            .show()
    }

    private fun confirmDelete(s: SongStore.Saved) {
        AlertDialog.Builder(this)
            .setMessage("'${s.title}'을(를) 저장한 곡에서 지울까요?")
            .setPositiveButton("삭제") { _, _ ->
                SongStore.remove(this, s.key)
                render()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, "열 수 있는 앱이 없습니다", Toast.LENGTH_SHORT).show()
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
            contentDescription = "뒤로"
            isClickable = true
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        top.addView(text("저장한 곡", 19f, Color.WHITE, bold = true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        countText = text("", 13f, COLOR_SUB).apply { setPadding(0, 0, dp(8), 0) }
        top.addView(countText)
        content.addView(top, matchWidth().apply { bottomMargin = dp(8) })

        message = text("아직 저장한 곡이 없습니다.\n선곡표에서 곡 옆의 ＋를 눌러 담아 보세요.", 14f, COLOR_SUB).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(48), 0, dp(16))
            setLineSpacing(0f, 1.3f)
            visibility = View.GONE
        }
        content.addView(message, matchWidth())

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

    /** 곡 한 줄: 앨범 이미지 + 제목·가수 + 방송·프로그램·날짜 */
    private fun row(s: SongStore.Saved): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
            isClickable = true
            val ripple = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
            setBackgroundResource(ripple.resourceId)
            setOnClickListener { showActions(s) }
        }
        val art = FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setColor(COLOR_CARD) }
            clipToOutline = true
        }
        art.addView(text("♪", 18f, COLOR_SUB).apply { gravity = Gravity.CENTER },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        art.addView(img, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        ImageLoader.load(s.image, img) { }
        row.addView(art, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(16) })

        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(s.title, 15f, Color.WHITE, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        texts.addView(text(s.artist, 13f, COLOR_SUB).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(3), 0, 0)
        })
        // 어디서 들었는지: 방송 · 프로그램 · 12/29 10:55
        val date = s.date?.takeIf { it.length == 8 }?.let { "${it.substring(4, 6).toInt()}/${it.substring(6, 8).toInt()}" }
        val whenText = listOfNotNull(date, s.time).joinToString(" ")
        val from = listOfNotNull(s.station.ifEmpty { null }, s.program, whenText.ifEmpty { null }).joinToString(" · ")
        texts.addView(text(from, 11f, Color.parseColor("#868E96")).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(3), 0, 0)
        })
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return row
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
