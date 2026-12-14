package app.stakehealth.seeker.core

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/** Test-only Ed25519 keypair from a fixed seed (BouncyCastle), playing the wallet. */
class TestKey(seed: ByteArray) {
    private val priv = Ed25519PrivateKeyParameters(seed, 0)
    val publicKey: ByteArray = priv.generatePublicKey().encoded
    val address: String = Base58.encode(publicKey)
    fun sign(msg: ByteArray): ByteArray = Ed25519Signer().run {
        init(true, priv)
        update(msg, 0, msg.size)
        generateSignature()
    }
}

fun hex(s: String): ByteArray = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

class WalletProofTest {
    // RFC 8032 §7.1, TEST 2.
    private val rfcSecret = hex("4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb")
    private val rfcPublic = hex("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c")
    private val rfcMessage = hex("72")
    private val rfcSignature = hex(
        "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da" +
            "085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00",
    )

    @Test fun rfc8032Vector() {
        assertTrue(Ed25519.verify(rfcPublic, rfcMessage, rfcSignature))
        assertEquals(rfcPublic.toList(), TestKey(rfcSecret).publicKey.toList())
        assertEquals(rfcSignature.toList(), TestKey(rfcSecret).sign(rfcMessage).toList())
    }

    @Test fun rejectsTamperingAndBadSizes() {
        assertFalse(Ed25519.verify(rfcPublic, hex("73"), rfcSignature))
        assertFalse(Ed25519.verify(rfcPublic, rfcMessage, rfcSignature.copyOf().also { it[0] = (it[0] + 1).toByte() }))
        assertFalse(Ed25519.verify(rfcPublic.copyOf(31), rfcMessage, rfcSignature))
        assertFalse(Ed25519.verify(rfcPublic, rfcMessage, rfcSignature.copyOf(63)))
    }

    @Test fun messageFormatAndVerification() {
        val key = TestKey(ByteArray(32) { it.toByte() })
        val msg = WalletProof.message(key.address, 1108, "00112233aabbccdd")
        assertEquals("Stake Health: I own ${key.address}. Enable stake alerts. Epoch 1108. Nonce 00112233aabbccdd", msg)
        val sig = key.sign(msg.toByteArray(Charsets.UTF_8))
        assertTrue(WalletProof.verify(key.address, msg, sig))
        // Another key, or another nonce, fails.
        val other = TestKey(ByteArray(32) { 7 })
        assertFalse(WalletProof.verify(other.address, msg, sig))
        assertFalse(WalletProof.verify(key.address, msg.replace("aabbccdd", "aabbccde"), sig))
        assertFalse(WalletProof.verify("not-base58-0OIl", msg, sig))
    }

    @Test fun nonceIsSixteenHexChars() {
        val n = WalletProof.newNonce(SecureRandom())
        assertTrue(n, Regex("[0-9a-f]{16}").matches(n))
        assertTrue(WalletProof.newNonce() != WalletProof.newNonce())
    }

    @Test fun shortSignature() {
        val s = WalletProof.shortSignature(rfcSignature)
        val full = Base58.encode(rfcSignature)
        assertEquals(full.take(8) + "…" + full.takeLast(8), s)
    }
}
