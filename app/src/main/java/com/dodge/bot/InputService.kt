package com.dodge.bot

import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import kotlin.system.exitProcess

/** Shizuku(shell 권한) 프로세스에서 실행됨. 손가락 터치 이벤트를 직접 주입. */
class InputService : IInput.Stub() {
    // Android 14부터는 InputManagerGlobal, 그 이전은 InputManager
    private val manager: Any = run {
        val c = try { Class.forName("android.hardware.input.InputManagerGlobal") }
                catch (e: ClassNotFoundException) { Class.forName("android.hardware.input.InputManager") }
        c.getDeclaredMethod("getInstance").invoke(null)!!
    }
    private val inject = manager.javaClass.getMethod(
        "injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)

    override fun touch(action: Int, x: Float, y: Float, downTime: Long): Boolean {
        val prop = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val pos = MotionEvent.PointerCoords().apply {
            this.x = x; this.y = y; size = 1f
            pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
        }
        val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1,
            arrayOf(prop), arrayOf(pos), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        return try { inject.invoke(manager, e, 0) as Boolean } finally { e.recycle() }
    }

    override fun destroy() { exitProcess(0) }
}
