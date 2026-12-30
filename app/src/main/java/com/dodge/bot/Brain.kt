package com.dodge.bot

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sqrt

/** fingerX/padY: 손가락을 놓을 화면 좌표 */
data class Aim(val fingerX: Float, val padY: Float, val time: Long)

/** 한 순간의 게임 상황. v 는 px/프레임, segs[i] 는 i번째 칸의 장애물 [위, 아래] */
class Seen(val x: Float, val v: Float, val segs: List<List<IntArray>>, val coins: List<Pair<Float, Float>>,
           val left: Int, val right: Int, val gy: Int, val s: Float, val step: Int)

class Brain {
    // ===== 튜닝 값 (플레이 영상 측정 + 시뮬레이션) =====
    // 학습으로 바뀌는 값: HALF, FOLLOW, DELAY, SOFT, CENTER, HYS, RATIO, VMAX, MOVE
    //   MOVE 클수록 짧게 움직임
    //   HALF 캐릭터 반폭 / FOLLOW 손가락을 따라가는 비율 / DELAY 조작 지연(초)
    //   RATIO 손가락 이동 = 졸라맨 이동 * RATIO / 경기장 폭 / VMAX 최고 속도(px/프레임)
    @Volatile var params = floatArrayOf(40f, 0.45f, 0.1f, 0.25f, 24f, 3f, 852f, 17f, 8f)
    var groundY = 0; var scale = 1f
    @Volatile var observeOnly = false   // 녹화 중: 보기만 하고 명령은 만들지 않음
    var state: Seen? = null             // 마지막으로 본 상황 (녹화·따라 배우기용)
    private val ACC = 4f         // 관성: 한 프레임에 바뀔 수 있는 속도
    private var floorY = -1      // 바닥선은 안 움직이므로 가장 길게 보인 값을 기억
    private var floorL = 0
    private var floorR = 0
    private val sent = ArrayDeque<Pair<Long, Float>>()   // 보낸 명령 (시각, 목표)

    private var lastX = -1f
    private var lastT = 0L
    private var vel = 0f          // px/초
    private var gravity = 0.95f   // 낙하 가속도 px/프레임² (배율 1 기준, 실행 중 자동 보정)
    private var prev = IntArray(0)
    private var near: List<List<IntArray>> = emptyList()
    private var goal = -1f        // 직전에 고른 위치 (왔다 갔다 방지)

    fun reset() { lastX = -1f; vel = 0f; gravity = 0.95f; floorY = -1; floorL = 0; floorR = 0; prev = IntArray(0); near = emptyList(); goal = -1f; sent.clear() }

    fun analyze(buf: ByteBuffer, row: Int, px: Int, w: Int, h: Int): Aim? {
        fun rgb(x: Int, y: Int, c: Int) = buf.get(y * row + x * px + c).toInt() and 255
        fun dark(x: Int, y: Int) = minOf(rgb(x, y, 0), rgb(x, y, 1), rgb(x, y, 2)) < 215

        // 1) 바닥의 회색 선 찾기 (자동 좌표 보정)
        // 졸라맨 다리나 잔해가 선을 끊어도 되도록, 회색 점이 가장 많은 줄의 양 끝을 씀
        var rowY = -1; var rowL = 0; var rowR = 0; var most = (w * 0.3f / 4).toInt()
        var y = h / 2
        while (y < h * 9 / 10) {
            var count = 0; var first = -1; var last = -1
            for (x in 0 until w step 4) {
                val r = rgb(x, y, 0); val g = rgb(x, y, 1); val b = rgb(x, y, 2)
                if (r in 165..205 && g in 165..205 && b in 170..215) {
                    count++; if (first < 0) first = x; last = x
                }
            }
            if (count > most) { most = count; rowY = y; rowL = first; rowR = last }
            y += 2
        }
        if (rowY >= 0 && rowR - rowL > floorR - floorL) { floorY = rowY; floorL = rowL; floorR = rowR }
        if (floorY < 0) return null
        val gy = floorY; val left = floorL; val right = floorR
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

        groundY = gy; scale = s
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
        var x0 = if (lastX < 0) {
            if (me == null) return null
            (me.first + me.second) / 2f
        } else {
            val guess = (lastX + vel * dt).coerceIn(left.toFloat(), right.toFloat())
            val seenX = me?.let { (it.first + it.second) / 2f }
            if (seenX != null && abs(seenX - guess) < 60 * s) seenX else guess
        }
        // 모자와 목도리는 한쪽으로 치우치므로, 몸통 선으로 중심을 보정
        var sum = 0f; var cnt = 0
        for (xx in (x0 - 45 * s).toInt().coerceAtLeast(left)..(x0 + 45 * s).toInt().coerceAtMost(right) step 2)
            for (yy in up(48) until up(34) step 3) if (solid(xx, yy)) { sum += xx; cnt++ }
        if (cnt in 2..40) x0 = sum / cnt
        if (lastX >= 0) vel = vel * 0.5f + 0.5f * (x0 - lastX) / dt
        lastX = x0; lastT = now

        // 3) 열마다 장애물 "전부" 찾기 (위에 겹쳐 오는 것까지), 낙하 속도 측정
        val step = (8 * s).toInt().coerceAtLeast(4)
        val n = (right - left) / step + 1
        val low = IntArray(n) { -1 }
        val segs = Array(n) { mutableListOf<IntArray>() }   // [위 y, 아래 y]
        for (i in 0 until n) {
            val x = left + i * step
            var yy = if (abs(x - x0) > 50 * s) up(55) else up(135)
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
            val spawnY = gy - 890 * s
            val frames = dt * 30
            val d = (0 until n).filter { prev[it] >= 0 && low[it] - prev[it] in 3..(90 * s).toInt() && prev[it] - spawnY > 60 * s }
                .map { val v = (low[it] - prev[it]) / frames; v * v / (2 * ((low[it] + prev[it]) / 2f - spawnY)) / s }.sorted()
            if (d.size >= 3) gravity = gravity * 0.95f + 0.05f * d[d.size / 2].coerceIn(0.7f, 2.5f)
            // 졸라맨 옆으로 내려와 화면에서 구분이 안 되는 장애물은 계속 추적
            for (i in 0 until n) {
                val cx = left + i * step
                val hidden = (up(135) until gy step cell).any { mask[(it / cell) * cw + cx / cell] }
                if (abs(cx - x0) > 50 * s && !hidden) continue
                for (g in near.getOrElse(i) { emptyList() }) {
                    val move = drop(g[1], dt * 30, gy, s).toInt()
                    val t = g[0] + move; val b = g[1] + move
                    if (b > up(135) && t < gy && segs[i].none { it[1] >= t && it[0] <= b }) segs[i].add(intArrayOf(t, b))
                }
            }
        }
        near = segs.map { it.toList() }
        prev = low

        state = Seen(x0, vel / 30f, near, coins, left, right, gy, s, step)
        if (observeOnly) return null
        val best = plan(x0, vel / 30f, segs, coins, left, right, gy, s, step, w, now)

        // 게임은 손가락의 가로 위치를 그대로 따라감
        val padX = w / 2f
        val fingerX = (padX + (best - (left + right) / 2f) * params[6] / (right - left)).coerceIn(w * 0.03f, w * 0.97f)
        return Aim(fingerX, gy + 295 * s, now)
    }

    // 장애물은 위에서 속도 0으로 나타나 점점 빨라짐: frames 프레임 뒤에 떨어지는 거리
    private fun drop(bottom: Int, frames: Float, gy: Int, s: Float): Float {
        val d = (bottom - (gy - 890 * s)).coerceAtLeast(1f)
        val r = sqrt(d) + sqrt(gravity * s / 2) * frames
        return r * r - d
    }

    /** 화면에서 읽은 상황으로 가야 할 위치를 고름 (모의 학습에서도 같은 함수를 씀) */
    fun plan(x0: Float, v0: Float, segs: Array<out List<IntArray>>, coins: List<Pair<Float, Float>>,
             left: Int, right: Int, gy: Int, s: Float, step: Int, w: Int, now: Long): Float {
        val p = params
        val HALF = p[0]; val FOLLOW = p[1]; val DELAY = p[2]; val VMAX = p[7]
        val n = segs.size
        // 위험 지도: danger[f][i] = f프레임 뒤 i열이 졸라맨 높이에 걸리는가
        val frames = 45   // 1.5초
        val danger = Array(frames + 1) { BooleanArray(n) }
        for (i in 0 until n) for (g in segs[i]) for (f in 1..frames) {
            val move = drop(g[1], f.toFloat(), gy, s)
            if (g[1] + move > gy - 130 * s && g[0] + move < gy) danger[f][i] = true
        }
        // 각 위치에서 부딪힘(2) / 아슬아슬(1) / 안전(0)
        val hard = (HALF * s / step).toInt()
        val soft = ((HALF + 30f) * s / step).toInt()
        val risk = Array(frames + 1) { IntArray(n) }
        for (f in 1..frames) for (i in 0 until n) {
            if (!danger[f][i]) continue
            for (k in (i - soft).coerceAtLeast(0)..(i + soft).coerceAtMost(n - 1))
                risk[f][k] = maxOf(risk[f][k], if (abs(k - i) <= hard) 2 else 1)
        }

        // 이미 보낸 명령이 반영되는 구간을 먼저 계산 (최고 속도와 관성 포함)
        var x = x0; var v = v0
        fun move(to: Float) {
            val want = (FOLLOW * (to - x)).coerceIn(-VMAX * s, VMAX * s)
            v += (want - v).coerceIn(-ACC * s, ACC * s)
            x += v
            if (x < left || x > right) { x = x.coerceIn(left.toFloat(), right.toFloat()); v = 0f }
        }
        val wait = (DELAY * 30 + 0.5f).toInt()
        val path = FloatArray(wait + 1) { x0 }
        for (f in 1..wait) {
            val at = now + ((f / 30f - DELAY) * 1e9f).toLong()
            move(sent.lastOrNull { it.first <= at }?.second ?: x0)
            path[f] = x
        }
        val startX = x; val startV = v

        // "먼저 A, 다음에 B" 를 모두 시험해서 가장 안전한 길 선택
        val lo = left + 20 * s; val hi = right - 20 * s
        val spots = mutableListOf<Float>()
        var c = lo
        while (c <= hi) { spots.add(c); c += 24 * s }
        spots.add(hi)
        var best = x0; var bestCost = Float.MAX_VALUE
        var keep = x0; var keepCost = Float.MAX_VALUE
        for (turn in intArrayOf(6, 12, 22)) for (c1 in spots) for (c2 in spots) {
            x = startX; v = startV
            var cost = (abs(c1 - x0) + abs(c2 - c1) * 0.5f) / w * p[8]   // 짧은 이동 선호
            var got = 0
            for (f in 1..frames) {
                if (f <= wait) x = path[f]
                else { if (f == wait + 1) x = startX; move(if (f - wait <= turn) c1 else c2) }
                for (k in 0 until minOf(coins.size, 8)) {
                    val coin = coins[k]
                    val cy = coin.second + drop(coin.second.toInt(), f.toFloat(), gy, s)
                    if (got and (1 shl k) == 0 && cy > gy - 120 * s && cy < gy - 30 * s && abs(x - coin.first) < 35 * s) {
                        got = got or (1 shl k); cost -= 60f
                    }
                }
                val r = risk[f][((x - left) / step + 0.5f).toInt().coerceIn(0, n - 1)]
                if (r == 2) { cost += 1000f + (frames - f) * 100f; break }
                if (r == 1) cost += (frames - f) * p[3]
            }
            cost += abs(x - (left + right) / 2f) / w * p[4]
            if (cost < bestCost) { bestCost = cost; best = c1 }
            if (abs(c1 - goal) <= 8 * s && cost < keepCost) { keepCost = cost; keep = c1 }
        }
        if (keepCost <= bestCost + p[5]) best = keep
        goal = best
        sent.addLast(now to best)
        while (sent.size > 30) sent.removeFirst()
        return best
    }
}
