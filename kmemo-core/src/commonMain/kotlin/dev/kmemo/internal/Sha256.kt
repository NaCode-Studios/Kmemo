package dev.kmemo.internal

/**
 * SHA-256 of [bytes], in lowercase hexadecimal.
 *
 * Written out here because the standard library has none and nine of this module's targets have no
 * platform digest in common. A shorter non-cryptographic hash would not do: part of what gets hashed is
 * typed by users, and somebody who could construct a second text with the same digest would be served
 * the answer computed for the first.
 */
internal fun sha256Hex(bytes: ByteArray): String {
    val state = INITIAL_STATE.copyOf()
    val schedule = IntArray(ROUNDS)
    val padded = padded(bytes)
    for (block in padded.indices step BLOCK_BYTES) compress(state, schedule, padded, block)
    return buildString(state.size * HEX_PER_WORD) {
        for (word in state) append(word.toUInt().toString(radix = 16).padStart(HEX_PER_WORD, '0'))
    }
}

/** The message, one set bit, zeros, and the length in bits, up to a whole number of blocks. */
private fun padded(bytes: ByteArray): ByteArray {
    val blocks = (bytes.size + 1 + Long.SIZE_BYTES + BLOCK_BYTES - 1) / BLOCK_BYTES
    val out = bytes.copyOf(blocks * BLOCK_BYTES)
    out[bytes.size] = 0x80.toByte()
    val bits = bytes.size.toLong() * Byte.SIZE_BITS
    for (i in 0 until Long.SIZE_BYTES) {
        out[out.size - 1 - i] = (bits ushr (i * Byte.SIZE_BITS)).toByte()
    }
    return out
}

@Suppress("MagicNumber") // The rotations are the algorithm: naming them would hide it.
private fun compress(state: IntArray, w: IntArray, message: ByteArray, offset: Int) {
    for (i in 0 until WORDS_PER_BLOCK) {
        val at = offset + i * Int.SIZE_BYTES
        w[i] = (message[at].toInt() and 0xFF shl 24) or
            (message[at + 1].toInt() and 0xFF shl 16) or
            (message[at + 2].toInt() and 0xFF shl 8) or
            (message[at + 3].toInt() and 0xFF)
    }
    for (i in WORDS_PER_BLOCK until ROUNDS) {
        val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
        val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
        w[i] = w[i - 16] + s0 + w[i - 7] + s1
    }

    var a = state[0]
    var b = state[1]
    var c = state[2]
    var d = state[3]
    var e = state[4]
    var f = state[5]
    var g = state[6]
    var h = state[7]
    for (i in 0 until ROUNDS) {
        val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
        val choice = (e and f) xor (e.inv() and g)
        val t1 = h + s1 + choice + ROUND_CONSTANTS[i] + w[i]
        val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
        val majority = (a and b) xor (a and c) xor (b and c)
        h = g
        g = f
        f = e
        e = d + t1
        d = c
        c = b
        b = a
        a = t1 + s0 + majority
    }
    state[0] += a
    state[1] += b
    state[2] += c
    state[3] += d
    state[4] += e
    state[5] += f
    state[6] += g
    state[7] += h
}

private const val BLOCK_BYTES = 64
private const val WORDS_PER_BLOCK = 16
private const val ROUNDS = 64
private const val HEX_PER_WORD = 8

private val INITIAL_STATE = intArrayOf(
    0x6a09e667, 0xbb67ae85.toInt(), 0x3c6ef372, 0xa54ff53a.toInt(),
    0x510e527f, 0x9b05688c.toInt(), 0x1f83d9ab, 0x5be0cd19,
)

private val ROUND_CONSTANTS = intArrayOf(
    0x428a2f98, 0x71374491, 0xb5c0fbcf.toInt(), 0xe9b5dba5.toInt(),
    0x3956c25b, 0x59f111f1, 0x923f82a4.toInt(), 0xab1c5ed5.toInt(),
    0xd807aa98.toInt(), 0x12835b01, 0x243185be, 0x550c7dc3,
    0x72be5d74, 0x80deb1fe.toInt(), 0x9bdc06a7.toInt(), 0xc19bf174.toInt(),
    0xe49b69c1.toInt(), 0xefbe4786.toInt(), 0x0fc19dc6, 0x240ca1cc,
    0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152.toInt(), 0xa831c66d.toInt(), 0xb00327c8.toInt(), 0xbf597fc7.toInt(),
    0xc6e00bf3.toInt(), 0xd5a79147.toInt(), 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
    0x650a7354, 0x766a0abb, 0x81c2c92e.toInt(), 0x92722c85.toInt(),
    0xa2bfe8a1.toInt(), 0xa81a664b.toInt(), 0xc24b8b70.toInt(), 0xc76c51a3.toInt(),
    0xd192e819.toInt(), 0xd6990624.toInt(), 0xf40e3585.toInt(), 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5,
    0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814.toInt(), 0x8cc70208.toInt(),
    0x90befffa.toInt(), 0xa4506ceb.toInt(), 0xbef9a3f7.toInt(), 0xc67178f2.toInt(),
)
