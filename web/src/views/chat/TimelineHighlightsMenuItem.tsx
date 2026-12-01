// Lazy ⋯ menu item for opening the Important turns drawer when timeline_highlights is enabled (#18867).
import { useLayoutEffect, useMemo } from "react";
import { t } from "../../i18n";
import type { MenuItem } from "../../ui/menu-model";

export default function TimelineHighlightsMenuItem({ onItem, onOpen }: {
  onItem: (items: MenuItem[]) => void;
  onOpen: () => void;
}) {
  const item = useMemo<MenuItem>(() => ({
    key: "important-turns",
    label: t("chat-navrail.important_turns"),
    icon: "list",
    onSelect: onOpen,
  }), [onOpen]);
  useLayoutEffect(() => {
    onItem([item]);
    return () => onItem([]);
  }, [item, onItem]);
  return null;
}
