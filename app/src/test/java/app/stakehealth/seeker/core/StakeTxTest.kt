package app.stakehealth.seeker.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StakeTxTest {
    @Test fun compactU16() {
        val cases = mapOf(
            0 to "00", 1 to "01", 127 to "7f", 128 to "8001", 255 to "ff01",
            16383 to "ff7f", 16384 to "808001", 65535 to "ffff03",
        )
        cases.forEach { (n, h) -> assertArrayEquals("n=$n", hex(h), ShortVec.encode(n)) }
    }

    @Test fun wellKnownKeysDecodeToTheirBytes() {
        // Bytes of the Clock sysvar and Stake program ids (as in solana-program's `declare_id!`).
        assertEquals("06a7d51718c774c928566398691d5eb68b5eb8a39b4b6d5c73555b2100000000", Base58.decode(CLOCK_SYSVAR).toHex())
        assertEquals("06a1d8179137542a983437bdfe2a7ab2557f535c8a78722b68a49dc000000000", Base58.decode(STAKE_PROGRAM).toHex())
    }

    /** Hand-assembled expected bytes for a fixed wallet / stake account / blockhash. */
    @Test fun deactivateMessageMatchesHandBuiltVector() {
        val wallet = ByteArray(32) { 0x11 }
        val stake = ByteArray(32) { 0x22 }
        val blockhash = ByteArray(32) { 0x33 }
        val msg = DeactivateTx.message(Base58.encode(wallet), Base58.encode(stake), Base58.encode(blockhash))

        val expected = hex("010002") + // header: 1 required sig, 0 read-only signed, 2 read-only unsigned
            hex("04") + // 4 account keys
            wallet + stake +
            hex("06a7d51718c774c928566398691d5eb68b5eb8a39b4b6d5c73555b2100000000") + // Clock sysvar
            hex("06a1d8179137542a983437bdfe2a7ab2557f535c8a78722b68a49dc000000000") + // Stake program
            blockhash +
            hex("01") + // 1 instruction
            hex("03") + // program id index -> Stake program
            hex("03") + hex("010200") + // accounts: stake (w), clock (r), wallet (signer)
            hex("04") + hex("05000000") // data: u32 LE 5 = Deactivate
        assertEquals(expected.toHex(), msg.toHex())
        assertEquals(175, msg.size)

        val tx = DeactivateTx.unsignedTransaction(msg)
        assertEquals(1 + 64 + 175, tx.size)
        assertEquals(1, tx[0].toInt())
        assertTrue(tx.copyOfRange(1, 65).all { it == 0.toByte() })
        assertArrayEquals(msg, tx.copyOfRange(65, tx.size))
        assertEquals(5_000L, DeactivateTx.fee(msg))
    }

    @Test fun realAddresses() {
        val msg = DeactivateTx.message(
            "DFqMwGUvGdeAhDdXFntvWKAk7eaupDrKdXimNUeCNryG",
            "CogentC52e7kktFfWHwsqSmr8LiS1yAtfqhHcftCPcBJ",
            "11111111111111111111111111111111",
        )
        assertArrayEquals(Base58.decode("DFqMwGUvGdeAhDdXFntvWKAk7eaupDrKdXimNUeCNryG"), msg.copyOfRange(4, 36))
        assertArrayEquals(ByteArray(32), msg.copyOfRange(4 + 128, 4 + 160))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsShortKeys() {
        DeactivateTx.message("1111", "CogentC52e7kktFfWHwsqSmr8LiS1yAtfqhHcftCPcBJ", "11111111111111111111111111111111")
    }

    @Test fun gateRequiresStakerAndActiveDelegation() {
        val me = "DFqMwGUvGdeAhDdXFntvWKAk7eaupDrKdXimNUeCNryG"
        val other = "CogentC52e7kktFfWHwsqSmr8LiS1yAtfqhHcftCPcBJ"
        val active = StakeAccount("S", "V", 1uL, 1uL, U64_MAX, staker = me, withdrawer = other)
        assertTrue(UnstakeGate.canDeactivate(active, me))
        assertFalse("not connected", UnstakeGate.canDeactivate(active, null))
        assertFalse("withdrawer only", UnstakeGate.canDeactivate(active, other))
        assertFalse("already deactivating", UnstakeGate.canDeactivate(active.copy(deactivationEpoch = 1100uL), me))
        assertFalse("not delegated", UnstakeGate.canDeactivate(active.copy(voter = null), me))
        assertFalse("staker unknown", UnstakeGate.canDeactivate(active.copy(staker = null), me))
    }
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
