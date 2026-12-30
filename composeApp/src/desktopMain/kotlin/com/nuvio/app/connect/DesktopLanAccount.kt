package com.nuvio.app.connect

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.math.BigInteger
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.X509EncodedKeySpec
import java.time.Duration
import java.util.Base64

internal object DesktopLanAccount {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()
    private val client = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(3)).build()
    private val issuer by lazy {
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decoder.decode(issuerSpki))) as ECPublicKey
    }
    private val params by lazy {
        AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
            .getParameterSpec(ECParameterSpec::class.java)
    }

    data class Credential(val subject: String, val key: ECPublicKey, val expiry: Long)
    data class Identity(val token: String, val credential: Credential, val userId: String) {
        fun isCurrent(): Boolean {
            val auth = AuthRepository.state.value as? AuthState.Authenticated ?: return false
            return !auth.isAnonymous && auth.userId == userId && credential.expiry > now()
        }
    }

    suspend fun issue(key: ECPublicKey): Identity? = withContext(Dispatchers.IO) {
        val auth = AuthRepository.state.value as? AuthState.Authenticated ?: return@withContext null
        val session = SupabaseProvider.client.auth.currentSessionOrNull() ?: return@withContext null
        if (auth.isAnonymous || session.user?.id != auth.userId) return@withContext null
        val payload = buildJsonObject {
            putJsonObject("publicKey") {
                put("kty", "EC")
                put("crv", "P-256")
                put("x", encode(coordinate(key.w.affineX)))
                put("y", encode(coordinate(key.w.affineY)))
            }
        }.toString()
        val request = HttpRequest.newBuilder(URI("https://api.roostertv.app/api/account/device-credential"))
            .timeout(Duration.ofSeconds(4))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer ${session.accessToken}")
            .POST(HttpRequest.BodyPublishers.ofString(payload)).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
        response.body().use { body ->
            if (response.statusCode() != 200 || AuthRepository.state.value != auth) return@withContext null
            val bytes = body.readNBytes(4097)
            if (bytes.size > 4096) return@withContext null
            val token = Json.parseToJsonElement(bytes.decodeToString()).jsonObject.getValue("credential").jsonPrimitive.content
            val verified = verify(token)
            if (verified.key.w != key.w) return@withContext null
            Identity(token, verified, auth.userId)
        }
    }

    fun verify(token: String): Credential = verify(token, issuer)

    internal fun verify(token: String, trustedIssuer: ECPublicKey): Credential {
        require(token.length <= 2048)
        val parts = token.split('.')
        require(parts.size == 3)
        val header = Json.parseToJsonElement(decode(parts[0]).decodeToString()).jsonObject
        require(header["alg"]?.jsonPrimitive?.content == "ES256")
        require(header["typ"]?.jsonPrimitive?.content == "roostertv-device+jwt")
        require(verifySignature(trustedIssuer, decode(parts[2]), "${parts[0]}.${parts[1]}".encodeToByteArray()))
        val claims = Json.parseToJsonElement(decode(parts[1]).decodeToString()).jsonObject
        require(claims["iss"]?.jsonPrimitive?.content == "https://api.roostertv.app")
        require(claims["aud"]?.jsonPrimitive?.content == "roostertv-local-device")
        val subject = claims.getValue("sub").jsonPrimitive.content
        require(decode(subject).size == 32)
        val issued = claims.getValue("iat").jsonPrimitive.long
        val expiry = claims.getValue("exp").jsonPrimitive.long
        val now = now()
        require(issued in (now - 900)..(now + 30) && expiry > now && expiry <= issued + 900)
        val jwk = claims.getValue("cnf").jsonObject.getValue("jwk").jsonObject
        require(jwk["kty"]?.jsonPrimitive?.content == "EC" && jwk["crv"]?.jsonPrimitive?.content == "P-256")
        val x = decode(jwk.getValue("x").jsonPrimitive.content)
        val y = decode(jwk.getValue("y").jsonPrimitive.content)
        require(x.size == 32 && y.size == 32)
        val point = ECPoint(BigInteger(1, x), BigInteger(1, y))
        val key = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, params)) as ECPublicKey
        return Credential(subject, key, expiry)
    }

    fun verifySignature(key: ECPublicKey, proof: ByteArray, transcript: ByteArray): Boolean =
        proof.size == 64 && Signature.getInstance("SHA256withECDSAinP1363Format").run {
            initVerify(key)
            update(transcript)
            verify(proof)
        }

    fun transcript(nonce: ByteArray, receiver: ECPublicKey): ByteArray =
        "roostertv-connect-account-v1".encodeToByteArray() + nonce + byteArrayOf(4) +
            coordinate(receiver.w.affineX) + coordinate(receiver.w.affineY)

    fun encode(bytes: ByteArray): String = encoder.encodeToString(bytes)

    fun decode(text: String): ByteArray = decoder.decode(text).also { require(encode(it) == text) }

    fun now(): Long = System.currentTimeMillis() / 1000

    private fun coordinate(value: BigInteger): ByteArray {
        val bytes = value.toByteArray()
        return if (bytes.size >= 32) bytes.copyOfRange(bytes.size - 32, bytes.size) else ByteArray(32 - bytes.size) + bytes
    }

    private const val issuerSpki = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAELeHAIwrSEi9ysgciMx3iPltJb3GH7fyFuQrHWwSBOHlQTty6AX0l07oniTev_keX3CXe5dZsHOVYQmHNPFyiMg"
}
