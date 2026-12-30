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
    private val HALF = 62f       // 캐릭터+장애물 반폭. 스치면 키우기

    private var lastX = -1f
    private var lastT = 0L
    private var vel = 0f          // px/초
    private var fall = 500f       // 낙하 속도 px/초 (실행 중 자동 측정)
    private var prev = IntArray(0)
    private var near: List<List<IntArray>> = emptyList()
    private var goal = -1f        // 직전에 고른 위치 (왔다 갔다 방지)

    fun reset() { lastX = -1f; vel = 0f; fall = 500f; prev = IntArray(0); near = emptyList(); goal = -1f }

    fun analyze(buf: ByteBuffer, row: Int, px: Int, w: Int, h: Int): Aim? {
        fun rgb(x: Int, y: Int, c: Int) = buf.get(y * row + x * px + c).toInt() and 255
        fun dark(x: Int, y: Int) = minOf(rgb(x, y, 0), rgb(x, y, 1), rgb(x, y, 2)) < 215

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

        // 1.5) 금색(코인, +100 글자)은 장애물에서 제외. 빨강이 섞이면 썰매라서 제외하지 않음
        val cell = (12 * s).toInt().coerceAtLeast(6)
        val cw = w / cell + 1; val ch = gy / cell + 1
        val gold = BooleanArray(cw * ch); val red = BooleanArray(cw * ch)
        for (yy in up(920) until gy - 8 step 4) for (xx in left..right step 4) {
            val r = rgb(xx, yy, 0); val g = rgb(xx, yy, 1); val bl = rgb(xx, yy, 2)
            val k = (yy / cell) * cw + xx / cell
            if (r > 190 && g > 130 && bl < 130 && r - bl > 90) gold[k] = true
            if (r > 140 && g < 80 && bl < 80) red[k] = true
        }
        val mask = BooleanArray(cw * ch)
        val coins = mutableListOf<Pair<Float, Float>>()
        val seen = BooleanArray(cw * ch)
        for (start in gold.indices) {
            if (!gold[start] || seen[start]) continue
            val stack = mutableListOf(start); seen[start] = true
            var x1 = cw; var x2 = 0; var y1 = ch; var y2 = 0; var count = 0
            while (stack.isNotEmpty()) {
                val k = stack.removeAt(stack.size - 1)
                val cx = k % cw; val cy = k / cw; count++
                x1 = minOf(x1, cx); x2 = maxOf(x2, cx); y1 = minOf(y1, cy); y2 = maxOf(y2, cy)
                for (dy in -1..1) for (dx in -1..1) {
                    val m = (cy + dy) * cw + cx + dx
                    if (cx + dx in 0 until cw && cy + dy in 0 until ch && gold[m] && !seen[m]) { seen[m] = true; stack.add(m) }
                }
            }
            var reds = 0
            for (cy in y1..y2) for (cx in x1..x2) if (red[cy * cw + cx]) reds++
            if (reds * 2 > count) continue
            for (cy in y1..y2) for (cx in x1..x2) mask[cy * cw + cx] = true
            val wide = (x2 - x1 + 1) * cell; val tall = (y2 - y1 + 1) * cell
            if (wide in (30 * s).toInt()..(75 * s).toInt() && tall in (30 * s).toInt()..(75 * s).toInt())
                coins.add((x1 + x2 + 1) * cell / 2f to (y1 + y2 + 1) * cell / 2f)
        }
        fun solid(x: Int, y: Int) = dark(x, y) && !mask[(y / cell).coerceAtMost(ch - 1) * cw + x / cell]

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
                  else blobs.minByOrNull { abs((it.first + it.second) / 2f - lastX) })
        val now = System.nanoTime()
        val dt = ((now - lastT) / 1e9f).coerceIn(0.005f, 0.2f)
        val x0 = if (lastX < 0) {
            if (me == null) return null
            (me.first + me.second) / 2f
        } else {
            val guess = (lastX + vel * dt).coerceIn(left.toFloat(), right.toFloat())
            val seenX = me?.let { (it.first + it.second) / 2f }
            if (seenX != null && abs(seenX - guess) < 60 * s) seenX else guess
        }
        if (lastX >= 0) vel = vel * 0.5f + 0.5f * (x0 - lastX) / dt
        lastX = x0; lastT = now

        // 3) 열마다 장애물 "전부" 찾기 (위에 겹쳐 오는 것까지), 낙하 속도 측정
        val step = (8 * s).toInt().coerceAtLeast(4)
        val n = (right - left) / step + 1
        val low = IntArray(n) { -1 }
        val segs = Array(n) { mutableListOf<IntArray>() }   // [위 y, 아래 y]
        for (i in 0 until n) {
            val x = left + i * step
            var yy = if (abs(x - x0) > 50 * s) up(40) else up(135)
            var top = -1; var bottom = -1
            while (yy > up(920)) {
                if (solid(x, yy)) {
                    // 흰 속이 있는 그림은 30px 이내면 하나로 묶음
                    if (bottom >= 0 && top - yy > 30 * s) { segs[i].add(intArrayOf(top, bottom)); bottom = -1 }
                    if (bottom < 0) bottom = yy
                    top = yy
                }
                yy -= 3
            }
            if (bottom >= 0) segs[i].add(intArrayOf(top, bottom))
            if (segs[i].isNotEmpty()) low[i] = segs[i][0][1]
        }
        if (prev.size == n) {
            val d = (0 until n).filter { prev[it] >= 0 && low[it] - prev[it] in 3..(90 * s).toInt() }
                .map { low[it] - prev[it] }.sorted()
            if (d.size >= 3) fall = fall * 0.9f + 0.1f * (d[d.size / 2] / dt).coerceIn(300f * s, 1500f * s)
            // 졸라맨 옆으로 내려와 화면에서 구분이 안 되는 장애물은 계속 추적
            for (i in 0 until n) {
                val cx = left + i * step
                val hidden = (up(135) until gy step cell).any { mask[(it / cell) * cw + cx / cell] }
                if (abs(cx - x0) > 50 * s && !hidden) continue
                for (g in near.getOrElse(i) { emptyList() }) {
                    val move = (fall * dt).toInt()
                    val t = g[0] + move; val b = g[1] + move
                    if (b > up(135) && t < gy && segs[i].none { it[1] >= t && it[0] <= b }) segs[i].add(intArrayOf(t, b))
                }
            }
        }
        near = segs.map { it.toList() }
        prev = low

        // 4) 위험 지도: danger[f][i] = f프레임 뒤 i열이 졸라맨 높이에 걸리는가
        val frames = 45   // 1.5초
        val danger = Array(frames + 1) { BooleanArray(n) }
        for (i in 0 until n) for (g in segs[i]) for (f in 1..frames) {
            val drop = fall * f / 30f
            if (g[1] + drop > gy - 130 * s && g[0] + drop < gy) danger[f][i] = true
        }
        // 각 위치에서 부딪힘(2) / 아슬아슬(1) / 안전(0)
        val hard = (HALF * s / step).toInt()
        val soft = ((HALF + 35f) * s / step).toInt()
        val risk = Array(frames + 1) { IntArray(n) }
        for (f in 1..frames) for (i in 0 until n) {
            if (!danger[f][i]) continue
            for (k in (i - soft).coerceAtLeast(0)..(i + soft).coerceAtMost(n - 1))
                risk[f][k] = maxOf(risk[f][k], if (abs(k - i) <= hard) 2 else 1)
        }

        // 5) "먼저 A로 갔다가 다음에 B로" 를 모두 시험해서 가장 오래 사는 길 선택
        val lo = left + 25 * s; val hi = right - 25 * s
        val spots = mutableListOf<Float>()
        var c = lo
        while (c <= hi) { spots.add(c); c += 24 * s }
        spots.add(hi)
        var best = x0; var bestCost = Float.MAX_VALUE
        var keep = x0; var keepCost = Float.MAX_VALUE
        for (c1 in spots) for (c2 in spots) {
            var x = x0; var v = vel / 30f
            var got = 0   // 이미 먹은 코인 (비트)
            var cost = abs(c1 - x0) / w * 0.5f
            for (f in 1..frames) {
                val goalX = if (f <= 15) c1 else c2
                if (f / 30f > LATENCY) {
                    val p = x + v * LATENCY * 30
                    v = A * v + K * ((p + BOOST * (goalX - p)).coerceIn(left.toFloat(), right.toFloat()) - x)
                }
                x += v
                if (x < left || x > right) { x = x.coerceIn(left.toFloat(), right.toFloat()); v = 0f }
                // 코인(+100점): 안전한 길 중에서는 먹는 쪽을 선택
                for ((k, coin) in coins.withIndex().take(8)) {
                    val cy = coin.second + fall * f / 30f
                    if (got and (1 shl k) == 0 && cy > gy - 120 * s && cy < gy - 30 * s && abs(x - coin.first) < 35 * s) {
                        got = got or (1 shl k); cost -= 60f
                    }
                }
                val r = risk[f][((x - left) / step + 0.5f).toInt().coerceIn(0, n - 1)]
                if (r == 2) { cost += 1000f + (frames - f) * 100f; break }
                if (r == 1) cost += (frames - f) * 0.05f
                // 벽에 붙으면 도망갈 곳이 반으로 줄어듦
                val wall = minOf(x - left, right - x)
                if (wall < 180 * s) cost += (1f - wall / (180 * s)) * 2f
            }
            cost += abs(x - (left + right) / 2f) / w * 60f
            if (cost < bestCost) { bestCost = cost; best = c1 }
            if (abs(c1 - goal) <= 8 * s && cost < keepCost) { keepCost = cost; keep = c1 }
        }
        // 확실히 더 나은 곳이 있을 때만 목표를 바꿈
        if (keepCost <= bestCost + 1f) best = keep
        goal = best
        val p = x0 + vel * LATENCY
        val cmd = (p + BOOST * (best - p)).coerceIn(left.toFloat(), right.toFloat())
        return Aim(cmd, x0, vel, (left + right) / 2f, gy + 295 * s, s, now)
    }
}
