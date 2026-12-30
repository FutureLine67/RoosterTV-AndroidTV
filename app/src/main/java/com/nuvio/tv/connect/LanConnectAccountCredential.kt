package com.nuvio.tv.connect

import kotlin.io.encoding.Base64
import org.json.JSONObject
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec

internal class LanConnectAccountCredential private constructor(
    val subject: String,
    val deviceKey: ECPublicKey,
    val expiresAt: Long
) {
    companion object {
        private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

        fun encode(bytes: ByteArray): String = base64.encode(bytes)

        fun decode(text: String): ByteArray? {
            if (text.isEmpty() || text.any { it !in 'A'..'Z' && it !in 'a'..'z' && it !in '0'..'9' && it != '-' && it != '_' }) return null
            return try {
                base64.decode(text).takeIf { encode(it) == text }
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        fun verify(encoded: String, issuer: PublicKey, now: Long): LanConnectAccountCredential? {
            if (encoded.length > 2048) return null
            val parts = encoded.split('.')
            if (parts.size != 3) return null
            val header = JSONObject((decode(parts[0]) ?: return null).toString(Charsets.UTF_8))
            if (header.optString("alg") != "ES256" || header.optString("typ") != "roostertv-device+jwt") return null
            val signature = decode(parts[2]) ?: return null
            if (!verifySignature(issuer, signature, "${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))) return null

            val claims = JSONObject((decode(parts[1]) ?: return null).toString(Charsets.UTF_8))
            if (claims.optString("iss") != "https://api.roostertv.app" || claims.optString("aud") != "roostertv-local-device") return null
            val subject = claims.getString("sub")
            if (decode(subject)?.size != 32) return null
            val issuedAt = claims.getLong("iat")
            val expiresAt = claims.getLong("exp")
            if (issuedAt !in (now - 900)..(now + 30) || expiresAt <= now || expiresAt > issuedAt + 900) return null

            val jwk = claims.getJSONObject("cnf").getJSONObject("jwk")
            if (jwk.optString("kty") != "EC" || jwk.optString("crv") != "P-256") return null
            val x = decode(jwk.getString("x"))?.takeIf { it.size == 32 } ?: return null
            val y = decode(jwk.getString("y"))?.takeIf { it.size == 32 } ?: return null
            val curve = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
            val point = ECPoint(BigInteger(1, x), BigInteger(1, y))
            val key = KeyFactory.getInstance("EC").generatePublic(
                ECPublicKeySpec(point, curve.getParameterSpec(ECParameterSpec::class.java))
            ) as ECPublicKey
            return LanConnectAccountCredential(subject, key, expiresAt)
        }

        fun verifySignature(key: PublicKey, raw: ByteArray, input: ByteArray): Boolean {
            if (raw.size != 64) return false
            // JWS stores fixed-width unsigned coordinates. Android Signature expects ASN.1 DER.
            val r = BigInteger(1, raw.copyOfRange(0, 32)).toByteArray()
            val s = BigInteger(1, raw.copyOfRange(32, 64)).toByteArray()
            val der = byteArrayOf(0x30, (r.size + s.size + 4).toByte(), 0x02, r.size.toByte()) +
                r + byteArrayOf(0x02, s.size.toByte()) + s
            return Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(input)
                verify(der)
            }
        }

        fun coordinate(value: BigInteger): ByteArray {
            val bytes = value.toByteArray()
            return if (bytes.size >= 32) bytes.takeLast(32).toByteArray() else ByteArray(32 - bytes.size) + bytes
        }
    }
}
