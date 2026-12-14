package app.stakehealth.seeker.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountsTest {
    /** Same live account as the Rust test `parses_a_live_delegated_stake_account`. */
    @Test fun parsesTheRustReferenceStakeAccount() {
        val raw = "AgAAAIDVIgAAAAAAwfMbYLAWkfMquFDjllUZsCqYpnYexBaQK5IAmSIn3K/B8xtgsBaR8yq4UOOWVRmwKpimdh7EFpArkgCZIifcrwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAL6/CpGA1znJ97NFVHQfg8zhMZ6yDmZNlLBW16oFyHEKHL1/AAAAAACUAwAAAAAAAP//////////AAAAAAAA0D9tMQRUBgIAAAAAAAA="
        val data = Fixtures.b64(raw)
        val a = parseStake("CZQewDs8", data)!!
        assertEquals(8_371_484uL, a.stakeLamports)
        assertEquals(916uL, a.activationEpoch)
        assertEquals(U64_MAX, a.deactivationEpoch)
        assertNotNull(a.voter)
        assertEquals(a.staker, a.withdrawer)
        assertNull(parseStake("x", data.copyOfRange(0, 10)))
        assertNull(parseStake("x", ByteArray(200))) // Uninitialized
    }

    @Test fun parsesInitializedStake() {
        val data = ByteArray(200).also { it[0] = 1 }
        val a = parseStake("I", data)!!
        assertNull(a.voter)
        assertEquals(0uL, a.stakeLamports)
        assertEquals(U64_MAX, a.deactivationEpoch)
    }

    @Test fun parsesLiveStakeAccountFixtures() {
        val arr = Fixtures.arr("stake_accounts.json")
        assertEquals(3, arr.length())
        val want = mapOf(
            "Ah8tXXrkNin5q1pnhoF4SEUeFjaWfYMjYoKWVaebr8u2" to Triple("CogentC52e7kktFfWHwsqSmr8LiS1yAtfqhHcftCPcBJ", 12_277_022_679uL, 884uL),
            "GdVsBm8DAc26FijpFj6XL64LLZeXUsCYGHsjTtBR3Eeg" to Triple("he1iusunGwqrNtafDtLdhsUQDFvo13z9sUa36PauBtk", 5_983_957_470uL, 991uL),
            "6iVLozfHT8SzfE535DW39FMoKxXVWS8mHePZUCzvejQu" to Triple("49DJjUX3cwFvaZD5rCAwubiz7qdRWDez9xmB381XdHru", 30_324_516_052uL, 544uL),
        )
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val acc = o.getJSONObject("account")
            val data = Fixtures.b64(acc.getJSONArray("data").getString(0))
            assertEquals(200, data.size)
            val a = parseStake(o.getString("pubkey"), data)!!
            val (voter, stake, act) = want.getValue(a.pubkey)
            assertEquals(voter, a.voter)
            assertEquals(stake, a.stakeLamports)
            assertEquals(act, a.activationEpoch)
            assertEquals(U64_MAX, a.deactivationEpoch)
            // Live accounts hold reserve + stake plus extra undelegated lamports (not strictly equal).
            val reserve = stakeRentExemptReserve(data)!!
            assertEquals(2_282_880uL, reserve)
            assertTrue(reserve + a.stakeLamports <= acc.getLong("lamports").toULong())
        }
    }

    @Test fun parsesLiveV4VoteAccount() {
        val v = Fixtures.obj("vote_account_5AC692sp.json").getJSONObject("value")
        val data = Fixtures.b64(v.getJSONArray("data").getString(0))
        val va = parseVoteAccount(data)!!
        assertEquals(3, va.version)
        assertEquals("AS4i8EXUZnPbmNT5ZXmoTEbrXQrbFoReiWwwFB43Ds5z", va.node)
        assertEquals("mAjUnn5gtF4wWkMMRSKpaYntZmdFas9eRVGs8Uxr9uu", va.authorizedWithdrawer)
        // Snapshot taken after the epoch-1108 lowering: inflation commission back to 0.
        assertEquals(0, va.inflationRewardsCommissionBps)
        assertEquals(0, va.commissionPercent)
        assertEquals("5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU", va.inflationRewardsCollector)
        assertEquals(va.node, va.blockRevenueCollector)
        assertEquals(10_000, va.blockRevenueCommissionBps)
    }

    @Test fun parsesLegacyVoteLayoutAndRejectsGarbage() {
        val data = ByteArray(200).also { it[0] = 2; it[68] = 7 }
        val v = parseVoteAccount(data)!!
        assertEquals(700, v.inflationRewardsCommissionBps)
        assertNull(v.blockRevenueCommissionBps)
        assertNull(parseVoteAccount(ByteArray(200)))
        assertNull(parseVoteAccount(ByteArray(10).also { it[0] = 3 }))
    }

    @Test fun solFormatsWithoutFloats() {
        assertEquals("1.500000000", sol(1_500_000_000uL))
        assertEquals("0.000000042", sol(42uL))
        assertEquals("18446744073.709551615", sol(U64_MAX))
    }
}
