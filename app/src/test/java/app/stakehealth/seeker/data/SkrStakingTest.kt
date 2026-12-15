package app.stakehealth.seeker.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.util.Base64

/** Mainnet accounts of the SKR staking program (a user stake, owner bytes replaced, and its config), Dec 2026. */
object SkrFixtures {
    const val USER_STAKE_PUBKEY = "UserStake1111111111111111111111111111111111"
    const val CONFIG_PUBKEY = "4HQy82s9CHTv1GsYKnANHMiHfhcqesYkK6sB3RDSYyqw"
    const val USER_STAKE_B64 = "ZjWjawmKV5n9MMd0OFYtRe9beSkvYc8PNRQ1nYzgszbll2atCImxvN4HBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHB7gCUtGNtSuONRWJvQL7jRyzJlcF9a4LANKbp5jhwl3hTh7fkwEAAAAAAAAAAAAAAFGVkz0AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=="
    const val CONFIG_B64 = "7pcrAwuXP7D/99/RmBWIoUKnBCJppz3tD3Kiqm19wGlNrfxqo58KnyMGfFo+Bf5BRxKnour+Qr52ELzZDL9XFid1g3PLitDYpHK7t3HxKVTi9/Qhl74s+E4dlydE1728RBtKSZ5/fy2TQEIPAAAAAAAAowIAAAAAAIsPdFU7og8AAAAAAAAAAACBT59GAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABUG/3hJqsSAA=="

    fun account(b64: String) = JSONObject().put("data", JSONArray().put(b64).put("base64")).put("owner", SKR_STAKING_PROGRAM_ID).put("lamports", 1)
}

class SkrStakingTest {
    private fun bytes(b64: String) = Base64.getDecoder().decode(b64)

    @Test fun parsesRealUserStakeAndConfig() {
        val stake = SkrStaking.parseUserStake(bytes(SkrFixtures.USER_STAKE_B64))!!
        assertEquals(SkrFixtures.CONFIG_PUBKEY, stake.config)
        assertEquals(6775840334L.toBigInteger(), stake.shares)
        val price = SkrStaking.parseSharePrice(bytes(SkrFixtures.CONFIG_B64))!!
        assertEquals(1184845697L.toBigInteger(), price)
        val skr = SkrStaking.stakedSkr(stake.shares, price)
        assertEquals(0, BigDecimal("8028.325263").compareTo(skr.setScale(6, java.math.RoundingMode.DOWN)))
    }

    @Test fun rejectsWrongSizes() {
        assertNull(SkrStaking.parseUserStake(ByteArray(200)))
        assertNull(SkrStaking.parseSharePrice(ByteArray(100)))
    }
}
