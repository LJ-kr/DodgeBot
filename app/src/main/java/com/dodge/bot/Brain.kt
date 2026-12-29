package com.dodge.bot

import java.nio.ByteBuffer
import kotlin.math.abs

/** error: 가야 할 거리(px), padX/padY: 터치 영역 중심, s: 화면 배율 */
data class Aim(val cmd: Float, val x: Float, val vel: Float, val padX: Float, val padY: Float, val s: Float, val time: Long)

class Brain {
    // ===== 튜닝 값 (영상 측정치) =====
    private val A = 0.69f        // 관성: 30fps 한 프레임 뒤 남는 속도
    private val K = 0.021f       // 목표 위치로 당기는 힘
    private val BOOST = 1.9f     // 관성을 이기려고 목표를 더 멀리 주는 배율
    private val LATENCY = 0.1f   // 조작 지연(초)
    private val HALF = 75f       // 캐릭터+장애물 반폭. 스치면 키우기

    private var lastX = -1f
    private var lastT = 0L
    private var vel = 0f          // px/초
    private var fall = 500f       // 낙하 속도 px/초 (실행 중 자동 측정)
    private var prev = IntArray(0)
    private var goal = -1f        // 직전에 고른 위치 (왔다 갔다 방지)

    fun reset() { lastX = -1f; vel = 0f; fall = 500f; prev = IntArray(0); goal = -1f }

    fun analyze(buf: ByteBuffer, row: Int, px: Int, w: Int, h: Int): Aim? {
        fun rgb(x: Int, y: Int, c: Int) = buf.get(y * row + x * px + c).toInt() and 255
        fun solid(x: Int, y: Int) = minOf(rgb(x, y, 0), rgb(x, y, 1), rgb(x, y, 2)) < 215

        // 1) 바닥의 회색 선 찾기 (자동 좌표 보정)
        var gy = -1; var left = 0; var right = 0
        var y = h / 2
        while (y < h * 9 / 10 && gy < 0) {
            var start = -1
            for (x in 0 until w step 4) {
                val r = rgb(x, y, 0); val g = rgb(x, y, 1); val b = rgb(x, y, 2)
                if (r in 165..205 && g in 165..205 && b in 170..215) {
                    if (start < 0) start = x
                    if (x - start > w * 0.4f) { gy = y; left = start; right = x }
                } else { if (gy == y) break; start = -1 }
            }
            y += 2
        }
        if (gy < 0) return null
        val s = (right - left) / 673f
        fun up(v: Int) = (gy - v * s).toInt().coerceAtLeast(0)

        // 2) 졸라맨 위치: 머리 높이에서 이전 위치와 가장 가까운 덩어리
        val blobs = mutableListOf<Pair<Int, Int>>()
        var a = -1; var z = -1
        for (x in left..right step 4) {
            var hit = false
            for (yy in up(118) until up(60) step 6) if (solid(x, yy)) { hit = true; break }
            if (hit) { if (a < 0) a = x; z = x }
            else if (a >= 0 && x - z > 16 * s) { blobs.add(a to z); a = -1 }
        }
        if (a >= 0) blobs.add(a to z)
        val me = (if (lastX < 0) blobs.maxByOrNull { it.second - it.first }
                  else blobs.minByOrNull { abs((it.first + it.second) / 2f - lastX) }) ?: return null
        val x0 = (me.first + me.second) / 2f
        val now = System.nanoTime()
        val dt = ((now - lastT) / 1e9f).coerceIn(0.005f, 0.2f)
        if (lastX >= 0) vel = vel * 0.5f + 0.5f * (x0 - lastX) / dt
        lastX = x0; lastT = now

        // 3) 열마다 가장 낮은 장애물의 바닥 y, 낙하 속도 측정
        val step = (8 * s).toInt().coerceAtLeast(4)
        val n = (right - left) / step + 1
        val low = IntArray(n) { -1 }
        for (i in 0 until n) {
            val x = left + i * step
            var yy = if (abs(x - x0) > 50 * s) up(40) else up(135)
            while (yy > up(920)) { if (solid(x, yy)) { low[i] = yy; break }; yy -= 3 }
        }
        if (prev.size == n) {
            // 졸라맨 옆으로 내려와 화면에서 구분이 안 되는 장애물은 직전 위치로 계속 추적
            for (i in 0 until n) {
                if (prev[i] < 0 || abs(left + i * step - x0) > 50 * s) continue
                val guess = prev[i] + (fall * dt).toInt()
                if (guess > up(135) && guess < gy && low[i] < guess) low[i] = guess
            }
            val d = (0 until n).filter { prev[it] >= 0 && low[it] - prev[it] in 3..(90 * s).toInt() }
                .map { low[it] - prev[it] }.sorted()
            if (d.size >= 3) fall = fall * 0.9f + 0.1f * (d[d.size / 2] / dt).coerceIn(300f * s, 1500f * s)
        }
        prev = low

        // 4) 후보 위치마다 관성 있는 움직임을 1초 미리 계산해 충돌 검사
        val half = HALF * s
        var best = x0; var bestCost = Float.MAX_VALUE
        var keep = x0; var keepCost = Float.MAX_VALUE
        var c = left + 25 * s
        while (c <= right - 25 * s) {
            var x = x0; var v = vel / 30f
            var cost = abs(c - x0) / w * 0.3f + abs(c - (left + right) / 2f) / w * 0.2f
            for (f in 1..30) {
                val t = f / 30f
                if (t > LATENCY) {
                    val p = x + v * LATENCY * 30
                    v = A * v + K * ((p + BOOST * (c - p)).coerceIn(left.toFloat(), right.toFloat()) - x)
                } 
                x = (x + v).coerceIn(left.toFloat(), right.toFloat())
                for (i in 0 until n) {
                    if (low[i] < 0 || abs(left + i * step - x) > half) continue
                    val y = low[i] + fall * t          // t초 뒤 장애물 바닥
                    if (y > gy - 130 * s && y < gy + 30 * s) cost += 10f * (1.2f - t)
                }
            }
            if (cost < bestCost) { bestCost = cost; best = c }
            if (abs(c - goal) <= 8 * s && cost < keepCost) { keepCost = cost; keep = c }
            c += 16 * s
        }
        // 확실히 더 나은 곳이 있을 때만 목표를 바꿈
        if (keepCost <= bestCost + 2f) best = keep
        goal = best
        val p = x0 + vel * LATENCY
        val cmd = (p + BOOST * (best - p)).coerceIn(left.toFloat(), right.toFloat())
        return Aim(cmd, x0, vel, (left + right) / 2f, gy + 295 * s, s, now)
    }
}
