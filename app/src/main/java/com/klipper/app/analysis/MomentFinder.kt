package com.klipper.app.analysis

import android.content.Context
import android.net.Uri
import com.klipper.app.audio.AudioDecoder
import com.klipper.app.model.Moment
import com.klipper.app.model.Settings
import com.klipper.app.twitch.TwitchSignals
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Этап 1: ищем всплески громкости (смех, крик, резкий звук) по всему файлу.
 * Этап 2 (Pipeline): уточняем кандидатов распознанной речью.
 */
object MomentFinder {

    fun candidates(
        context: Context,
        uri: Uri,
        durationSec: Double,
        s: Settings,
        count: Int,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ): List<Moment> {
        val n = durationSec.toInt() + 2
        val sumSq = DoubleArray(n)
        val cnt = IntArray(n)
        var lastReported = 0f

        AudioDecoder.decode(context, uri, 0, 0, isCancelled) { chunk, firstSample ->
            for (i in chunk.indices) {
                val sec = ((firstSample + i) / AudioDecoder.RATE).toInt()
                if (sec in 0 until n) {
                    val v = chunk[i] / 32768.0
                    sumSq[sec] += v * v; cnt[sec]++
                }
            }
            val p = (firstSample / AudioDecoder.RATE.toFloat() / durationSec.toFloat()).coerceIn(0f, 1f)
            if (p - lastReported > 0.01f) { lastReported = p; onProgress(p) }
        }
        if (isCancelled()) return emptyList()

        val db = DoubleArray(n) { i ->
            if (cnt[i] == 0) -90.0 else 20 * log10(sqrt(sumSq[i] / cnt[i]) + 1e-5)
        }
        val sorted = db.sortedArray()
        val median = sorted[n / 2]
        val mad = db.map { abs(it - median) }.sorted()[n / 2] * 1.4826 + 1e-6

        // громкость относительно «обычной» и резкий скачок относительно предыдущих 10 секунд
        val raw = DoubleArray(n)
        for (i in 0 until n) {
            val loud = (db[i] - median) / mad
            val from = max(0, i - 10)
            val prev = if (i > from) (from until i).map { db[it] }.average() else db[i]
            val jump = (db[i] - prev) / mad
            raw[i] = 0.6 * loud + 0.4 * jump
        }
        val score = DoubleArray(n) { i ->
            val a = max(0, i - 1); val b = min(n - 1, i + 1)
            (a..b).map { raw[it] }.average()
        }

        val longVideo = durationSec >= 1800
        val from = if (longVideo) s.skipStartSeconds else 0
        val to = durationSec.toInt() - (if (longVideo) s.skipEndSeconds else 0)
        val gap = max(if (longVideo) s.minGapSeconds else s.minClipSeconds / 2, s.maxClipSeconds)

        val order = (from until to.coerceAtMost(n)).sortedByDescending { score[it] }
        val picked = ArrayList<Int>()
        for (sec in order) {
            if (picked.size >= count) break
            if (picked.none { abs(it - sec) < gap }) picked += sec
        }
        val minLen = s.minClipSeconds.toDouble()
        val maxLen = max(s.maxClipSeconds.toDouble(), minLen)
        return picked.map { sec ->
            // клип начинается чуть раньше пика и тянется, пока «движуха» не затихла (но не меньше min и не больше max)
            val thr = max(0.8, score[sec] * 0.35)
            var st = max(0.0, sec - 0.4 * minLen)
            var en = min(durationSec, st + minLen)
            while (en - st < maxLen && en < durationSec) {
                val a = en.toInt(); val b = min(n - 1, a + 4)
                if ((a..b).maxOf { score[it] } < thr) break
                en += 1.0
            }
            en = min(en, durationSec)
            if (en - st < minLen) st = max(0.0, en - minLen)
            Moment(sec.toDouble(), score[sec], "громкий момент", emptyList(), st, en)
        }
    }

    /**
     * Моменты по сигналам Twitch (без звука): клипы зрителей главные, скорость чата помогает и добирает остальное.
     * Выполняется за доли секунды, поэтому звук всей записи качать не нужно.
     */
    fun fromSignals(sig: TwitchSignals.Result, durationSec: Double, s: Settings, count: Int): List<Moment> {
        val n = durationSec.toInt() + 2
        val clipLayer = DoubleArray(n)
        val chatLayer = DoubleArray(n)

        // клипы зрителей: чем больше просмотров и чем больше людей нарезали одно и то же место, тем выше
        for (c in sig.clips) {
            val peak = (c.offsetSec + c.durSec * 0.5).toInt()
            val h = 0.35 + kotlin.math.ln(1.0 + c.views) / 6.0
            for (d in -20..20) {
                val i = peak + d
                if (i in 0 until n) clipLayer[i] += h * (1.0 - abs(d) / 21.0)
            }
        }

        // скорость чата: насколько быстрее обычного (устойчивая оценка по медиане)
        if (sig.chat.size >= 8) {
            val rates = sig.chat.map { it.perSec }.sorted()
            val med = rates[rates.size / 2]
            val mad = sig.chat.map { abs(it.perSec - med) }.sorted()[sig.chat.size / 2] * 1.4826 + 0.05
            val longVideo = durationSec >= 1800
            val from = if (longVideo) s.skipStartSeconds else 0
            val to = durationSec.toInt() - (if (longVideo) s.skipEndSeconds else 0)
            val half = max(20, ((sig.chat.getOrNull(1)?.sec ?: 40.0) - sig.chat[0].sec).toInt() / 2 + 10)
            for (p in sig.chat) {
                val z = (p.perSec - med) / mad
                val h = (z / 5.0).coerceIn(0.0, 1.0)
                if (h <= 0.0) continue
                val c = p.sec.toInt()
                if (c < from || c > to) continue
                for (d in -half..half) {
                    val i = c + d
                    if (i in 0 until n) chatLayer[i] = max(chatLayer[i], h * (1.0 - abs(d) / (half + 1.0)))
                }
            }
        }

        val total = DoubleArray(n) { clipLayer[it] * 1.0 + chatLayer[it] * 0.6 }
        val gap = max(if (durationSec >= 1800) s.minGapSeconds else s.minClipSeconds / 2, s.maxClipSeconds)
        val order = (0 until n).filter { total[it] > 0.05 }.sortedByDescending { total[it] }
        val picked = ArrayList<Int>()
        for (sec in order) {
            if (picked.size >= count) break
            if (picked.none { abs(it - sec) < gap }) picked += sec
        }

        val minLen = s.minClipSeconds.toDouble()
        val maxLen = max(s.maxClipSeconds.toDouble(), minLen)
        return picked.map { sec ->
            val near = sig.clips.filter { abs((it.offsetSec + it.durSec * 0.5) - sec) <= 30 }
            val chatHot = chatLayer[sec] > 0.3
            val reason = when {
                near.isNotEmpty() && chatHot -> "клипы зрителей (${near.size}) + всплеск чата"
                near.isNotEmpty() -> "зрители нарезали клипы: ${near.size}, до ${near.maxOf { it.views }} просмотров"
                else -> "всплеск чата"
            }
            // окно клипа: если зрители нарезали это место, берём их границы, иначе чуть раньше пика
            var st: Double; var en: Double
            if (near.isNotEmpty()) {
                st = near.minOf { it.offsetSec } - 4.0
                en = near.maxOf { it.offsetSec + it.durSec } + 2.0
            } else {
                st = sec - 0.65 * minLen
                en = st + (minLen + maxLen) / 2
            }
            val len = (en - st).coerceIn(minLen, maxLen)
            val mid = if (near.isNotEmpty()) sec.toDouble() else (st + en) / 2
            st = mid - len * 0.5
            if (near.isEmpty()) st = sec - 0.65 * len
            st = st.coerceIn(0.0, max(0.0, durationSec - len))
            en = min(durationSec, st + len)
            Moment(sec.toDouble(), total[sec] * 4.0, reason, emptyList(), st, en)
        }
    }
}
