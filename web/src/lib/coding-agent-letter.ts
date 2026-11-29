// The letter a coding Agent's avatar draws when it has no mark (lib/coding-agent-avatar.ts resolveCodingAgentAvatar),
// and what every avatar draws while the vendor and engine tables load (ui/CodingAgentAvatar.tsx, #18057). On its own so
// the first screen has the letter without the tables.
import { agentId, agentLetter, agentName, isMarked, markId, sessionAgent } from "./agent-kind";
import { t } from "../i18n";
import type { CodingAgentAvatarIdentity, CodingAgentAvatarSession } from "./coding-agent-avatar";

export function codingAgentLetter(s: CodingAgentAvatarSession): CodingAgentAvatarIdentity {
  const { agent, label } = sessionAgent(s);
  const id = markId(agent, label);
  const explicit = agentName(agent, label?.trim() || (isMarked(id) ? t(`agent-mark.${id}`) : undefined));
  const model = s.model?.trim() || undefined;
  const fallbackLabel = label?.trim() || (agent !== "paseo" ? explicit : "Agent");
  const src = label?.trim() || (agent !== "paseo" ? agentId(agent) : "") || s.launcher?.trim() || model || fallbackLabel;
  return { mark: null, letter: agentLetter(src), label: fallbackLabel, model };
}
