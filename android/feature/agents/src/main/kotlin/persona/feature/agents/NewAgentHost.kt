package persona.feature.agents

import persona.core.contracts.Machine
import persona.core.contracts.api.AgentLauncher
import persona.core.domain.engines.Engines

/**
 * New Agent's launchers follow the engine a start opens in (#19313, docs/integrations/engines.md "Host sets"; the web's
 * lib/new-agent-host.ts): on a computer with several engines, a workspace of another engine reads that host's launchers
 * (`GET /machines/{id}/launchers?host=`), and a launcher picked that its list lacks gives way to that host's default.
 */
internal object NewAgentHost {
    /** The host whose launchers the form lists: [source], a workspace's engine, unless it is [machine]'s default; "" the default. */
    fun listed(source: String?, machine: Machine?): String {
        val host = source?.takeIf { it.isNotBlank() } ?: return ""
        return host.takeUnless { machine != null && it == Engines.setDefault(machine) }.orEmpty()
    }

    /** What a host's list does to the launcher picked. */
    enum class Fit {
        /** The list has it, or none was picked (the default follows the host). */
        Keep,
        /** A pick a host before could not keep, now that this list has it again. */
        Restore,
        /** The list lacks it: the host's default, which the form says. */
        Drop,
    }

    fun fit(launcher: String, carried: Boolean, launchers: List<AgentLauncher>): Fit = when {
        launcher.isEmpty() -> Fit.Keep
        launchers.any { it.name == launcher } -> if (carried) Fit.Restore else Fit.Keep
        else -> Fit.Drop
    }
}
