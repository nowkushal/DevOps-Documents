package com.kushal.speechtranslator

enum class Gender(val label: String) {
    MALE("male"),
    FEMALE("female"),
    UNKNOWN("unknown")
}

/** Guesses speaker gender from the median voice pitch of one speech segment. */
object PitchGender {

    fun detect(x: FloatArray, sampleRate: Int): Gender {
        val f0 = medianPitch(x, sampleRate)
        return when {
            f0 <= 0f -> Gender.UNKNOWN
            f0 < 165f -> Gender.MALE
            else -> Gender.FEMALE
        }
    }

    private fun medianPitch(x: FloatArray, sr: Int): Float {
        val frame = sr * 40 / 1000
        val hop = sr * 20 / 1000
        val minLag = sr / 400
        val maxLag = sr / 70
        if (x.size < frame + maxLag + hop) return 0f

        var total = 0.0
        for (v in x) total += (v * v).toDouble()
        val rmsAll = Math.sqrt(total / x.size)

        val found = ArrayList<Float>()
        val r = FloatArray(maxLag + 1)
        var start = 0
        while (start + frame + maxLag < x.size) {
            var e = 0.0
            for (i in 0 until frame) {
                val v = x[start + i]
                e += (v * v).toDouble()
            }
            val rms = Math.sqrt(e / frame)
            if (e > 0.0 && rms > rmsAll * 0.6) {
                var best = 0f
                for (lag in minLag..maxLag) {
                    var s = 0.0
                    for (i in 0 until frame) {
                        s += (x[start + i] * x[start + i + lag]).toDouble()
                    }
                    val nv = (s / e).toFloat()
                    r[lag] = nv
                    if (nv > best) best = nv
                }
                if (best > 0.5f) {
                    var pick = -1
                    for (lag in (minLag + 1) until maxLag) {
                        if (r[lag] >= best * 0.9f && r[lag] >= r[lag - 1] && r[lag] >= r[lag + 1]) {
                            pick = lag
                            break
                        }
                    }
                    if (pick > 0) found.add(sr.toFloat() / pick)
                }
            }
            start += hop
        }
        if (found.size < 5) return 0f
        found.sort()
        return found[found.size / 2]
    }
}
