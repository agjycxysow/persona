package persona.core.contracts

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import persona.core.contracts.generated.TodoSummary

/** Hub/manager capability gating Conversation Topics routes and WebSocket invalidations. */
const val CONVERSATION_TOPICS_FEATURE = "conversation_topics"

/** Whether the connected default manager can persist and serve Conversation Topics boards. */
@Serializable(with = ConversationTopicsCapabilitySerializer::class)
sealed interface ConversationTopicsCapability {
    val raw: String

    data object Available : ConversationTopicsCapability { override val raw: String = "available" }
    data object Unavailable : ConversationTopicsCapability { override val raw: String = "unavailable" }
    data class Unknown(override val raw: String) : ConversationTopicsCapability

    companion object {
        fun of(raw: String): ConversationTopicsCapability = when (raw) {
            "available" -> Available
            "unavailable" -> Unavailable
            else -> Unknown(raw)
        }
    }
}

object ConversationTopicsCapabilitySerializer : KSerializer<ConversationTopicsCapability> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("persona.core.contracts.ConversationTopicsCapability", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): ConversationTopicsCapability =
        ConversationTopicsCapability.of(decoder.decodeString())

    override fun serialize(encoder: Encoder, value: ConversationTopicsCapability) =
        encoder.encodeString(value.raw)
}

/** Owner-visible discussion lifecycle of one conversation topic. */
@Serializable(with = ConversationTopicStatusSerializer::class)
sealed interface ConversationTopicStatus {
    val raw: String

    data object NeedsAction : ConversationTopicStatus { override val raw: String = "needs_action" }
    data object HandedOff : ConversationTopicStatus { override val raw: String = "handed_off" }
    data object Resolved : ConversationTopicStatus { override val raw: String = "resolved" }
    data class Unknown(override val raw: String) : ConversationTopicStatus

    companion object {
        fun of(raw: String): ConversationTopicStatus = when (raw) {
            "needs_action" -> NeedsAction
            "handed_off" -> HandedOff
            "resolved" -> Resolved
            else -> Unknown(raw)
        }
    }
}

object ConversationTopicStatusSerializer : KSerializer<ConversationTopicStatus> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("persona.core.contracts.ConversationTopicStatus", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): ConversationTopicStatus =
        ConversationTopicStatus.of(decoder.decodeString())

    override fun serialize(encoder: Encoder, value: ConversationTopicStatus) =
        encoder.encodeString(value.raw)
}

/** Honest coverage freshness of a conversation topic board. Never implies archive safety. */
@Serializable(with = ConversationTopicFreshnessSerializer::class)
sealed interface ConversationTopicFreshness {
    val raw: String

    data object Fresh : ConversationTopicFreshness { override val raw: String = "fresh" }
    data object Stale : ConversationTopicFreshness { override val raw: String = "stale" }
    data object Incomplete : ConversationTopicFreshness { override val raw: String = "incomplete" }
    data object Error : ConversationTopicFreshness { override val raw: String = "error" }
    data object Unavailable : ConversationTopicFreshness { override val raw: String = "unavailable" }
    data object Unknown : ConversationTopicFreshness { override val raw: String = "unknown" }
    data class Other(override val raw: String) : ConversationTopicFreshness

    companion object {
        fun of(raw: String): ConversationTopicFreshness = when (raw) {
            "fresh" -> Fresh
            "stale" -> Stale
            "incomplete" -> Incomplete
            "error" -> Error
            "unavailable" -> Unavailable
            "unknown" -> Unknown
            else -> Other(raw)
        }
    }
}

object ConversationTopicFreshnessSerializer : KSerializer<ConversationTopicFreshness> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("persona.core.contracts.ConversationTopicFreshness", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): ConversationTopicFreshness =
        ConversationTopicFreshness.of(decoder.decodeString())

    override fun serialize(encoder: Encoder, value: ConversationTopicFreshness) =
        encoder.encodeString(value.raw)
}

/** Whether a topic's source message can be jumped to in the conversation transcript. */
@Serializable(with = ConversationTopicSourceStateSerializer::class)
sealed interface ConversationTopicSourceState {
    val raw: String

    data object Available : ConversationTopicSourceState { override val raw: String = "available" }
    data object Missing : ConversationTopicSourceState { override val raw: String = "missing" }
    data object Unknown : ConversationTopicSourceState { override val raw: String = "unknown" }
    data class Other(override val raw: String) : ConversationTopicSourceState

    companion object {
        fun of(raw: String): ConversationTopicSourceState = when (raw) {
            "available" -> Available
            "missing" -> Missing
            "unknown" -> Unknown
            else -> Other(raw)
        }
    }
}

object ConversationTopicSourceStateSerializer : KSerializer<ConversationTopicSourceState> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("persona.core.contracts.ConversationTopicSourceState", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): ConversationTopicSourceState =
        ConversationTopicSourceState.of(decoder.decodeString())

    override fun serialize(encoder: Encoder, value: ConversationTopicSourceState) =
        encoder.encodeString(value.raw)
}

/** Whether a linked to-do's canonical projection is available. */
@Serializable(with = ConversationTopicTodoStateSerializer::class)
sealed interface ConversationTopicTodoState {
    val raw: String

    data object Available : ConversationTopicTodoState { override val raw: String = "available" }
    data object Missing : ConversationTopicTodoState { override val raw: String = "missing" }
    data object Unavailable : ConversationTopicTodoState { override val raw: String = "unavailable" }
    data class Unknown(override val raw: String) : ConversationTopicTodoState

    companion object {
        fun of(raw: String): ConversationTopicTodoState = when (raw) {
            "available" -> Available
            "missing" -> Missing
            "unavailable" -> Unavailable
            else -> Unknown(raw)
        }
    }
}

object ConversationTopicTodoStateSerializer : KSerializer<ConversationTopicTodoState> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("persona.core.contracts.ConversationTopicTodoState", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): ConversationTopicTodoState =
        ConversationTopicTodoState.of(decoder.decodeString())

    override fun serialize(encoder: Encoder, value: ConversationTopicTodoState) =
        encoder.encodeString(value.raw)
}

/** Localized display labels supplied by the manager; state tokens remain stable. */
@Serializable
data class ConversationTopicLabels(
    @SerialName("needs_action") val needsAction: String = "",
    @SerialName("handed_off") val handedOff: String = "",
    val resolved: String = "",
    val fresh: String = "",
    val stale: String = "",
    val incomplete: String = "",
    val error: String = "",
    val unknown: String = "",
    val unavailable: String = "",
    @SerialName("pending_delivery") val pendingDelivery: String = "",
)

/** Authoritative counts of live, non-deleted topics computed by the manager. */
@Serializable
data class ConversationTopicCounts(
    @SerialName("needs_action") val needsAction: Int = 0,
    @SerialName("handed_off") val handedOff: Int = 0,
    val resolved: Int = 0,
    val total: Int = 0,
)

/** Canonical linked to-do projection carried alongside a topic without altering discussion state. */
@Serializable
data class ConversationTopicTodoProjection(
    val state: ConversationTopicTodoState = ConversationTopicTodoState.Unavailable,
    val summary: TodoSummary? = null,
)

/** One live topic on a logical conversation's review board. */
@Serializable
data class ConversationTopic(
    val id: String = "",
    val title: String = "",
    val status: ConversationTopicStatus = ConversationTopicStatus.Unknown(""),
    val resolution: String = "",
    @SerialName("todo_id") val todoId: String = "",
    @SerialName("target_conversation_id") val targetConversationId: String = "",
    @SerialName("source_item_id") val sourceItemId: String = "",
    @SerialName("source_path") val sourcePath: String = "",
    @SerialName("source_state") val sourceState: ConversationTopicSourceState = ConversationTopicSourceState.Unknown,
    @SerialName("user_override") val userOverride: Boolean = false,
    val todo: ConversationTopicTodoProjection? = null,
    @SerialName("updated_at") val updatedAt: String = "",
)

/** Authoritative review board for one public logical conversation. */
@Serializable
data class ConversationTopicBoard(
    @SerialName("logical_conversation_id") val logicalConversationId: String = "",
    val goal: String = "",
    val version: Long = 0,
    @SerialName("covered_through_item_id") val coveredThroughItemId: String = "",
    val freshness: ConversationTopicFreshness = ConversationTopicFreshness.Unknown,
    @SerialName("last_error") val lastError: String = "",
    val persistent: Boolean = false,
    @SerialName("updated_at") val updatedAt: String = "",
    val counts: ConversationTopicCounts = ConversationTopicCounts(),
    val topics: List<ConversationTopic> = emptyList(),
)

/** Response for GET / POST items / PATCH items on Conversation Topics. */
@Serializable
data class ConversationTopicsRead(
    val capability: ConversationTopicsCapability = ConversationTopicsCapability.Unavailable,
    val board: ConversationTopicBoard? = null,
    val labels: ConversationTopicLabels = ConversationTopicLabels(),
)

/** Input for POST /api/v1/assistant/conversations/{id}/topics/items (owner manual addition). */
data class ConversationTopicAddInput(
    val expectedVersion: Long,
    val title: String,
    val status: ConversationTopicStatus = ConversationTopicStatus.NeedsAction,
    val resolution: String? = null,
)

/** Input for PATCH /api/v1/assistant/conversations/{id}/topics/items/{item_id} (owner correction). */
data class ConversationTopicPatchInput(
    val expectedVersion: Long,
    val title: String? = null,
    val status: ConversationTopicStatus? = null,
    val resolution: String? = null,
    val deleted: Boolean? = null,
)
