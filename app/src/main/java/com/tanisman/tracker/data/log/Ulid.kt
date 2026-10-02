package com.tanisman.tracker.data.log

import java.security.SecureRandom

/**
 * ULID: a 26-character Crockford base-32 identifier whose first 48 bits are the
 * millisecond timestamp.
 *
 * Chosen over UUIDv4 because the log is sorted by `ts` with the id as the
 * tie-break, and a lexicographically sortable id makes that tie-break agree
 * with time order instead of being arbitrary.
 *
 * Generation is monotonic within a millisecond: the random component is
 * incremented rather than redrawn, so two events captured in the same
 * millisecond keep the order they were written in.
 */
object Ulid {
    private const val ENCODING = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val TIME_LEN = 10
    private const val RANDOM_LEN = 16

    private val random = SecureRandom()
    private val lock = Any()

    private var lastTime = 0L
    private val lastRandom = ByteArray(10)

    fun generate(nowMillis: Long = System.currentTimeMillis()): String = synchronized(lock) {
        if (nowMillis == lastTime) {
            incrementRandom()
        } else {
            lastTime = nowMillis
            random.nextBytes(lastRandom)
        }
        encodeTime(lastTime) + encodeRandom(lastRandom)
    }

    /**
     * Carry-propagating increment over the 80-bit random component. On the
     * astronomically unlikely overflow the whole component is redrawn — the
     * alternative, wrapping to zero, would produce an id that sorts before its
     * predecessor.
     */
    private fun incrementRandom() {
        for (i in lastRandom.indices.reversed()) {
            val v = (lastRandom[i].toInt() and 0xFF) + 1
            lastRandom[i] = (v and 0xFF).toByte()
            if (v <= 0xFF) return
        }
        random.nextBytes(lastRandom)
    }

    /**
     * When the id was minted, or null when it is not a ULID.
     *
     * A journal written by hand carries a ULID, so its id records the moment
     * it was entered; rows a rule or a sync wrote have ids of their own shape
     * and answer null.
     */
    fun timestampOf(id: String): Long? {
        if (id.length != TIME_LEN + RANDOM_LEN) return null
        var time = 0L
        for (c in id.substring(0, TIME_LEN)) {
            val v = ENCODING.indexOf(c)
            if (v < 0) return null
            time = (time shl 5) or v.toLong()
        }
        return time
    }

    private fun encodeTime(time: Long): String {
        val out = CharArray(TIME_LEN)
        var t = time
        for (i in TIME_LEN - 1 downTo 0) {
            out[i] = ENCODING[(t and 0x1F).toInt()]
            t = t shr 5
        }
        return String(out)
    }

    /** 80 bits of randomness as 16 base-32 characters. */
    private fun encodeRandom(bytes: ByteArray): String {
        var bitBuffer = 0L
        var bitCount = 0
        val out = StringBuilder(RANDOM_LEN)
        for (b in bytes) {
            bitBuffer = (bitBuffer shl 8) or (b.toLong() and 0xFF)
            bitCount += 8
            while (bitCount >= 5) {
                val index = ((bitBuffer shr (bitCount - 5)) and 0x1F).toInt()
                out.append(ENCODING[index])
                bitCount -= 5
            }
        }
        return out.toString()
    }

    fun isValid(value: String): Boolean =
        value.length == 26 && value.all { it in ENCODING }
}
