package com.dodge.bot

import android.app.*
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
        val handler = Handler(thread.looper)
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
            } else { brain.reset(); learner.stopped() }
            img.close()
        }, handler)
        return START_NOT_STICKY
    }
}
