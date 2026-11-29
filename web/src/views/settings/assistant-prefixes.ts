// The request paths an assistant's Settings pages call on that assistant's manager (docs/assistant/managers.md, "The
// current assistant"): while one of those pages is open, a request under one of these is pinned to the assistant the
// page shows (lib/manager-choice.ts pinManagerAt). "/execution" and "/entities": the execution channels, pools and
// topology, and the entity graph, are each assistant's own (docs/assistant/execution-pools.md).
export const ASSISTANT_PREFIXES = ["/launchers", "/agents/triage", "/mail", "/lark", "/bots", "/connectors/sent", "/execution", "/entities"];
