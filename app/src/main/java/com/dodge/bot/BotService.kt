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
import kotlin.math.abs

class BotService : AccessibilityService() {
    companion object { var instance: BotService? = null }

    @Volatile var running = false
    @Volatile var aim: Aim? = null
    private val GAIN = 0.92f   // 손가락 1px당 졸라맨 목표 이동량
    private var target = 0f   // 게임 속 목표 위치 추정값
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
        val box = LinearLayout(this)
        val handle = TextView(this).apply {
            text = " ✥ 이동 "; textSize = 18f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); setBackgroundColor(Color.DKGRAY); setPadding(24, 24, 24, 24)
        }
        box.addView(handle)
        box.addView(Button(this).apply { text = "▶ 실행"; setOnClickListener { startBot() } })
        box.addView(Button(this).apply { text = "■ 종료"; setOnClickListener { stopBot() } })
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
        aim = null; running = true
        if (!busy) tick()
    }

    fun stopBot() { running = false }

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
        if (!down) {
            fx = a.padX; fy = a.padY; target = a.x
            downTime = SystemClock.uptimeMillis()
            down = send(MotionEvent.ACTION_DOWN)
            later(if (down) 30L else 500L)
            return
        }
        if (abs(a.vel) < 15 * a.s && abs(a.cmd - a.x) < 20 * a.s) target = a.x
        val fresh = System.nanoTime() - a.time < 300_000_000L
        val want = if (fresh) fx + (a.cmd - target) / GAIN else fx
        val nx = want.coerceIn(fx - 120 * a.s, fx + 120 * a.s)
            .coerceIn(a.padX - 430 * a.s, a.padX + 430 * a.s)
        // 게임은 목표를 경기장 안으로 제한함
        target = (target + (nx - fx) * GAIN).coerceIn(a.padX - 336 * a.s, a.padX + 336 * a.s)
        fx = nx; fy = a.padY
        if (send(MotionEvent.ACTION_MOVE)) later(30) else { lift(); later(500) }
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() { stopBot() }
    override fun onDestroy() { stopBot(); lift(); instance = null; super.onDestroy() }
}
