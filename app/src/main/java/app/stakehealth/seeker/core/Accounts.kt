package app.stakehealth.seeker.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** `u64::MAX`: the deactivation epoch of a stake that is not deactivating. */
val U64_MAX: ULong = ULong.MAX_VALUE

/** Reward paid for the previous epoch. (The RPC's `commission` field is always null now; see [EpochPayout].) */
data class LastReward(val lamports: ULong)

/** One stake account of the user (Rust `StakeAcct`). */
data class StakeAccount(
    val pubkey: String,
    /** Vote account delegated to; null when only Initialized. */
    val voter: String?,
    val stakeLamports: ULong,
    val activationEpoch: ULong,
    /** [U64_MAX] when not deactivating. */
    val deactivationEpoch: ULong,
    val lastReward: LastReward? = null,
    val staker: String? = null,
    val withdrawer: String? = null,
    /**
     * Epoch in which this account appeared, if that is known. A split keeps the activation epoch of the original
     * account, but earlier rewards were paid to the original.
     */
    val createdEpoch: Long? = null,
) {
    /** False when the account certainly did not exist yet when the rewards of [epoch] were paid out. */
    fun existedIn(epoch: Long): Boolean = createdEpoch == null || createdEpoch <= epoch
}

/** Decoded vote account. Commission is in basis points (V4) or percent × 100 (older versions). */
data class VoteAccount(
    /** On-chain enum tag: 1 = V1_14_11, 2 = V3, 3 = V4. */
    val version: Int,
    val node: String,
    val authorizedWithdrawer: String,
    val inflationRewardsCommissionBps: Int,
    /** V4 only. */
    val inflationRewardsCollector: String? = null,
    /** V4 only. */
    val blockRevenueCollector: String? = null,
    /** V4 only. */
    val blockRevenueCommissionBps: Int? = null,
)

private class Le(private val data: ByteArray) {
    private val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    fun has(o: Int, n: Int) = o >= 0 && o + n <= data.size
    fun u64(o: Int): ULong? = if (has(o, 8)) buf.getLong(o).toULong() else null
    fun u32(o: Int): Long? = if (has(o, 4)) buf.getInt(o).toLong() and 0xFFFF_FFFFL else null
    fun u16(o: Int): Int? = if (has(o, 2)) buf.getShort(o).toInt() and 0xFFFF else null
    fun u8(o: Int): Int? = if (has(o, 1)) data[o].toInt() and 0xFF else null
    fun key(o: Int): String? = if (has(o, 32)) Base58.encode(data.copyOfRange(o, o + 32)) else null
}

/**
 * Decode a raw stake account (`StakeStateV2`, bincode, 200 bytes); port of Rust `parse_stake`.
 *
 * Layout: u32 tag (2 = Stake, 1 = Initialized) · Meta { rent_exempt_reserve u64 @4,
 * staker @12, withdrawer @44, lockup @76..124 } · Delegation { voter @124, stake u64 @156,
 * activation_epoch u64 @164, deactivation_epoch u64 @172, … }.
 * Returns null for other tags (Uninitialized, RewardsPool) or truncated data.
 */
fun parseStake(pubkey: String, data: ByteArray): StakeAccount? {
    val r = Le(data)
    return when (r.u32(0) ?: return null) {
        2L -> StakeAccount(
            pubkey = pubkey,
            voter = r.key(124) ?: return null,
            stakeLamports = r.u64(156) ?: return null,
            activationEpoch = r.u64(164) ?: return null,
            deactivationEpoch = r.u64(172) ?: return null,
            staker = r.key(12),
            withdrawer = r.key(44),
        )
        1L -> StakeAccount(
            pubkey = pubkey,
            voter = null,
            stakeLamports = 0uL,
            activationEpoch = 0uL,
            deactivationEpoch = U64_MAX,
            staker = r.key(12),
            withdrawer = r.key(44),
        )
        else -> null
    }
}

/** Rent-exempt reserve stored in the stake account Meta (u64 @4), or null if truncated/unknown tag. */
fun stakeRentExemptReserve(data: ByteArray): ULong? {
    val r = Le(data)
    val tag = r.u32(0) ?: return null
    return if (tag == 1L || tag == 2L) r.u64(4) else null
}

/**
 * Decode a vote account. Current mainnet layout is V4 (tag 3):
 * node @4, authorized_withdrawer @36, inflation_rewards_collector @68,
 * block_revenue_collector @100, inflation_rewards_commission_bps u16 @132,
 * block_revenue_commission_bps u16 @134.
 * Older layouts (tag 1 V1_14_11, tag 2 V3) are also read: node @4, withdrawer @36,
 * commission u8 percent @68 (returned as bps = percent × 100).
 */
fun parseVoteAccount(data: ByteArray): VoteAccount? {
    val r = Le(data)
    val tag = r.u32(0) ?: return null
    val node = r.key(4) ?: return null
    val withdrawer = r.key(36) ?: return null
    return when (tag) {
        3L -> VoteAccount(
            version = 3,
            node = node,
            authorizedWithdrawer = withdrawer,
            inflationRewardsCommissionBps = r.u16(132) ?: return null,
            inflationRewardsCollector = r.key(68),
            blockRevenueCollector = r.key(100),
            blockRevenueCommissionBps = r.u16(134),
        )
        1L, 2L -> VoteAccount(
            version = tag.toInt(),
            node = node,
            authorizedWithdrawer = withdrawer,
            inflationRewardsCommissionBps = (r.u8(68) ?: return null) * 100,
        )
        else -> null
    }
}

/** Lamports as "12.345678901" SOL, integer formatting only (Rust `sol`). */
fun sol(lamports: ULong): String {
    val frac = (lamports % 1_000_000_000uL).toString().padStart(9, '0')
    return "${lamports / 1_000_000_000uL}.$frac"
}
