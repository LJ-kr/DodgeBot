package com.dodge.bot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class BotService : AccessibilityService() {
    companion object { var instance: BotService? = null }

    @Volatile var running = false
    @Volatile var aim: Aim? = null
    private val GAIN = 1.0f   // 손가락 1px당 졸라맨 목표 이동량
    private var target = 0f   // 게임 속 목표 위치 추정값
    private var stroke: GestureDescription.StrokeDescription? = null
    private var fx = 0f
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
        aim = null; stroke = null; running = true
        if (!busy) tick()
    }

    fun stopBot() { running = false }

    // 손을 떼면 게임이 멈추므로, 종료 전까지 손가락을 계속 누르고 있음
    private fun tick() {
        val a = aim
        val old = stroke
        if (a == null || (old == null && !running)) {
            busy = running
            if (running) panel?.postDelayed({ tick() }, 30)
            return
        }
        busy = true
        if (old == null) { fx = a.padX; target = a.x }
        if (abs(a.vel) < 15 * a.s && abs(a.cmd - a.x) < 20 * a.s) target = a.x
        val fresh = System.nanoTime() - a.time < 300_000_000L
        val want = if (running && fresh) fx + (a.cmd - target) / GAIN else fx
        val nx = want.coerceIn(fx - 120 * a.s, fx + 120 * a.s)
            .coerceIn(a.padX - 500 * a.s, a.padX + 500 * a.s)
        target += (nx - fx) * GAIN
        val path = Path().apply { moveTo(fx, a.padY); lineTo(nx, a.padY) }
        val next = old?.continueStroke(path, 0, 30, running)
            ?: GestureDescription.StrokeDescription(path, 0, 30, true)
        stroke = if (running) next else null
        fx = nx
        // 사용자가 화면(종료 버튼)을 누르면 취소되므로, 잠깐 쉬었다가 재개
        val retry = { stroke = null; panel?.postDelayed({ tick() }, 500); Unit }
        val ok = dispatchGesture(GestureDescription.Builder().addStroke(next).build(),
            object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { tick() }
                override fun onCancelled(g: GestureDescription?) { retry() }
            }, null)
        if (!ok) retry()
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() { stopBot() }
    override fun onDestroy() { stopBot(); instance = null; super.onDestroy() }
}
