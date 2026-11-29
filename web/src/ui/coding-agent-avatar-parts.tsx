// What a coding Agent's avatar draws once its tables are in (ui/CodingAgentAvatar.tsx, #18057): the model vendor's
// mark, the hosting engine's badge and the names both say. Loaded with the first avatar, not on every first screen.
import type { HostingEngineBadgeInfo, KnownHostingEngine } from "../lib/coding-agent-avatar";
import { AVATAR_RING, type CodingAgentAvatarRing } from "./CodingAgentAvatar";
import { cx } from "./atoms";
import { useMarkFailed } from "./mark-file";
import orcaBadge from "./engines/orca.svg?no-inline";
import herdrBadge from "./engines/herdr.svg?no-inline";
import herdrCoreBadge from "./engines/herdr-core.svg?no-inline";
import paseoBadge from "./engines/paseo.svg?no-inline";
import t3codeBadge from "./engines/t3code.svg?no-inline";
import cindyBadge from "./engines/cindy.svg?no-inline";
import ternBadge from "./engines/tern.svg?no-inline";
import rexBadge from "./engines/rex.svg?no-inline";
import botmuxBadge from "./engines/botmux.svg?no-inline";

export { codingAgentAvatarLabel, resolveCodingAgentAvatar, resolveHostingEngine } from "../lib/coding-agent-avatar";

// Bare cutout engine marks styled via `--engine-*` CSS tokens so light/dark contrast updates automatically without
// enclosing dark discs. SVG shapes remain external ?no-inline assets matching AgentMark's bundle pattern.
const BADGES: Record<KnownHostingEngine, { src: string; color: string }> = {
  orca: { src: orcaBadge, color: "var(--engine-orca)" },
  herdr: { src: herdrBadge, color: "var(--engine-herdr)" },
  "herdr-core": { src: herdrCoreBadge, color: "var(--engine-herdr-core)" },
  paseo: { src: paseoBadge, color: "var(--engine-paseo)" },
  t3code: { src: t3codeBadge, color: "var(--engine-t3code)" },
  cindy: { src: cindyBadge, color: "var(--engine-cindy)" },
  tern: { src: ternBadge, color: "var(--engine-tern)" },
  rex: { src: rexBadge, color: "var(--engine-rex)" },
  botmux: { src: botmuxBadge, color: "var(--engine-botmux)" },
};

export function HostingEngineBadge({
  engine,
  size = 16,
  ring = "page",
  decorative = true,
  className,
}: {
  engine: HostingEngineBadgeInfo;
  size?: number;
  ring?: CodingAgentAvatarRing;
  decorative?: boolean;
  className?: string;
}) {
  // a badge whose file cannot load draws the engine's letter, as a custom engine's does (ui/mark-file.ts)
  const entry = engine.kind === "custom" ? undefined : BADGES[engine.kind];
  const src = useMarkFailed(entry?.src) ? undefined : entry?.src;
  const ringColor = AVATAR_RING[ring][2];
  const shadow = `drop-shadow(1px 0 0 ${ringColor}) drop-shadow(-1px 0 0 ${ringColor}) drop-shadow(0 1px 0 ${ringColor}) drop-shadow(0 -1px 0 ${ringColor})`;
  const mask = src ? `url("${src}") center / contain no-repeat` : undefined;
  const a11y = decorative ? { "aria-hidden": true as const } : { role: "img" as const, "aria-label": engine.name, title: engine.name };

  return (
    <span
      {...a11y}
      data-engine-badge={engine.id}
      data-engine-kind={engine.kind}
      className={cx("inline-flex shrink-0 items-center justify-center", className)}
      style={{ width: size, height: size, filter: shadow }}
    >
      {entry && mask ? (
        <span aria-hidden className="block size-full" style={{ backgroundColor: entry.color, mask, WebkitMask: mask }} />
      ) : (
        <span aria-hidden className="font-bold leading-none" style={{ color: "var(--engine-custom)", fontSize: Math.max(8, Math.round(size * 0.78)) }}>
          {engine.letter}
        </span>
      )}
    </span>
  );
}
