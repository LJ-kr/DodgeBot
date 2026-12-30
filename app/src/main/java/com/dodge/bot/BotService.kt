package com.dodge.bot

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.IBinder
import android.os.RemoteException
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

class BotService : AccessibilityService() {
    companion object { var instance: BotService? = null }

    @Volatile var running = false
    @Volatile var aim: Aim? = null
    @Volatile var recording = false
    private var fx = 0f
    private var fy = 0f
    private var down = false
    private var downTime = 0L
    @Volatile private var input: IInput? = null
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, b: IBinder?) { input = IInput.Stub.asInterface(b) }
        override fun onServiceDisconnected(name: ComponentName?) { input = null; down = false }
    }
    private var busy = false
    private var panel: LinearLayout? = null

    override fun onServiceConnected() {
        instance = this
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(this)
        val bottom = LinearLayout(this)
        box.addView(top); box.addView(bottom)
        val handle = TextView(this).apply {
            text = " ✥ 이동 "; textSize = 18f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); setBackgroundColor(Color.DKGRAY); setPadding(24, 24, 24, 24)
        }
        top.addView(handle)
        top.addView(Button(this).apply { text = "▶ 실행"; setOnClickListener { startBot() } })
        top.addView(Button(this).apply { text = "■ 종료"; setOnClickListener { stopBot() } })
        bottom.addView(Button(this).apply { text = "● 녹화"; setOnClickListener { startRecord() } })
        bottom.addView(Button(this).apply { text = "■ 녹화종료"; setOnClickListener { stopRecord() } })
        val lp = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.BOTTOM or Gravity.START
        val wm = getSystemService(WindowManager::class.java)
        wm.addView(box, lp)
        // "이동" 칸을 끌면 버튼 묶음이 따라옴
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        handle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = startX + (e.rawX - downX).toInt()
                    lp.y = startY - (e.rawY - downY).toInt()
                    wm.updateViewLayout(box, lp)
                }
            }
            true
        }
        panel = box
    }

    fun startBot() {
        if (running) return
        if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Shizuku 실행과 권한 허용을 먼저 해주세요", Toast.LENGTH_LONG).show()
            return
        }
        if (input == null) bindInput()
        if (recording) stopRecord()
        aim = null; running = true
        if (!busy) tick()
    }

    fun stopBot() { running = false }

    // 녹화: 내가 직접 플레이하는 동안 화면 상황을 기록 (Shizuku 필요 없음)
    private fun startRecord() {
        val cap = CaptureService.instance
        if (cap == null) { Toast.makeText(this, "앱에서 화면 캡처 허용을 먼저 해주세요", Toast.LENGTH_LONG).show(); return }
        if (recording) return
        stopBot(); cap.startRecording(); recording = true
        Toast.makeText(this, "녹화 시작: 직접 플레이하세요. 죽으면 바로 녹화종료", Toast.LENGTH_SHORT).show()
    }

    private fun stopRecord() {
        if (!recording) return
        recording = false
        CaptureService.instance?.finishRecording()
    }

    private fun bindInput() {
        Shizuku.bindUserService(
            Shizuku.UserServiceArgs(ComponentName(packageName, InputService::class.java.name))
                .daemon(false).processNameSuffix("input").version(1),
            connection)
    }

    private fun send(action: Int): Boolean =
        try { input?.touch(action, fx, fy, downTime) ?: false }
        catch (e: RemoteException) { input = null; false }

    private fun lift() {
        if (down) { send(MotionEvent.ACTION_UP); down = false }
    }

    private fun later(ms: Long) { panel?.postDelayed({ tick() }, ms) }

    // 손을 떼면 게임이 멈추므로, 종료 전까지 손가락을 계속 누르고 있음
    private fun tick() {
        if (!running) { lift(); busy = false; return }
        busy = true
        val a = aim
        if (a == null || input == null) { later(30); return }
        // 목표 위치에 손가락을 바로 놓음 (누른 상태 유지)
        fx = a.fingerX; fy = a.padY
        if (!down) {
            downTime = SystemClock.uptimeMillis()
            down = send(MotionEvent.ACTION_DOWN)
            later(if (down) 30L else 500L)
            return
        }
        if (send(MotionEvent.ACTION_MOVE)) later(16) else { lift(); later(500) }
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() { stopBot() }
    override fun onDestroy() { stopBot(); lift(); instance = null; super.onDestroy() }
}
