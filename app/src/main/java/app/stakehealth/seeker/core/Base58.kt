package app.stakehealth.seeker.core

import java.math.BigInteger

/** Bitcoin-alphabet Base58, as used for Solana public keys and signatures. */
object Base58 {
    private const val ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    private val INDEX = IntArray(128) { -1 }.also { idx ->
        ALPHABET.forEachIndexed { i, c -> idx[c.code] = i }
    }
    private val BASE = BigInteger.valueOf(58)

    fun encode(bytes: ByteArray): String {
        val zeros = bytes.takeWhile { it == 0.toByte() }.size
        var n = BigInteger(1, bytes)
        val sb = StringBuilder()
        while (n.signum() > 0) {
            val qr = n.divideAndRemainder(BASE)
            sb.append(ALPHABET[qr[1].toInt()])
            n = qr[0]
        }
        repeat(zeros) { sb.append('1') }
        return sb.reverse().toString()
    }

    /** Decodes [s]; throws [IllegalArgumentException] on a character outside the alphabet. */
    fun decode(s: String): ByteArray {
        var n = BigInteger.ZERO
        for (c in s) {
            val d = if (c.code < 128) INDEX[c.code] else -1
            require(d >= 0) { "invalid base58 character '$c'" }
            n = n.multiply(BASE).add(BigInteger.valueOf(d.toLong()))
        }
        val zeros = s.takeWhile { it == '1' }.length
        val body = if (n.signum() == 0) ByteArray(0) else n.toByteArray().let {
            // Drop BigInteger's sign byte.
            if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it
        }
        return ByteArray(zeros) + body
    }

    fun decodeOrNull(s: String): ByteArray? = runCatching { decode(s) }.getOrNull()
}
