// Where a task came from, as its tray row says it (#18618, the web part of #17115): a task another conversation opened is
// labelled "from <that conversation>" before its To-do chip; one this conversation opened says nothing. Pure functions,
// tested without a DOM; the label itself is views/assistant/TaskSourceLabel.tsx.
import type { Todo } from "./todos";
import type { Session } from "./types";

/** A row's text column is the `@container/task-row`: from this width the label sits beside the title, before the To-do
 *  chip (SOURCE_INLINE); below it, the label leads the subtitle line (SOURCE_NARROW) and the chip keeps the title line.
 *  Each row draws both and its width shows one. */
export const SOURCE_INLINE = "hidden @min-[20rem]/task-row:inline-flex";
export const SOURCE_NARROW = "inline-flex @min-[20rem]/task-row:hidden";

/** The most characters of a conversation's name the label shows; a longer one is cut with "…" (the whole name is its
 *  tooltip). */
export const SOURCE_NAME_MAX = 12;

/** The conversation a task came from, when it is not `conversation`: the one that opened it (`origin`), else the one
 *  supervising it; undefined when it names neither or the one it names is the conversation being looked at. */
export function taskSourceId(todo: Pick<Todo, "origin" | "supervision"> | undefined, conversation: string): string | undefined {
  const source = todo?.origin?.trim() || todo?.supervision?.supervisor?.trim() || "";
  return source && source !== conversation ? source : undefined;
}

export type SourceRow = Session & { archived?: boolean };

export interface SourceLookup {
  /** The main conversation's id, named by the main chat's own name. */
  main?: string;
  /** The background supervisor's id (lib/background-supervisor.ts), named by its own name. */
  backgroundSupervisor?: string;
  /** Rows to find the conversation in: the assistant's conversations first, then the session rows the page holds
   *  (archived ones included, `archived` set). */
  rows: readonly (readonly SourceRow[] | undefined)[];
  /** Direction names by leader conversation id (lib/direction-names.ts). */
  directions?: ReadonlyMap<string, string>;
}

export type SourceKind = "main" | "background" | "direction" | "conversation";

/** What the label needs of the source conversation: how to name it, and its row when the page knows it (no row: the
 *  label says "Another conversation" and cannot be opened). */
export interface TaskSource {
  id: string;
  kind?: SourceKind;
  /** The direction's name for a leader conversation; unset for the other kinds, which the view names. */
  direction?: string;
  row?: SourceRow;
  archived: boolean;
}

export function findTaskSource(id: string, lookup: SourceLookup): TaskSource {
  let row: SourceRow | undefined;
  for (const list of lookup.rows) {
    row = list?.find((s) => s.session_id === id);
    if (row) break;
  }
  const archived = row?.archived === true;
  if (id === lookup.main) return { id, kind: "main", row, archived };
  const direction = lookup.directions?.get(id)?.trim();
  if (direction) return { id, kind: "direction", direction, row, archived };
  if (id === lookup.backgroundSupervisor) return { id, kind: "background", row, archived };
  if (!row) return { id, archived: false };
  return { id, kind: "conversation", row, archived };
}

/** `name` cut to SOURCE_NAME_MAX characters, the last of them "…" when it was longer (by code point, so a character
 *  outside the BMP is never split). */
export function shortSourceName(name: string): string {
  const chars = Array.from(name.trim());
  return chars.length <= SOURCE_NAME_MAX ? chars.join("") : `${chars.slice(0, SOURCE_NAME_MAX - 1).join("")}…`;
}
