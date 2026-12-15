package com.nexo.app.network

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.cloudburstmc.protocol.bedrock.util.EncryptionUtils
import java.security.KeyPair
import java.security.Signature
import java.security.interfaces.ECPublicKey
import javax.crypto.SecretKey

/**
 * Shared Bedrock handshake JWT / ECDH helpers used by both [RakNetBedrockTransport] and
 * [NetherNetBedrockTransport] so the JWT/ECDH key & salt parsing logic lives in one place.
 *
 * All [EncryptionUtils] calls (createKeyPair, parseKey, getSecretKey, generateRandomToken)
 * must be invoked off the Android main thread — the transports call them from coroutines
 * on [Dispatchers.IO].
 */
object BedrockJwtHelpers {

    /** Build a minimal offline self-signed JWT for the login payload, signed with ES384. */
    fun buildSelfSignedJwt(keyPair: KeyPair, worldNonce: String? = null): String {
        val salt = EncryptionUtils.generateRandomToken()
        val publicKeyBytes = (keyPair.public as ECPublicKey).encoded

        val headerObj = JsonObject()
        headerObj.addProperty("alg", "ES384")
        headerObj.addProperty("typ", "JWT")
        headerObj.addProperty("x5u", base64Encode(publicKeyBytes))
        val header = base64Url(headerObj.toString().toByteArray(Charsets.UTF_8))

        val payloadObj = JsonObject()
        payloadObj.addProperty("sub", java.util.UUID.randomUUID().toString())
        payloadObj.addProperty("iss", "Nexo")
        payloadObj.addProperty("salt", base64Encode(salt))
        worldNonce?.takeIf { it.isNotBlank() }?.let { payloadObj.addProperty("worldNonce", it) }
        val payload = base64Url(payloadObj.toString().toByteArray(Charsets.UTF_8))

        val signingInput = "$header.$payload"
        val signature = Signature.getInstance("SHA384withECDSA")
        signature.initSign(keyPair.private)
        signature.update(signingInput.toByteArray(Charsets.UTF_8))
        val sigBytes = signature.sign()

        return "$signingInput.${base64Url(sigBytes)}"
    }

    fun base64Url(data: ByteArray): String =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(data)

    fun base64Encode(data: ByteArray): String =
        java.util.Base64.getEncoder().encodeToString(data)

    /** Extracts the remote EC public key from the `x5u` header field of a Bedrock handshake JWT. */
    fun parseRemotePublicKey(jwt: String): ECPublicKey {
        val parts = jwt.split(".")
        if (parts.size < 2) {
            throw IllegalArgumentException("Handshake JWT has no header segment")
        }
        val headerJson = String(base64UrlDecode(parts[0]), Charsets.UTF_8)
        val header = JsonParser.parseString(headerJson).asJsonObject
        val x5u = header.get("x5u")?.asString
            ?: throw IllegalArgumentException("Handshake JWT header missing x5u field")
        return EncryptionUtils.parseKey(x5u)
    }

    /** Extracts the `salt` from the payload of a Bedrock handshake JWT and base64-decodes it. */
    fun parseSaltFromJwt(jwt: String): ByteArray {
        val parts = jwt.split(".")
        if (parts.size < 2) {
            throw IllegalArgumentException("Handshake JWT has no payload segment")
        }
        val payloadJson = String(base64UrlDecode(parts[1]), Charsets.UTF_8)
        val payload = JsonParser.parseString(payloadJson).asJsonObject
        val saltB64 = payload.get("salt")?.asString
            ?: throw IllegalArgumentException("Handshake JWT payload missing salt field")
        return java.util.Base64.getDecoder().decode(saltB64)
    }

    /** Base64URL-decodes a JWT segment (padding is added if needed). */
    fun base64UrlDecode(s: String): ByteArray {
        var t = s.replace('-', '+').replace('_', '/')
        return when (t.length % 4) {
            2 -> java.util.Base64.getDecoder().decode(t + "==")
            3 -> java.util.Base64.getDecoder().decode(t + "=")
            else -> java.util.Base64.getDecoder().decode(t)
        }
    }
}
