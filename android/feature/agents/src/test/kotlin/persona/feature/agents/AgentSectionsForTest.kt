package persona.feature.agents

import persona.core.contracts.generated.ReasonJustFinished
import persona.core.domain.sort.AgentListGroup
import persona.core.domain.sort.AgentListResult

/**
 * The places these tests follow rows through, now that By Status has one Done section for every finished turn (#15397):
 * `state/unread` is Done's rows other than a just-finished one (an unseen reply, a question, a row held where it was
 * shown), `state/just_finished` Done's just-finished rows; any other id is that group. Null when the place is empty.
 */
internal fun AgentListResult.place(id: String): AgentListGroup? {
    val done = { finished: Boolean ->
        groups.singleOrNull { it.id == "state/done" }?.let { group ->
            fun keep(rows: List<persona.core.domain.sort.AgentSession>) = rows.filter { (it.view.reason is ReasonJustFinished) == finished }
            group.copy(id = id, rows = keep(group.rows), visibleRows = keep(group.visibleRows)).takeIf { it.rows.isNotEmpty() }
        }
    }
    return when (id) {
        "state/unread" -> done(false)
        "state/just_finished" -> done(true)
        else -> groups.singleOrNull { it.id == id }
    }
}
