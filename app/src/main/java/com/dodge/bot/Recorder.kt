package com.dodge.bot

import kotlin.math.abs

/** 사람이 플레이하는 상황을 모았다가, 사람과 비슷하게 움직이는 값을 찾음 */
class Recorder {
    private class Frame(val time: Long, val seen: Seen)
    private val frames = ArrayList<Frame>()
    val size get() = frames.size

    fun add(time: Long, seen: Seen) { if (frames.size < 9000) frames.add(Frame(time, seen)) }   // 최대 약 5분
    fun clear() = frames.clear()

    fun csv(): String = buildString {
        appendLine("ms,x,v,left,right,groundY,scale,step,obstacles(column:top-bottom)")
        val t0 = frames.firstOrNull()?.time ?: 0L
        for (f in frames) {
            val q = f.seen
            append("${(f.time - t0) / 1_000_000},${q.x},${q.v},${q.left},${q.right},${q.gy},${q.s},${q.step},")
            q.segs.forEachIndexed { i, list -> for (g in list) append("$i:${g[0]}-${g[1]};") }
            appendLine()
        }
    }

    /** 사람이 약 0.3초 뒤에 간 곳과 봇이 고른 곳의 평균 차이(px). 작을수록 비슷함 */
    fun gap(params: FloatArray, w: Int): Float {
        val every = maxOf(1, frames.size / 250)
        var sum = 0f; var n = 0; var j = 0
        for (i in 0 until frames.size step every) {
            val now = frames[i]
            if (j < i) j = i
            while (j < frames.size && frames[j].time - now.time < 300_000_000L) j++
            if (j >= frames.size || frames[j].time > frames.last().time - 1_500_000_000L) break   // 죽기 직전은 배우지 않음
            val q = now.seen
            val brain = Brain(); brain.params = params
            val best = brain.plan(q.x, q.v, Array(q.segs.size) { q.segs[it] }, q.coins,
                q.left, q.right, q.gy, q.s, q.step, w, now.time)
            val bot = (best - q.x).coerceIn(-120f * q.s, 120f * q.s)
            sum += abs(bot - (frames[j].seen.x - q.x)); n++
        }
        return if (n == 0) Float.MAX_VALUE else sum / n
    }

    /** 움직이는 습관(SOFT, CENTER, MOVE)만 사람에게 맞춤. 안전 거리는 건드리지 않음 */
    fun imitate(start: FloatArray, w: Int, tries: Int = 40): FloatArray {
        val lo = mapOf(3 to 0.05f, 4 to 0f, 8 to 2f)
        val hi = mapOf(3 to 0.6f, 4 to 60f, 8 to 30f)
        val rnd = java.util.Random(1)
        var best = start.copyOf(); var bestGap = gap(best, w)
        repeat(tries) {
            val t = best.copyOf()
            for (i in lo.keys) t[i] = (t[i] + rnd.nextGaussian().toFloat() * 0.2f * (hi[i]!! - lo[i]!!)).coerceIn(lo[i]!!, hi[i]!!)
            val g = gap(t, w)
            if (g < bestGap) { best = t; bestGap = g }
        }
        return best
    }
}
