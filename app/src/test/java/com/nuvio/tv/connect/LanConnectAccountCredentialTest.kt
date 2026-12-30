package com.nuvio.tv.connect

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

class LanConnectAccountCredentialTest {
    private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
    private val issuer = keys.generateKeyPair()
    private val controller = keys.generateKeyPair()
    private val now = 1_800_000_000L

    @Test
    fun signedCredentialBindsTheAccountAndControllerKey() {
        val token = credential()
        val verified = LanConnectAccountCredential.verify(token, issuer.public, now)
        assertNotNull(verified)
        assertEquals((controller.public as ECPublicKey).w, verified!!.deviceKey.w)
        assertNull(LanConnectAccountCredential.verify(token, keys.generateKeyPair().public, now))
        assertNull(LanConnectAccountCredential.verify(token, issuer.public, now + 900))
    }

    @Test
    fun proofIsBoundToTheFreshChallenge() {
        val transcript = "roostertv-connect-account-v1".toByteArray() + ByteArray(32) + ByteArray(65)
        val proof = sign(controller.private, transcript)
        assertTrue(LanConnectAccountCredential.verifySignature(controller.public, proof, transcript))
        transcript[30] = 1
        assertFalse(LanConnectAccountCredential.verifySignature(controller.public, proof, transcript))
    }

    private fun credential(): String {
        val key = (controller.public as ECPublicKey).w
        val jwk = JSONObject().put("kty", "EC").put("crv", "P-256")
            .put("x", encode(LanConnectAccountCredential.coordinate(key.affineX)))
            .put("y", encode(LanConnectAccountCredential.coordinate(key.affineY)))
        val claims = JSONObject().put("iss", "https://api.roostertv.app").put("aud", "roostertv-local-device")
            .put("sub", encode(ByteArray(32))).put("iat", now).put("exp", now + 900)
            .put("cnf", JSONObject().put("jwk", jwk))
        val header = JSONObject().put("alg", "ES256").put("typ", "roostertv-device+jwt")
        val input = encode(header.toString().toByteArray()) + "." + encode(claims.toString().toByteArray())
        return input + "." + encode(sign(issuer.private, input.toByteArray()))
    }

    private fun sign(key: PrivateKey, input: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSAinP1363Format").run {
            initSign(key)
            update(input)
            sign()
        }

    private fun encode(bytes: ByteArray) = LanConnectAccountCredential.encode(bytes)
}
