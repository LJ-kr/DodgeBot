package com.dodge.bot

import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Random
import kotlin.math.sqrt

/** 지금 최고 값(챔피언)과 조금 바꾼 값(도전자)을 번갈아 해보고, 확실히 나은 쪽을 남김 */
class Learner(private val ctx: Context, private val brain: Brain) {
    // 순서: HALF, FOLLOW, DELAY, SOFT, CENTER, HYS, RATIO, VMAX, MOVE
    private val lo = floatArrayOf(32f, 0.2f, 0.033f, 0.02f, 0f, 0f, 780f, 13f, 0f)
    private val hi = floatArrayOf(62f, 0.9f, 0.27f, 0.6f, 60f, 20f, 940f, 26f, 30f)
    private val GAMES = 6   // 도전자를 평가하는 판 수

    private val prefs = ctx.getSharedPreferences("learn2", Context.MODE_PRIVATE)
    private val ocr = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val rnd = Random()
    private var best = load("best") ?: brain.params.copyOf()
    // 챔피언은 한 번의 운으로 정해지지 않도록 최근 판 점수를 계속 쌓아서 다시 검증
    private val champ = ArrayList(prefs.getString("champ", "")!!.split(",").mapNotNull { it.toFloatOrNull() })
    private val chall = ArrayList<Float>()
    private var trial = mutate()
    private var champTurn = true
    private var games = prefs.getInt("games", 0)
    private var top = 0
    private var riseAt = 0L
    private var lastRead = 0L
    private var lows = 0
    private var done = false

    init { brain.params = best.copyOf() }

    private fun load(k: String) =
        prefs.getString(k, null)?.split(",")?.map { it.toFloat() }?.toFloatArray()?.takeIf { it.size == lo.size }

    private fun mutate(): FloatArray {
        val t = best.copyOf()
        var changed = 0
        while (changed < 2) {   // 한 번에 두어 개만 바꿈
            val i = rnd.nextInt(t.size)
            t[i] = (t[i] + rnd.nextGaussian().toFloat() * 0.15f * (hi[i] - lo[i])).coerceIn(lo[i], hi[i])
            changed++
        }
        return t
    }

    /** 녹화한 플레이에서 배운 값을 새 챔피언으로 */
    @Synchronized
    fun adopt(p: FloatArray) {
        best = p.copyOf(); champ.clear(); chall.clear(); champTurn = true
        trial = mutate(); brain.params = best.copyOf(); save()
    }

    private fun save() = prefs.edit().putString("best", best.joinToString(","))
        .putString("champ", champ.joinToString(",")).putInt("games", games).apply()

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

    // 코인 점수(+100)처럼 운으로 튀는 값의 영향을 줄이려고 제곱근으로 비교
    private fun mean(v: List<Float>) = v.map { sqrt(it) }.average()

    private fun finish() {
        done = true
        games++
        (if (champTurn) champ else chall).add(top.toFloat())
        while (champ.size > 30) champ.removeAt(0)
        var msg = "${games}번째 판 ${top}점"
        if (chall.size >= GAMES && champ.size >= GAMES) {
            if (mean(chall) > mean(champ) * 1.05) {
                best = trial; champ.clear(); champ.addAll(chall); msg += " · 더 좋은 값 발견!"
            }
            chall.clear(); trial = mutate()
        }
        champTurn = !champTurn
        brain.params = (if (champTurn) best else trial).copyOf()
        if (champ.isNotEmpty()) msg += " · 최고 값 평균 ${champ.average().toInt()}점"
        save()
        android.os.Handler(ctx.mainLooper).post { Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show() }
    }
}
