package com.dodge.bot

import android.app.*
import android.content.ContentValues
import android.provider.MediaStore
import android.widget.Toast
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.WindowManager

class CaptureService : Service() {
    companion object { var instance: CaptureService? = null }
    private val recorder = Recorder()
    private lateinit var handler: Handler
    private var width = 1080
    private var projection: MediaProjection? = null
    private val thread = HandlerThread("cap").apply { start() }
    private val brain = Brain()
    private val learner by lazy { Learner(this, brain) }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        if (intent == null || projection != null) return START_NOT_STICKY
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("bot", "bot", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "bot").setContentTitle("똥피하기 봇 실행 중")
            .setSmallIcon(android.R.drawable.ic_media_play).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val b = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val reader = ImageReader.newInstance(b.width(), b.height(), PixelFormat.RGBA_8888, 2)
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(
            intent.getIntExtra("code", 0), intent.getParcelableExtra<Intent>("data")!!)!!
        projection = p
        handler = Handler(thread.looper)
        width = b.width()
        instance = this
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { BotService.instance?.stopBot(); stopSelf() }
        }, handler)
        p.createVirtualDisplay("bot", b.width(), b.height(), resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler)
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            val bot = BotService.instance
            if (bot != null && bot.running) {
                val pl = img.planes[0]
                brain.analyze(pl.buffer, pl.rowStride, pl.pixelStride, img.width, img.height)?.let { bot.aim = it }
                learner.frame({
                    val full = android.graphics.Bitmap.createBitmap(pl.rowStride / pl.pixelStride, img.height,
                        android.graphics.Bitmap.Config.ARGB_8888)
                    pl.buffer.rewind()
                    full.copyPixelsFromBuffer(pl.buffer)
                    full
                }, brain.groundY, brain.scale)
            } else if (bot != null && bot.recording) {
                learner.stopped()
                val pl = img.planes[0]
                brain.observeOnly = true
                brain.state = null
                brain.analyze(pl.buffer, pl.rowStride, pl.pixelStride, img.width, img.height)
                brain.state?.let { recorder.add(System.nanoTime(), it) }
                brain.observeOnly = false
            } else { brain.reset(); learner.stopped() }
            img.close()
        }, handler)
        return START_NOT_STICKY
    }

    fun startRecording() { handler.post { recorder.clear(); brain.reset() } }

    /** 녹화를 끝내고: 다운로드 폴더에 저장 → 플레이를 따라 배움 */
    fun finishRecording() {
        handler.post {
            if (recorder.size < 150) { toast("녹화가 너무 짧아요 (5초 이상 플레이해 주세요)"); return@post }
            val name = save(recorder.csv())
            toast("기록 저장: 다운로드/$name\n따라 배우는 중…")
            brain.reset()
            val before = recorder.gap(brain.params, width)
            val learned = recorder.imitate(brain.params, width)
            val after = recorder.gap(learned, width)
            learner.adopt(learned)
            toast("따라 배우기 완료: 내 플레이와의 차이 ${before.toInt()} → ${after.toInt()}px")
            recorder.clear()
        }
    }

    private fun save(text: String): String {
        val name = "dodge_play_${System.currentTimeMillis()}.csv"
        val v = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "text/csv")
        }
        contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)?.let { uri ->
            contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
        }
        return name
    }

    private fun toast(msg: String) {
        Handler(mainLooper).post { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
    }

    override fun onDestroy() { instance = null; super.onDestroy() }
}
