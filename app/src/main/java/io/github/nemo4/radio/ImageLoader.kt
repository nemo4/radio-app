package io.github.nemo4.radio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.Executors

/**
 * 프로그램 이미지 불러오기 (라이브러리 없이 간단하게)
 * - 받은 그림은 화면 크기에 맞게 줄여서 메모리에 기억 (최대 약 12MB)
 * - 실패한 주소는 다시 받지 않음 (앱을 다시 켜면 재시도)
 * - 이미지가 없거나 실패하면 onDone(false) → 카드는 방송사 색 배경 그대로
 */
object ImageLoader {
    private const val MAX_BYTES = 5 * 1024 * 1024   // 원본 파일 최대 크기
    private const val TARGET_PX = 480               // 줄일 크기 (긴 변 기준 이 정도까지)

    private val memory = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val failed: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    /** url 그림을 target에 넣음. 같은 그림이 이미 들어 있으면 아무것도 안 함 */
    fun load(url: String?, target: ImageView, onDone: (Boolean) -> Unit) {
        if (url == null || url in failed) {
            target.tag = null
            target.setImageDrawable(null)
            onDone(false)
            return
        }
        if (target.tag == url && target.drawable != null) return
        target.tag = url
        memory.get(url)?.let {
            target.setImageBitmap(it)
            onDone(true)
            return
        }
        pool.execute {
            val bitmap = try { download(url) } catch (e: Exception) { null }
            if (bitmap != null) memory.put(url, bitmap) else failed.add(url)
            main.post {
                if (target.tag != url) return@post // 그 사이 다른 그림으로 바뀜
                if (bitmap != null) target.setImageBitmap(bitmap) else target.setImageDrawable(null)
                onDone(bitmap != null)
            }
        }
    }

    private fun download(url: String): Bitmap? {
        val conn = URL(url).openConnection() as HttpURLConnection
        val bytes = try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) NemoRadio/1.0")
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw IOException("이미지가 너무 큼")
                }
                out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
        // 크기만 먼저 읽고, 필요한 만큼만 줄여서 읽기 (메모리 절약)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= TARGET_PX) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
