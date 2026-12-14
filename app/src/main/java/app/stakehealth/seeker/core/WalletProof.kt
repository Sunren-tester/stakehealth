package app.stakehealth.seeker.core

import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.SecureRandom

/** Ed25519 signature verification (BouncyCastle lightweight API; no JCA provider is registered). */
object Ed25519 {
    /** True when [signature] (64 bytes) is a valid Ed25519 signature of [message] by [publicKey] (32 bytes). */
    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        return try {
            val signer = Ed25519Signer()
            signer.init(false, Ed25519PublicKeyParameters(publicKey, 0))
            signer.update(message, 0, message.size)
            signer.verifySignature(signature)
        } catch (e: IllegalArgumentException) {
            false
        }
    }
}

/**
 * "Verify wallet": the user signs a human-readable message with MWA `signMessagesDetached`; the app checks
 * the Ed25519 signature against the wallet's public key on the device. The message authorizes nothing on
 * chain; it only proves the connected wallet holds the key.
 */
object WalletProof {
    fun message(pubkey: String, epoch: Long, nonce: String): String =
        "Stake Health: I own $pubkey. Enable stake alerts. Epoch $epoch. Nonce $nonce"

    /** 16 random hex characters (64 bits). */
    fun newNonce(random: SecureRandom = SecureRandom()): String =
        ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    /** Verifies [signature] over the UTF-8 bytes of [message] for the Base58 [pubkey]. */
    fun verify(pubkey: String, message: String, signature: ByteArray): Boolean {
        val key = Base58.decodeOrNull(pubkey) ?: return false
        return Ed25519.verify(key, message.toByteArray(Charsets.UTF_8), signature)
    }

    /** "3xYz…abcd" form of a Base58 signature. */
    fun shortSignature(signature: ByteArray): String = Base58.encode(signature).let { if (it.length <= 16) it else it.take(8) + "…" + it.takeLast(8) }
}
