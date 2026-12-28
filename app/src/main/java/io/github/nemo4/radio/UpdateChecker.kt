package io.github.nemo4.radio

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 앱 안 업데이트
 * - GitHub Releases의 최신 버전(v1.0.<번호>)을 보고, 지금 앱보다 새것이면 알려 줌
 * - 받은 APK는 cache/updates에 두고 안드로이드 설치 화면에 넘김 (같은 서명 키라 덮어 설치됨)
 * - 모든 함수는 네트워크를 쓰므로 화면 스레드가 아닌 곳에서 호출 (install 제외)
 */
object UpdateChecker {
    private const val LATEST_API = "https://api.github.com/repos/nemo4/radio-app/releases/latest"
    private const val APK_NAME = "nemo-radio.apk"
    private const val USER_AGENT = "NemoRadio/1.0 (Android)"

    data class Update(val versionCode: Int, val tag: String, val apkUrl: String)

    /** 새 버전이 있으면 그 정보, 없거나 확인 실패면 null */
    fun check(): Update? = try {
        val json = JSONObject(get(LATEST_API))
        val tag = json.optString("tag_name")                  // 예: v1.0.3
        val code = tag.substringAfterLast('.').toIntOrNull()
        val assets = json.optJSONArray("assets")
        var apkUrl: String? = null
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                if (a.optString("name") == APK_NAME) apkUrl = a.optString("browser_download_url")
            }
        }
        if (code != null && code > BuildConfig.VERSION_CODE && !apkUrl.isNullOrEmpty()) Update(code, tag, apkUrl) else null
    } catch (e: Exception) {
        null // 인터넷이 없거나 GitHub 응답이 이상하면 조용히 넘어감
    }

    /** APK를 받아 파일로 저장. onProgress(0~100, 크기를 모르면 -1) */
    fun download(context: Context, update: Update, onProgress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, "updates").apply {
            mkdirs()
            listFiles()?.forEach { it.delete() } // 예전에 받은 파일 정리
        }
        val file = File(dir, "nemo-radio-${update.tag}.apk")
        val conn = URL(update.apkUrl).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", USER_AGENT)
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPercent = -2
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        val percent = if (total > 0) (done * 100 / total).toInt() else -1
                        if (percent != lastPercent) { lastPercent = percent; onProgress(percent) }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        return file
    }

    /** 안드로이드 설치 화면 띄우기 */
    fun install(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun get(address: String): String {
        val conn = URL(address).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
