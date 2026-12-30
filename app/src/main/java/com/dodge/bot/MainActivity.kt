package com.dodge.bot

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import rikka.shizuku.Shizuku

class MainActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 200, 48, 48) }
        box.addView(Button(this).apply {
            text = "1. 접근성 권한 켜기"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        box.addView(Button(this).apply {
            text = "2. 화면 캡처 허용"
            setOnClickListener {
                val m = getSystemService(MediaProjectionManager::class.java)
                startActivityForResult(m.createScreenCaptureIntent(), 1)
            }
        })
        box.addView(Button(this).apply {
            text = "3. Shizuku 권한 허용"
            setOnClickListener {
                val msg = when {
                    !Shizuku.pingBinder() -> "Shizuku 앱에서 서비스를 먼저 시작하세요"
                    Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> "이미 허용됨"
                    else -> { Shizuku.requestPermission(2); null }
                }
                if (msg != null) Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
            }
        })
        setContentView(box)
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        if (req == 1 && res == RESULT_OK && data != null)
            startForegroundService(Intent(this, CaptureService::class.java).putExtra("code", res).putExtra("data", data))
    }
}
