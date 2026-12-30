package com.dodge.bot

import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Random

/** 점수를 보상으로, 더 높은 평균을 낸 값만 남기는 학습 (진화 전략) */
class Learner(private val ctx: Context, private val brain: Brain) {
    // 순서: HALF, FOLLOW, DELAY, SOFT, CENTER, HYS
    private val lo = floatArrayOf(36f, 0.4f, 0.1f, 0f, 0f, 0f)
    private val hi = floatArrayOf(66f, 0.95f, 0.3f, 0.6f, 90f, 25f)
    private val GAMES = 4   // 한 후보를 평가하는 판 수

    private val prefs = ctx.getSharedPreferences("learn", Context.MODE_PRIVATE)
    private val ocr = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val rnd = Random()
    private var best = load("best") ?: brain.params.copyOf()
    private var bestScore = prefs.getFloat("score", -1f)   // -1: 기준값 평가 전
    private var trial = best.copyOf()
    private var total = 0
    private var count = 0
    private var top = 0
    private var riseAt = 0L
    private var lastRead = 0L
    private var lows = 0
    private var done = false

    init { brain.params = trial.copyOf() }

    private fun load(k: String) =
        prefs.getString(k, null)?.split(",")?.map { it.toFloat() }?.toFloatArray()

    /** 약 0.5초마다 점수 칸을 읽음 */
    @Synchronized
    fun frame(full: () -> Bitmap, gy: Int, s: Float) {
        val now = System.currentTimeMillis()
        if (!done && top > 0 && now - riseAt > 6000) finish()   // 점수가 멈춤 = 게임 끝
        if (now - lastRead < 500) return
        lastRead = now
        val b = full()
        val y = (gy - 1030 * s).toInt().coerceAtLeast(0)
        val crop = Bitmap.createBitmap(b, (b.width * 0.13f).toInt().coerceAtMost(b.width - 1), y,
            (b.width * 0.24f).toInt(), (90 * s).toInt())
        val big = Bitmap.createScaledBitmap(crop, crop.width * 2, crop.height * 2, true)
        ocr.process(InputImage.fromBitmap(big, 0)).addOnSuccessListener { t ->
            t.text.filter { it.isDigit() }.toIntOrNull()?.let { read(it) }
        }
    }

    @Synchronized
    private fun read(v: Int) {
        val now = System.currentTimeMillis()
        if (v < top / 2 || (done && v < 5)) {   // 점수가 초기화됨 = 새 판
            if (++lows >= 2) { if (!done) finish(); top = 0; done = false; lows = 0 }
            return
        }
        lows = 0
        // 잘못 읽어 갑자기 튄 값은 버림 (코인 +100 여유)
        if (!done && v > top && (top == 0 && v < 30 || top > 0 && v - top < 250)) { top = v; riseAt = now }
    }

    /** 종료 버튼: 이미 죽은 판만 점수로 인정 */
    @Synchronized
    fun stopped() {
        if (!done && top > 0 && System.currentTimeMillis() - riseAt > 1500) finish()
        top = 0; done = false
    }

    private fun finish() {
        done = true
        total += top; count++
        var msg = "이번 판 ${top}점 ($count/$GAMES)"
        if (count >= GAMES) {
            val avg = total.toFloat() / count
            if (avg > bestScore) { best = trial.copyOf(); bestScore = avg; msg += " · 새 기록 채택" }
            else msg += " · 버림"
            prefs.edit().putString("best", best.joinToString(",")).putFloat("score", bestScore).apply()
            // 가장 좋은 값을 조금 바꾼 다음 후보
            trial = FloatArray(best.size) { i ->
                if (rnd.nextBoolean()) (best[i] + (rnd.nextGaussian() * 0.15).toFloat() * (hi[i] - lo[i])).coerceIn(lo[i], hi[i])
                else best[i]
            }
            brain.params = trial.copyOf()
            total = 0; count = 0
            msg += " · 최고 평균 ${bestScore.toInt()}"
        }
        android.os.Handler(ctx.mainLooper).post { Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show() }
    }
}
