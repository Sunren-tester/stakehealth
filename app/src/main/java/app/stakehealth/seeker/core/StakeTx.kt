package app.stakehealth.seeker.core

import java.io.ByteArrayOutputStream

const val STAKE_PROGRAM = "Stake11111111111111111111111111111111111111"
const val CLOCK_SYSVAR = "SysvarC1ock11111111111111111111111111111111"

/** Base fee per signature (lamports). */
const val LAMPORTS_PER_SIGNATURE = 5_000L

/** Stake program instruction index of `Deactivate` (bincode u32 LE). */
const val STAKE_IX_DEACTIVATE = 5

/** Solana "compact-u16" (short_vec) length prefix. */
object ShortVec {
    fun encode(n: Int): ByteArray {
        require(n in 0..0xFFFF) { "compact-u16 out of range: $n" }
        val out = ByteArrayOutputStream()
        var v = n
        while (true) {
            val b = v and 0x7F
            v = v ushr 7
            if (v == 0) {
                out.write(b)
                break
            }
            out.write(b or 0x80)
        }
        return out.toByteArray()
    }
}

/**
 * Legacy transaction with one Stake program `Deactivate` instruction.
 *
 * Message layout: header [1 required signature, 0 read-only signed, 2 read-only unsigned];
 * account keys (compact-u16 count = 4): wallet (fee payer, stake authority, signer, writable),
 * stake account (writable), Clock sysvar (read-only), Stake program (read-only);
 * recent blockhash (32 bytes); instructions (count 1): program index 3, accounts [1, 2, 0], data `05 00 00 00`.
 */
object DeactivateTx {
    val DATA: ByteArray = byteArrayOf(STAKE_IX_DEACTIVATE.toByte(), 0, 0, 0)

    fun message(wallet: String, stakeAccount: String, recentBlockhash: String): ByteArray {
        val keys = listOf(wallet, stakeAccount, CLOCK_SYSVAR, STAKE_PROGRAM).map(::key32)
        require(keys[0].contentEquals(keys[1]).not()) { "stake account equals wallet" }
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(1, 0, 2))
        out.write(ShortVec.encode(keys.size))
        keys.forEach { out.write(it) }
        out.write(key32(recentBlockhash))
        out.write(ShortVec.encode(1))
        out.write(3)
        out.write(ShortVec.encode(3))
        out.write(byteArrayOf(1, 2, 0))
        out.write(ShortVec.encode(DATA.size))
        out.write(DATA)
        return out.toByteArray()
    }

    /** Wire transaction with an all-zero signature slot (for simulation and for the wallet to sign). */
    fun unsignedTransaction(message: ByteArray): ByteArray =
        ShortVec.encode(1) + ByteArray(64) + message

    /** Network fee of a message: required signatures × [LAMPORTS_PER_SIGNATURE]. */
    fun fee(message: ByteArray): Long = (message[0].toInt() and 0xFF) * LAMPORTS_PER_SIGNATURE

    private fun key32(b58: String): ByteArray {
        val k = Base58.decode(b58)
        require(k.size == 32) { "not a 32-byte key: $b58" }
        return k
    }
}

/** Who may unstake what: gating for the "Unstake (deactivate)" button. */
object UnstakeGate {
    /**
     * True when [connectedWallet] is the stake authority of [account] and the account is delegated and not
     * already deactivating (an activating or active stake can be deactivated).
     */
    fun canDeactivate(account: StakeAccount, connectedWallet: String?): Boolean =
        connectedWallet != null &&
            account.staker == connectedWallet &&
            account.voter != null &&
            account.deactivationEpoch == U64_MAX
}
