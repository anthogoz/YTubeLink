package fr.lnkhey.ytubelink

/**
 * Fair queue: where to insert a video added "at the end" by [by].
 * Each person gets turns: their 1st upcoming video plays before the others'
 * 2nd ones, etc. Radio videos ([radio]) always play after the humans' ones.
 *
 * Without the fair queue ([fair] false), the video simply goes to the end,
 * but still before the radio videos.
 *
 * [bys]: who added each video of the queue; [upStart]: index of the first
 * upcoming video. Returns the insertion index.
 */
object Fair {
    fun insertIndex(bys: List<String>, upStart: Int, by: String, radio: String, fair: Boolean = true): Int {
        if (by == radio) return bys.size
        val start = upStart.coerceIn(0, bys.size)
        if (!fair) {
            // No turns: just before the radio videos, otherwise at the very end.
            for (i in start until bys.size) if (bys[i] == radio) return i
            return bys.size
        }
        val counts = HashMap<String, Int>()
        val rounds = IntArray(bys.size)
        for (i in start until bys.size) {
            val who = bys[i]
            rounds[i] = if (who == radio) {
                Int.MAX_VALUE
            } else {
                val c = (counts[who] ?: 0) + 1
                counts[who] = c
                c
            }
        }
        val mine = (counts[by] ?: 0) + 1
        for (i in start until bys.size) if (rounds[i] > mine) return i
        return bys.size
    }
}
