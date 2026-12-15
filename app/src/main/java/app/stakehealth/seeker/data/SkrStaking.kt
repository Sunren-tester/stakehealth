package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.Base58
import java.math.BigDecimal
import java.math.BigInteger

/** Solana Mobile's SKR staking program (stake SKR to a Guardian). */
const val SKR_STAKING_PROGRAM_ID = "SKRskrmtL83pcL4YqLWt6iPefDqwXQWHSw9S9vz94BZ"

/**
 * Raw layouts of the SKR staking program's accounts, as observed on mainnet (Dec 2026; there is no published IDL
 * we rely on):
 * - user stake (169 bytes): discriminator, bump @8, config @9, owner @41, guardian @73, shares u128 @105;
 * - config: share price u128 @137, scaled by 1e9 (SKR per share).
 * Staked SKR = shares × share price / 1e9, in SKR base units (6 decimals).
 */
object SkrStaking {
    const val USER_STAKE_SIZE = 169
    const val OWNER_OFFSET = 41
    private const val CONFIG_OFFSET = 9
    private const val SHARES_OFFSET = 105
    private const val SHARE_PRICE_OFFSET = 137
    private const val SKR_DECIMALS = 6
    private const val PRICE_SCALE_DECIMALS = 9

    data class UserStake(val config: String, val shares: BigInteger)

    fun parseUserStake(d: ByteArray): UserStake? {
        if (d.size != USER_STAKE_SIZE) return null
        return UserStake(Base58.encode(d.copyOfRange(CONFIG_OFFSET, CONFIG_OFFSET + 32)), u128(d, SHARES_OFFSET))
    }

    /** Share price (SKR per share × 1e9) from the config account; null if the account is too short or zero. */
    fun parseSharePrice(d: ByteArray): BigInteger? =
        if (d.size < SHARE_PRICE_OFFSET + 16) null else u128(d, SHARE_PRICE_OFFSET).takeIf { it.signum() > 0 }

    fun stakedSkr(shares: BigInteger, sharePrice: BigInteger): BigDecimal =
        BigDecimal(shares.multiply(sharePrice)).movePointLeft(PRICE_SCALE_DECIMALS + SKR_DECIMALS)

    private fun u128(d: ByteArray, off: Int): BigInteger = BigInteger(1, d.copyOfRange(off, off + 16).reversedArray())
}
