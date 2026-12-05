package com.ebarlite

/**
 * Replaces each of the first [n] points by a weighted average of its neighbours within [halfWidth] seconds
 * (triangular weights), writing the result to [out]. Rounds off the machine's 1 Hz pressure steps and sensor noise.
 */
fun smoothSeries(xs: FloatArray, ys: FloatArray, n: Int, halfWidth: Float, out: FloatArray) {
    if (halfWidth <= 0f) {
        System.arraycopy(ys, 0, out, 0, n)
        return
    }
    for (i in 0 until n) {
        var sum = ys[i]
        var w = 1f
        var j = i - 1
        while (j >= 0 && xs[i] - xs[j] < halfWidth) {
            val wt = 1f - (xs[i] - xs[j]) / halfWidth
            sum += ys[j] * wt; w += wt; j--
        }
        j = i + 1
        while (j < n && xs[j] - xs[i] < halfWidth) {
            val wt = 1f - (xs[j] - xs[i]) / halfWidth
            sum += ys[j] * wt; w += wt; j++
        }
        out[i] = sum / w
    }
}
