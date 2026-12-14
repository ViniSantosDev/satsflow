package br.com.vinisantosdev.satsflow.nostr

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import fr.acinq.secp256k1.Secp256k1
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.security.SecureRandom
import java.util.Base64
import java.util.HexFormat

private val mapper = ObjectMapper()
private val hex = HexFormat.of()
private const val URL = "https://example.org/api/v1/auth/nostr/verify"
private const val NOW = 1800000000L
private val NONCE = "a".repeat(64)
private fun header(raw: String) = "Nostr " + Base64.getEncoder().encodeToString(raw.toByteArray())

internal fun proof(
    url: String,
    challenge: String,
    timestamp: Long,
    kind: Int = 27235,
    method: String = "POST",
    content: String = "",
    extra: List<List<String>> = emptyList(),
    secret: ByteArray = ByteArray(32).also(SecureRandom()::nextBytes)
): String {
    val key = hex.formatHex(Secp256k1.pubkeyCreate(secret).copyOfRange(1, 33))
    val tags = listOf(listOf("u", url), listOf("method", method), listOf("challenge", challenge)) + extra
    val id = sha256(mapper.writeValueAsBytes(listOf(0, key, timestamp, kind, tags, content)))
    val sig = Secp256k1.signSchnorr(id, secret, null)
    return header(mapper.writeValueAsString(mapOf(
        "pubkey" to key, "created_at" to timestamp, "kind" to kind, "content" to content,
        "tags" to tags, "id" to hex.formatHex(id), "sig" to hex.formatHex(sig)
    )))
}

class Nip98Test {
    // Signed independently with @noble/curves 2.5.0. No private key in the fixture.
    private val raw = javaClass.getResource("/nostr/noble-event.json")!!.readText().trim()

    @Test
    fun acceptsIndependentSignatureAndTagOrderOnlyWithinWindow() {
        val key = mapper.readTree(raw)["pubkey"].textValue()
        for (offset in listOf(-59, 0, 59)) {
            assertEquals(key, Nip98.verify(header(raw), URL, NONCE, NOW + offset))
        }
        for (offset in listOf(-60, 60)) {
            assertNull(Nip98.verify(header(raw), URL, NONCE, NOW + offset))
        }
    }

    @Test
    fun rejectsSignedEventsForDifferentRequestsAndAmbiguousTags() {
        listOf(
            proof("$URL?extra", NONCE, NOW), proof(URL, "b".repeat(64), NOW),
            proof(URL, NONCE, NOW, kind = 1), proof(URL, NONCE, NOW, method = "GET"),
            proof(URL, NONCE, NOW, content = "unexpected"),
            proof(URL, NONCE, NOW, extra = listOf(listOf("u", URL)))
        ).forEach { assertNull(Nip98.verify(it, URL, NONCE, NOW)) }
    }

    @Test
    fun rejectsInvalidEncodingsDuplicateFieldsAndTampering() {
        val event = mapper.readTree(raw) as ObjectNode
        listOf(
            "Nostr %%%", "Nostr " + "A".repeat(2049), header("null"), header("$raw {}"),
            header(raw.replaceFirst("{", "{\"kind\":27235,")),
            header(event.deepCopy().put("sig", "0".repeat(128)).toString()),
            header(event.deepCopy().put("id", "0".repeat(64)).toString()),
            header(event.deepCopy().put("created_at", NOW.toDouble()).toString())
        ).forEach { assertNull(Nip98.verify(it, URL, NONCE, NOW)) }
    }
}
