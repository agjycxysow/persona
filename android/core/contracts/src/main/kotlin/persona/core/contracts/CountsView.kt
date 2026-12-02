@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package persona.core.contracts

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import persona.core.contracts.generated.CountsView
import persona.core.contracts.generated.CountsViewCounts
import persona.core.contracts.generated.CountsViewTotals

/** Hub capability and client feature flag for canonical per-manager counts views (docs/protocol/counts.md). */
const val CountsViewFeature = "counts_view"

/**
 * Codec for generated [CountsView] wire payloads: writes required fields even at their zero defaults (matching
 * `CountsWireTest` and `spec/fixtures/counts/view_samples.json`), omits absent optional counts/totals, and ignores
 * future count ids added by newer managers.
 */
val CountsWireJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

// Derived from the generated serializers so validation stays aligned with CountsWire.kt without duplicating wire keys.
private val KnownCountsKeys: List<String> = with(CountsViewCounts.serializer().descriptor) {
    List(elementsCount) { getElementName(it) }
}
private val KnownTotalsKeys: List<String> = with(CountsViewTotals.serializer().descriptor) {
    List(elementsCount) { getElementName(it) }
}

/**
 * Strictly validates and decodes one hub-relayed or persisted [CountsView] before it enters client state.
 * Rejects missing required fields, empty epochs, negative revisions/counts, or non-object payloads rather than
 * accepting kotlinx.serialization defaults.
 */
fun parseCountsView(element: JsonElement?): CountsView? {
    val obj = element as? JsonObject ?: return null
    val epoch = (obj["epoch"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    if (epoch.isEmpty()) return null
    if (parseNonNegativeInt(obj["rev"]) == null) return null
    if (parseNonNegativeLong(obj["as_of"]) == null) return null
    if ((obj["build"] as? JsonPrimitive)?.isString != true) return null
    val countsObj = obj["counts"] as? JsonObject ?: return null
    for (key in KnownCountsKeys) {
        if (key !in countsObj) continue
        val entry = countsObj[key] as? JsonObject ?: return null
        if (parseNonNegativeInt(entry["n"]) == null) return null
        if ("more" in entry && parseNonNegativeInt(entry["more"]) == null) return null
        if ("keys" in entry && entry["keys"] !is JsonArray) return null
        if ("held" in entry && entry["held"] !is JsonArray) return null
    }
    if ("totals" in obj) {
        val totalsObj = obj["totals"] as? JsonObject ?: return null
        for (key in KnownTotalsKeys) {
            if (key in totalsObj && parseNonNegativeInt(totalsObj[key]) == null) return null
        }
    }
    return runCatching { CountsWireJson.decodeFromJsonElement(CountsView.serializer(), obj) }.getOrNull()
}

/** Strict JSON-string overload of [parseCountsView]. */
fun parseCountsView(raw: String): CountsView? =
    runCatching { parseCountsView(CountsWireJson.parseToJsonElement(raw)) }.getOrNull()

private fun parseNonNegativeInt(element: JsonElement?): Int? {
    val primitive = element as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    val raw = primitive.content
    if (raw.isEmpty() || raw.any { it !in '0'..'9' }) return null
    return raw.toIntOrNull()
}

private fun parseNonNegativeLong(element: JsonElement?): Long? {
    val primitive = element as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    val raw = primitive.content
    if (raw.isEmpty() || raw.any { it !in '0'..'9' }) return null
    return raw.toLongOrNull()
}
