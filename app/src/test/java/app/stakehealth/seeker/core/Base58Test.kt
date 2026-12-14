package app.stakehealth.seeker.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Base58Test {
    @Test fun knownVectors() {
        assertEquals("", Base58.encode(ByteArray(0)))
        assertEquals("1", Base58.encode(byteArrayOf(0)))
        assertEquals("11", Base58.encode(byteArrayOf(0, 0)))
        assertEquals("2g", Base58.encode(byteArrayOf(0x61)))
        assertEquals("StV1DL6CwTryKyV", Base58.encode("hello world".toByteArray()))
        assertEquals("11111111111111111111111111111111", Base58.encode(ByteArray(32)))
    }

    @Test fun roundTripsSolanaKeys() {
        for (k in listOf(
            VOTE_PROGRAM_ID,
            "Stake11111111111111111111111111111111111111",
            "mAjUnn5gtF4wWkMMRSKpaYntZmdFas9eRVGs8Uxr9uu",
            "5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU",
        )) {
            val b = Base58.decode(k)
            assertEquals(32, b.size)
            assertEquals(k, Base58.encode(b))
        }
        val raw = ByteArray(64) { (it * 7 - 3).toByte() }.also { it[0] = 0 }
        assertArrayEquals(raw, Base58.decode(Base58.encode(raw)))
    }

    @Test fun rejectsInvalidCharacters() {
        assertNull(Base58.decodeOrNull("0OIl"))
        assertNull(Base58.decodeOrNull("abc!"))
    }
}
