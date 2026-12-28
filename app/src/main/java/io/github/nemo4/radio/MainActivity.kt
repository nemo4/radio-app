package io.github.nemo4.radio

import android.content.ComponentName
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

/**
 * 방송 고르기 화면
 * - 재생은 PlaybackService가 맡고, 이 화면은 MediaController로 명령만 보냄
 *   (그래서 화면을 닫아도 재생이 이어짐)
 * - 최근에 들은 방송 순서는 이 기기(SharedPreferences)에만 저장
 */
class MainActivity : ComponentActivity() {

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private lateinit var prefs: SharedPreferences
    private lateinit var nowName: TextView
    private lateinit var nowStatus: TextView
    private lateinit var playBtn: TextView
    private val stationViews = mutableMapOf<String, TextView>()

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("radio", MODE_PRIVATE)
        setContentView(buildUi())
        refresh()
    }

    override fun onStart() {
        super.onStart()
        // 재생 서비스에 연결 (서비스가 없으면 새로 시작됨)
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            if (controllerFuture !== future) return@addListener
            controller = try { future.get() } catch (e: Exception) { null }
            controller?.addListener(playerListener)
            refresh()
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        // 화면 연결만 끊음 (재생 중이면 서비스는 계속 재생)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller = null
        super.onStop()
    }

    // ===== 재생 명령 =====
    private fun play(station: Station) {
        val c = controller ?: return
        c.setMediaItem(station.toRequestItem())
        c.prepare()
        c.play()
        saveRecent(station.id)
        refresh()
    }

    private fun togglePlay() {
        val c = controller ?: return
        if (isActive(c)) {
            // 라디오는 일시정지 대신 완전히 멈춤 (알림도 사라짐)
            c.stop()
            c.clearMediaItems()
        } else {
            val station = Stations.byId(recentIds().firstOrNull()) ?: Stations.ALL.first()
            play(station)
        }
        refresh()
    }

    private fun isActive(c: Player) = c.playWhenReady && c.mediaItemCount > 0

    // ===== 최근 재생 (최근 것부터, 이 기기에만 저장) =====
    private fun recentIds(): List<String> =
        (prefs.getString("recent", "") ?: "").split(',').filter { Stations.byId(it) != null }

    private fun saveRecent(id: String) {
        val list = listOf(id) + recentIds().filter { it != id }
        prefs.edit().putString("recent", list.joinToString(",")).apply()
    }

    // 카드 순서: 최근에 들은 방송부터, 안 들은 방송은 기본 순서대로 (화면을 열 때 한 번만 정함)
    private fun orderedStations(): List<Station> {
        val recent = recentIds().mapNotNull { Stations.byId(it) }
        return recent + Stations.ALL.filter { it !in recent }
    }

    // ===== 화면 갱신 =====
    private fun refresh() {
        if (!::nowName.isInitialized) return
        val c = controller
        val currentId = c?.currentMediaItem?.mediaId
        val active = c != null && isActive(c)
        val station = Stations.byId(currentId) ?: Stations.byId(recentIds().firstOrNull())

        nowName.text = station?.title ?: "방송을 고르세요"
        val error = c?.playerError
        nowStatus.text = when {
            c == null -> "재생 서비스에 연결 중…"
            error != null -> "재생 오류 (${error.errorCodeName}) — 다시 눌러 보세요"
            !active -> station?.let { "정지됨 · ${it.freq}" } ?: "정지됨"
            c.playbackState == Player.STATE_READY && c.isPlaying -> "재생 중 · ${station?.freq ?: ""}"
            else -> "연결 중…"
        }
        nowStatus.setTextColor(if (error != null) COLOR_ERROR else COLOR_SUB)
        playBtn.text = if (active) "■  정지" else "▶  재생"

        stationViews.forEach { (id, view) ->
            val on = active && id == currentId
            view.background = rounded(if (on) COLOR_CARD_ON else COLOR_CARD, if (on) COLOR_ACCENT else COLOR_LINE)
        }
    }

    // ===== 화면 구성 (코드로 만듦) =====
    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }

        root.addView(text("📻 NEMO 라디오", 22f, Color.WHITE, bold = true))
        root.addView(text("앱을 닫아도 알림창에서 계속 재생됩니다", 13f, COLOR_SUB).apply {
            setPadding(0, dp(2), 0, dp(14))
        })

        // 지금 방송 + 재생/정지
        val nowCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(16))
            background = rounded(COLOR_CARD, COLOR_LINE)
        }
        nowName = text("", 19f, Color.WHITE, bold = true)
        nowStatus = text("", 14f, COLOR_SUB).apply { setPadding(0, dp(2), 0, dp(12)) }
        playBtn = text("▶  재생", 17f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(14))
            background = rounded(COLOR_ACCENT, COLOR_ACCENT)
            isClickable = true
            setOnClickListener { togglePlay() }
        }
        nowCard.addView(nowName)
        nowCard.addView(nowStatus)
        nowCard.addView(playBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(nowCard, matchWidth())

        root.addView(text("방송", 15f, Color.WHITE, bold = true).apply { setPadding(0, dp(20), 0, dp(8)) })

        // 방송 카드 2열
        orderedStations().chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { i, s ->
                val card = stationCard(s)
                row.addView(card, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i == 0) marginEnd = dp(5) else marginStart = dp(5)
                })
            }
            if (pair.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(5) })
            root.addView(row, matchWidth().apply { bottomMargin = dp(10) })
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        // 상태 표시줄·내비게이션 바 영역만큼 띄움 (edge-to-edge)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        return scroll
    }

    private fun stationCard(s: Station): TextView {
        val label = SpannableStringBuilder().apply {
            append(s.brand, StyleSpan(Typeface.BOLD), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append(" ")
            append(s.channel)
            append("\n")
            val start = length
            append(s.freq)
            setSpan(RelativeSizeSpan(0.8f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(COLOR_SUB), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return text("", 15f, Color.WHITE).apply {
            text = label
            minHeight = dp(64)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(10), dp(10))
            background = rounded(COLOR_CARD, COLOR_LINE)
            isClickable = true
            contentDescription = "${s.title} ${s.freq} 재생"
            setOnClickListener { play(s) }
            stationViews[s.id] = this
        }
    }

    private fun text(value: String, sizeSp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = sizeSp
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun rounded(fill: Int, stroke: Int) = GradientDrawable().apply {
        cornerRadius = dp(14).toFloat()
        setColor(fill)
        setStroke(dp(2), stroke)
    }

    private fun matchWidth() =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private val COLOR_SUB = Color.parseColor("#ADB5BD")
        private val COLOR_ERROR = Color.parseColor("#FF8787")
        private val COLOR_CARD = Color.parseColor("#1E2125")
        private val COLOR_CARD_ON = Color.parseColor("#2B2146")
        private val COLOR_LINE = Color.parseColor("#2F3338")
        private val COLOR_ACCENT = Color.parseColor("#845EF7")
    }
}
