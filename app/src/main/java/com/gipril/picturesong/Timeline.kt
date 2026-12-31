package com.gipril.picturesong

/** Which clip is on the screen at which moment. Plain Kotlin: the preview and the export both ask it. */
object Timeline {

    const val TRANS_MS = 650L

    class Item(val durMs: Long, val card: Boolean)
    class Slot(val clip: Int, val start: Long, val dur: Long) { val end: Long get() = start + dur }

    /** [next] is -1 outside a transition; [p] goes 0 to 1 through it */
    class Moment(val cur: Int, val next: Int, val p: Float)

    /**
     * Opening and closing cards are shown once; only what is between them goes round when the
     * song is longer. The last round is cut so the film ends with the song.
     */
    fun build(items: List<Item>, songMs: Long, beats: List<Int>?, loop: Boolean): List<Slot> {
        if (items.isEmpty()) return emptyList()
        var lead = 0
        while (lead < items.size && items[lead].card) lead++
        var tail = 0
        while (tail < items.size - lead && items[items.size - 1 - tail].card) tail++
        val body = items.size - lead - tail
        val order = ArrayList<Int>()
        val durs = ArrayList<Long>()

        if (beats != null && beats.isNotEmpty()) {
            val n = if (loop && body > 0) maxOf(beats.size, items.size) else items.size
            for (k in 0 until n) {
                val c = when {
                    k < lead || body == 0 -> k
                    k >= n - tail -> items.size - (n - k)
                    else -> lead + (k - lead) % body
                }
                order.add(c)
                durs.add((beats.getOrNull(k)?.toLong() ?: items[c].durMs).coerceAtLeast(300L))
            }
        } else {
            val once = items.sumOf { it.durMs }
            if (loop && body > 0 && songMs > once + 500) {
                for (i in 0 until lead) { order.add(i); durs.add(items[i].durMs) }
                var left = songMs - items.take(lead).sumOf { it.durMs } - items.takeLast(tail).sumOf { it.durMs }
                var k = 0
                while (left > 0) {
                    val c = lead + k % body
                    val d = items[c].durMs.coerceAtLeast(300L)
                    if (left >= d) { order.add(c); durs.add(d); left -= d }
                    else {
                        if (left >= 800L) { order.add(c); durs.add(left) } else durs[durs.size - 1] = durs.last() + left
                        left = 0
                    }
                    k++
                }
                for (i in items.size - tail until items.size) { order.add(i); durs.add(items[i].durMs) }
            } else {
                for (i in items.indices) { order.add(i); durs.add(items[i].durMs) }
            }
        }
        val out = ArrayList<Slot>()
        var t = 0L
        for (i in order.indices) { out.add(Slot(order[i], t, durs[i])); t += durs[i] }
        return out
    }

    fun total(slots: List<Slot>): Long = slots.lastOrNull()?.end ?: 0L

    fun transMs(a: Slot, b: Slot): Long = minOf(TRANS_MS, minOf(a.dur, b.dur) / 2)

    fun indexAt(slots: List<Slot>, t: Long): Int {
        var lo = 0
        var hi = slots.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (slots[mid].start <= t) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** a transition fills the end of the clip that is leaving, so the new clip starts on the beat */
    fun at(slots: List<Slot>, t: Long): Moment {
        val i = indexAt(slots, t)
        if (i + 1 >= slots.size) return Moment(i, -1, 0f)
        val d = transMs(slots[i], slots[i + 1])
        val from = slots[i].end - d
        if (t < from || d <= 0) return Moment(i, -1, 0f)
        return Moment(i, i + 1, ((t - from).toFloat() / d).coerceIn(0f, 1f))
    }
}
