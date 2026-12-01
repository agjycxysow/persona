// Crisp geometric micro-shapes and semantic pills shared between NavRail and TimelineHighlightsDrawer (#18867).
import { t } from "../../i18n";
import {
  HIGHLIGHT_TIER_STYLE,
  normalizeHighlightMarks,
  normalizeHighlightOrigin,
  type HighlightMark,
  type HighlightShape,
} from "../../lib/nav-rail-highlights";

export function HighlightShapeGlyph({ shape, size = 6, className }: { shape: HighlightShape; size?: number; className?: string }) {
  return (
    <svg width={size} height={size} viewBox="0 0 8 8" aria-hidden="true" className={className} style={{ flexShrink: 0 }}>
      {shape === "diamond" && <polygon points="4,0.5 7.5,4 4,7.5 0.5,4" fill="currentColor" />}
      {shape === "diamond-open" && <polygon points="4,1 7,4 4,7 1,4" fill="none" stroke="currentColor" strokeWidth="1.4" />}
      {shape === "triangle" && <polygon points="4,0.7 7.4,7 0.6,7" fill="currentColor" />}
      {shape === "star" && <polygon points="4,0.4 5.1,2.7 7.6,3 5.8,4.7 6.2,7.3 4,6 1.8,7.3 2.2,4.7 0.4,3 2.9,2.7" fill="currentColor" />}
      {shape === "square" && <rect x="1" y="1" width="6" height="6" rx="1" fill="currentColor" />}
    </svg>
  );
}

export function highlightMarkLabel(mark: HighlightMark, changedFiles?: number): string {
  if (mark === "delivered" && changedFiles && changedFiles > 0) {
    return t("chat-navrail.mark_changed_files", { count: changedFiles });
  }
  return t(`chat-navrail.mark_${mark}`);
}

export function highlightOriginLabel(origin?: string): string | null {
  const norm = normalizeHighlightOrigin(origin);
  return norm ? t(`chat-navrail.origin_${norm}`) : null;
}

function pillClassFor(mark: HighlightMark): string {
  if (mark === "decision") return "nav-hl-pill nav-hl-pill-decision";
  return `nav-hl-pill nav-hl-pill-${HIGHLIGHT_TIER_STYLE[mark].tone}`;
}

export function HighlightMarkPills({ marks, changedFiles, max = 3 }: { marks?: readonly string[]; changedFiles?: number; max?: number }) {
  const normalized = normalizeHighlightMarks(marks).slice(0, max);
  if (normalized.length === 0) return null;
  return (
    <div data-nav-preview-marks className="nav-hl-pills">
      {normalized.map((mark) => (
        <span key={mark} data-nav-mark-pill={mark} className={pillClassFor(mark)}>
          <HighlightShapeGlyph shape={HIGHLIGHT_TIER_STYLE[mark].shape} size={8} />
          <span>{highlightMarkLabel(mark, changedFiles)}</span>
        </span>
      ))}
    </div>
  );
}
