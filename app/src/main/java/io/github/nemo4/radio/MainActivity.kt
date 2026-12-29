package io.github.nemo4.radio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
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
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.DeviceInfo
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.mediarouter.app.MediaRouteButton
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.util.concurrent.Executors

/**
 * 방송 고르기 화면 (음악 앱 같은 배치)
 * - 위쪽 바: 로고 + "NEMO 라디오" + 오른쪽 저장한 곡 버튼(SavedActivity)
 * - 가운데: 방송 카드 3열 (정사각형, 프로그램 이미지 — 없으면 방송사 색 배경 + 채널 이름 + 지금 프로그램)
 * - 아래쪽 고정 미니 플레이어: 방송사 사각형 + 방송 정보·상태 + 캐스트 버튼 + 재생/정지
 * - 선곡표: 미니 플레이어의 그림·방송 정보를 누르거나 방송 카드를 길게 누르면 PlaylistActivity
 * - 재생은 PlaybackService가 맡고, 이 화면은 MediaController로 명령만 보냄 (화면을 닫아도 재생 유지)
 * - 최근에 들은 방송 순서는 이 기기(SharedPreferences)에만 저장
 * - 캐스트 버튼·기기 선택 창이 AppCompat 화면을 필요로 해서 AppCompatActivity 사용
 */
class MainActivity : AppCompatActivity() {

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private lateinit var prefs: SharedPreferences

    // 미니 플레이어
    private lateinit var miniArt: TextView
    private lateinit var miniImage: ImageView
    private lateinit var miniTitle: TextView
    private lateinit var miniStatus: TextView
    private lateinit var miniPlay: ImageView

    // 방송 카드 (재생 중 표시를 바꾸기 위해 기억)
    private val tiles = mutableMapOf<String, Tile>()

    private class Tile(
        val frame: FrameLayout, val image: ImageView, val brand: TextView,
        val badge: TextView, val program: TextView, val freq: String
    )

    // 지금 프로그램 이름 갱신 (화면이 보일 때만 1분마다)
    private val handler = Handler(Looper.getMainLooper())
    private val guideTick = object : Runnable {
        override fun run() {
            loadPrograms()
            handler.postDelayed(this, 60_000)
        }
    }

    // 앱 안 업데이트
    private val background = Executors.newSingleThreadExecutor()
    private lateinit var updateCard: LinearLayout
    private lateinit var updateText: TextView
    private lateinit var updateBtn: TextView
    private var update: UpdateChecker.Update? = null
    private var downloaded: File? = null
    private var downloading = false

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
        // 캐스트 준비 (Google Play 서비스가 없는 기기면 캐스트 버튼만 숨김)
        try { CastContext.getSharedInstance(this) } catch (e: Exception) { }
        setContentView(buildUi())
        refresh()
        checkUpdate()
    }

    override fun onResume() {
        super.onResume()
        // '이 앱에서 설치 허용'을 켜고 돌아왔으면 받아 둔 APK 설치를 이어서 진행
        val file = downloaded
        if (file != null && canInstall()) {
            downloaded = null
            UpdateChecker.install(this, file)
        }
    }

    override fun onDestroy() {
        background.shutdownNow()
        super.onDestroy()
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
        handler.post(guideTick)
    }

    override fun onStop() {
        handler.removeCallbacks(guideTick)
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

    // ===== 지금 프로그램 =====
    private fun loadPrograms() {
        if (background.isShutdown) return
        // 재생 중인 방송을 먼저 받고 나머지 방송 (컨트롤러는 화면 스레드에서만 읽음)
        val currentId = controller?.currentMediaItem?.mediaId
        background.execute {
            val order = Stations.ALL.sortedBy { if (it.id == currentId) 0 else 1 }
            for (s in order) {
                ProgramGuide.current(s)
                runOnUiThread { if (!isDestroyed) showProgram(s.id) }
            }
        }
    }

    private fun showProgram(id: String) {
        val tile = tiles[id] ?: return
        tile.program.text = ProgramGuide.cached(id) ?: tile.freq
        // 프로그램 이미지 (있으면 방송사 이름에 어두운 띠를 깔아 잘 보이게)
        ImageLoader.load(ProgramGuide.cachedImage(id), tile.image) { ok ->
            tile.brand.background = if (ok) rounded(Color.argb(140, 0, 0, 0), dp(6)) else null
        }
        refresh()
    }

    // ===== 앱 안 업데이트 =====
    private fun checkUpdate() {
        background.execute {
            val found = UpdateChecker.check() ?: return@execute
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                update = found
                updateText.text = "새 버전 ${found.tag}이 있습니다"
                updateCard.visibility = View.VISIBLE
            }
        }
    }

    private fun startUpdate() {
        val u = update ?: return
        if (downloading) return
        downloading = true
        updateBtn.isEnabled = false
        updateText.text = "받는 중…"
        background.execute {
            try {
                val file = UpdateChecker.download(this, u) { percent ->
                    runOnUiThread { if (percent >= 0) updateText.text = "받는 중… $percent%" }
                }
                runOnUiThread {
                    downloading = false
                    updateBtn.isEnabled = true
                    updateText.text = "새 버전 ${u.tag} 설치 준비 완료"
                    updateBtn.text = "설치"
                    updateBtn.setOnClickListener { installDownloaded(file) }
                    installDownloaded(file)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    downloading = false
                    updateBtn.isEnabled = true
                    updateText.text = "받기 실패 — 다시 눌러 보세요"
                }
            }
        }
    }

    private fun installDownloaded(file: File) {
        if (canInstall()) {
            UpdateChecker.install(this, file)
        } else {
            // 처음 한 번: '이 앱에서 설치 허용' 설정 화면으로 보냄 → 돌아오면 onResume에서 설치
            downloaded = file
            updateText.text = "'이 출처 허용'을 켜고 돌아오세요"
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        }
    }

    private fun canInstall() = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()

    // ===== 화면 갱신 =====
    private fun refresh() {
        if (!::miniTitle.isInitialized) return
        val c = controller
        val currentId = c?.currentMediaItem?.mediaId
        val active = c != null && isActive(c)
        val station = Stations.byId(currentId) ?: Stations.byId(recentIds().firstOrNull())
        val casting = c?.deviceInfo?.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
        val where = if (casting) "📺 캐스트 · " else ""

        // 미니 플레이어
        if (station != null) {
            miniArt.text = station.brand
            miniArt.background = brandGradient(station.brand, dp(6))
            ImageLoader.load(ProgramGuide.cachedImage(station.id), miniImage) { }
            miniTitle.text = station.title
        } else {
            miniArt.text = "📻"
            miniArt.background = brandGradient("", dp(6))
            ImageLoader.load(null, miniImage) { }
            miniTitle.text = "방송을 고르세요"
        }
        val error = c?.playerError
        val info = station?.let { ProgramGuide.cached(it.id) ?: it.freq } ?: ""
        miniStatus.text = when {
            c == null -> "재생 서비스에 연결 중…"
            error != null -> "재생 오류 (${error.errorCodeName}) — 다시 눌러 보세요"
            !active -> where + (if (info.isEmpty()) "정지됨" else "정지됨 · $info")
            c.playbackState == Player.STATE_READY && c.isPlaying -> where + "재생 중 · $info"
            else -> where + "연결 중…"
        }
        miniStatus.setTextColor(if (error != null) COLOR_ERROR else COLOR_SUB)
        miniPlay.setImageResource(if (active) R.drawable.ic_stop else R.drawable.ic_play)
        miniPlay.contentDescription = if (active) "정지" else "재생"

        // 재생 중인 카드 표시 (테두리 + ▶ 표시)
        tiles.forEach { (id, tile) ->
            val on = active && id == currentId
            tile.frame.foreground = if (on) outline(COLOR_ACCENT_LIGHT, dp(10)) else null
            tile.badge.visibility = if (on) View.VISIBLE else View.GONE
        }
    }

    // ===== 화면 구성 (코드로 만듦) =====
    private fun buildUi(): View {
        // 맨 바깥: 위쪽(스크롤 내용) + 아래쪽(고정 미니 플레이어)
        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(COLOR_BG)
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }

        // 위쪽 바: 로고 + NEMO 라디오 + (오른쪽) 저장한 곡
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(16))
        }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.ic_logo)
            contentDescription = null
        }
        topBar.addView(logo, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) })
        topBar.addView(text("NEMO 라디오", 24f, Color.WHITE, bold = true).apply {
            letterSpacing = -0.02f
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val savedBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_saved)
            contentDescription = "저장한 곡"
            scaleType = ImageView.ScaleType.CENTER
            isClickable = true
            val ripple = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
            setBackgroundResource(ripple.resourceId)
            setOnClickListener { SavedActivity.open(this@MainActivity) }
        }
        topBar.addView(savedBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
        content.addView(topBar, matchWidth())

        // 새 버전 안내 (있을 때만 보임)
        updateCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(10), dp(10))
            background = rounded(COLOR_CARD, dp(12), COLOR_ACCENT)
            visibility = View.GONE
        }
        updateText = text("", 14f, Color.WHITE)
        updateBtn = text("업데이트", 14f, Color.WHITE, bold = true).apply {
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = rounded(COLOR_ACCENT, dp(18))
            isClickable = true
            setOnClickListener { startUpdate() }
        }
        updateCard.addView(updateText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        updateCard.addView(updateBtn)
        content.addView(updateCard, matchWidth().apply { bottomMargin = dp(16) })

        // 방송 카드 3열 (정사각형)
        val gap = dp(8)
        orderedStations().chunked(3).forEach { rowStations ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in 0 until 3) {
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i > 0) marginStart = gap
                }
                val s = rowStations.getOrNull(i)
                row.addView(if (s != null) stationTile(s) else View(this), lp)
            }
            content.addView(row, matchWidth().apply { bottomMargin = gap })
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(content)
        }
        screen.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val mini = miniPlayer()
        screen.addView(mini, matchWidth())

        // 상태 표시줄·내비게이션 바 영역만큼 띄움 (edge-to-edge)
        ViewCompat.setOnApplyWindowInsetsListener(screen) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            scroll.setPadding(bars.left, bars.top, bars.right, 0)
            miniBar.setPadding(bars.left + dp(12), dp(8), bars.right + dp(4), bars.bottom + dp(8))
            insets
        }
        return screen
    }

    /** 방송 카드: 방송사 색 정사각형 + 방송사 이름(크게) + 채널·주파수(아래) */
    private fun stationTile(s: Station): View {
        val frame = SquareFrame(this).apply {
            background = brandGradient(s.brand, dp(10))
            clipToOutline = true
            isClickable = true
            isFocusable = true
            contentDescription = "${s.title} ${s.freq} 재생"
            setOnClickListener { play(s) }
            // 길게 누르면 이 방송의 지금 프로그램 선곡표
            setOnLongClickListener { PlaylistActivity.open(this@MainActivity, s.id); true }
        }
        // 프로그램 이미지 (맨 아래 층, 정사각형에 맞게 가운데를 잘라 채움)
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = null
        }
        frame.addView(image, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // 방송사 이름 (왼쪽 위)
        val brand = text(s.brand, 18f, Color.WHITE, bold = true).apply {
            setPadding(dp(6), dp(3), dp(6), dp(3))
        }
        frame.addView(brand, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            topMargin = dp(6); marginStart = dp(6)
        })

        // 채널 이름 + 주파수 (왼쪽 아래, 아래쪽을 살짝 어둡게)
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(20), dp(8), dp(8))
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.argb(190, 0, 0, 0), Color.TRANSPARENT)
            )
        }
        bottom.addView(text(s.channel, 14f, Color.WHITE, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        val program = text(ProgramGuide.cached(s.id) ?: s.freq, 11f, Color.argb(220, 255, 255, 255)).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
            setLineSpacing(0f, 1.1f)
        }
        bottom.addView(program)
        frame.addView(bottom, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        // 재생 중 표시 (오른쪽 위)
        val badge = text("▶", 11f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_ACCENT)
            }
            visibility = View.GONE
        }
        frame.addView(badge, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(8); marginEnd = dp(8)
        })

        tiles[s.id] = Tile(frame, image, brand, badge, program, s.freq)
        return frame
    }

    /** 아래쪽 고정 미니 플레이어: 방송사 사각형 + 방송 정보 + 캐스트 + 재생/정지 */
    private fun miniPlayer(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(COLOR_BAR)
        }

        // 방송사 색 사각형 + 그 위에 프로그램 이미지 (둥근 모서리로 잘림)
        val art = FrameLayout(this).apply {
            background = rounded(COLOR_CARD, dp(6))
            clipToOutline = true
        }
        miniArt = text("", 13f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }
        miniImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = null
        }
        art.addView(miniArt, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        art.addView(miniImage, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        bar.addView(art, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(12) })

        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        miniTitle = text("", 16f, Color.WHITE, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        miniStatus = text("", 13f, COLOR_SUB).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        info.addView(miniTitle)
        info.addView(miniStatus)
        bar.addView(info, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        // 그림·방송 정보를 누르면 지금(마지막) 방송의 선곡표
        val openPlaylist = View.OnClickListener {
            val id = controller?.currentMediaItem?.mediaId ?: recentIds().firstOrNull()
            if (id != null) PlaylistActivity.open(this, id)
        }
        art.setOnClickListener(openPlaylist)
        info.setOnClickListener(openPlaylist)
        info.contentDescription = "선곡표 보기"

        // 캐스트 버튼 (구글 홈·크롬캐스트)
        try {
            val castBtn = MediaRouteButton(this).apply { contentDescription = "구글 홈·크롬캐스트로 보내기" }
            CastButtonFactory.setUpMediaRouteButton(applicationContext, castBtn)
            bar.addView(castBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        } catch (e: Exception) {
            // 캐스트를 쓸 수 없는 기기
        }

        // 재생/정지
        miniPlay = ImageView(this).apply {
            setImageResource(R.drawable.ic_play)
            scaleType = ImageView.ScaleType.CENTER
            isClickable = true
            isFocusable = true
            setOnClickListener { togglePlay() }
            // 눌렀을 때 물결 효과
            val ripple = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
            setBackgroundResource(ripple.resourceId)
        }
        bar.addView(miniPlay, LinearLayout.LayoutParams(dp(52), dp(52)))

        // 위쪽 구분선 + 미니 플레이어 (화면 가장자리 여백은 buildUi의 인셋 처리에서 bar에 넣음)
        miniBar = bar
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(COLOR_BAR)
            addView(View(context).apply { setBackgroundColor(COLOR_LINE) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
            addView(bar, matchWidth())
        }
    }

    private lateinit var miniBar: LinearLayout

    private fun text(value: String, sizeSp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = sizeSp
        setTextColor(color)
        includeFontPadding = false
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun rounded(fill: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        cornerRadius = radius.toFloat()
        setColor(fill)
        if (stroke != null) setStroke(dp(2), stroke)
    }

    private fun outline(color: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = radius.toFloat()
        setColor(Color.TRANSPARENT)
        setStroke(dp(3), color)
    }

    /** 방송사별 색 (사진 대신 쓰는 카드 배경) */
    private fun brandGradient(brand: String, radius: Int): GradientDrawable {
        val colors = when (brand) {
            "SBS" -> intArrayOf(0xFF3B82F6.toInt(), 0xFF1E3A8A.toInt())
            "KBS" -> intArrayOf(0xFF06B6D4.toInt(), 0xFF155E75.toInt())
            "MBC" -> intArrayOf(0xFFF43F5E.toInt(), 0xFF881337.toInt())
            "EBS" -> intArrayOf(0xFF22C55E.toInt(), 0xFF14532D.toInt())
            "CBS" -> intArrayOf(0xFFA855F7.toInt(), 0xFF4C1D95.toInt())
            else -> intArrayOf(0xFF7048E8.toInt(), 0xFF3B2A86.toInt())
        }
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadius = radius.toFloat()
        }
    }

    private fun matchWidth() =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** 너비에 맞춰 높이를 같게 만드는 정사각형 카드 */
    private class SquareFrame(context: Context) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, widthMeasureSpec)
        }
    }

    companion object {
        private val COLOR_BG = Color.parseColor("#0F1012")
        private val COLOR_BAR = Color.parseColor("#1B1D21")
        private val COLOR_SUB = Color.parseColor("#ADB5BD")
        private val COLOR_ERROR = Color.parseColor("#FF8787")
        private val COLOR_CARD = Color.parseColor("#1E2125")
        private val COLOR_LINE = Color.parseColor("#2A2D32")
        private val COLOR_ACCENT = Color.parseColor("#845EF7")
        private val COLOR_ACCENT_LIGHT = Color.parseColor("#E5DBFF")
    }
}
