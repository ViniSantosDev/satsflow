package br.com.vinisantosdev.satsflow.nostr

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import fr.acinq.secp256k1.Secp256k1
import java.security.MessageDigest
import java.util.Base64
import java.util.HexFormat

internal fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

internal object Nip98 {
    private val json = ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
    private val hex = HexFormat.of()
    private val digest = Regex("[0-9a-f]{64}")
    private val signature = Regex("[0-9a-f]{128}")
    private val fields = setOf("id", "pubkey", "sig", "kind", "created_at", "content", "tags")

    fun verify(header: String, url: String, challenge: String, now: Long, binding: Pair<String, String>? = null): String? {
        if (header.length !in 7..2054 || !header.startsWith("Nostr ")) return null
        return try {
            val bytes = Base64.getDecoder().decode(header.substring(6))
            val event = json.readTree(bytes.decodeToString(throwOnInvalidSequence = true))
            if (!event.isObject || event.fieldNames().asSequence().toSet() != fields) return null
            val key = event["pubkey"].textValue() ?: return null
            val sig = event["sig"].textValue() ?: return null
            if (!digest.matches(key) || !signature.matches(sig)) return null
            if (!event["kind"].isInt || event["kind"].intValue() != 27235 ||
                event["content"].textValue() != "") return null
            val timestamp = event["created_at"]
            if (!timestamp.isIntegralNumber || !timestamp.canConvertToLong() ||
                timestamp.longValue() !in (now - 59)..(now + 59)) return null

            val tags = event["tags"]
            val expected = mutableMapOf("u" to url, "method" to "POST", "challenge" to challenge)
            if (binding != null) expected[binding.first] = binding.second
            if (!tags.isArray || tags.size() != expected.size) return null
            for (tag in tags) {
                if (!tag.isArray || tag.size() != 2 || !tag[0].isTextual || !tag[1].isTextual ||
                    expected.remove(tag[0].textValue()) != tag[1].textValue()) return null
            }

            // NIP-01 commits to the exact tag order chosen by the signer.
            val serialized = json.writeValueAsBytes(listOf(0, key, timestamp.longValue(), 27235, tags, ""))
            val id = sha256(serialized)
            if (event["id"].textValue() != hex.formatHex(id)) return null
            if (Secp256k1.verifySchnorr(hex.parseHex(sig), id, hex.parseHex(key))) key else null
        } catch (_: java.io.IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
