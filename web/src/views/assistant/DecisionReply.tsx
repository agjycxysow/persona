import { useRef, useState } from "react";
import { t } from "../../i18n";
import { ApiError, credentialOwner, enc, errorText, isTransient } from "../../lib/api";
import { sendRouted } from "../../lib/feed";
import { MANAGER_HEADER } from "../../lib/manager-choice";
import { apiOp } from "../../lib/ops";
import { composing } from "../../lib/send-history";
import { refreshTodos } from "../../lib/store";
import type { TodoAskAnswered } from "../../lib/todo-view-wire";
import type { Todo, TodoAsk } from "../../lib/todos";
import { Button } from "../../ui/atoms";

type ReplyTodo = Pick<Todo, "id" | "origin" | "manager" | "view">;
type ReplyTarget = { askId: string } | { conversation: string };

export function decisionReplyTarget(todo: ReplyTodo, ask: TodoAsk): ReplyTarget | undefined {
  const projected = todo.view?.asks?.find((item) => item.home === "todo" && item.kind === "decision" && item.round === ask.asked_at);
  if (projected) return { askId: projected.id };
  if (todo.origin) return { conversation: todo.origin };
}

/** The in-place answer shared by a decision row and the to-do's own card. */
export function DecisionReply({ id, todo, ask, target, admission, onBusyChange, onAnswered, onCancel }: {
  id: string;
  todo: ReplyTodo;
  ask: TodoAsk;
  target: ReplyTarget;
  admission?: { current: boolean };
  onBusyChange?: (busy: boolean) => void;
  onAnswered?: () => void;
  onCancel: () => void;
}) {
  const [draft, setDraft] = useState("");
  const [busy, setBusy] = useState(false);
  const [receipt, setReceipt] = useState("");
  const [error, setError] = useState("");
  const [uncertain, setUncertain] = useState(false);
  const ownAdmission = useRef(false);
  const sending = admission ?? ownAdmission;
  const text = draft.trim();

  const send = async () => {
    if (!text || sending.current || receipt || uncertain) return;
    sending.current = true;
    setBusy(true);
    setError("");
    onBusyChange?.(true);
    try {
      if ("askId" in target) {
        const owner = credentialOwner();
        const result = await apiOp<TodoAskAnswered>(`/todos/${enc(todo.id)}/asks/${enc(target.askId)}/answer`, {
          method: "POST",
          headers: todo.manager ? { [MANAGER_HEADER]: todo.manager } : undefined,
          json: { text },
          isAuthContextCurrent: () => credentialOwner() === owner,
        });
        setReceipt(t(result.delivered === "none" ? "assistant-brief.recorded_not_delivered" : "assistant-decisionrow.answer_recorded"));
        onAnswered?.();
        void refreshTodos();
      } else {
        await sendRouted(target.conversation, text, { todoId: todo.id, askedAt: ask.asked_at, manager: todo.manager });
        setReceipt(t("assistant-decisionrow.answer_recorded"));
        onAnswered?.();
      }
    } catch (e) {
      if (e instanceof ApiError && e.code === "ask_stale") {
        setReceipt(t("assistant-brief.handled"));
        onAnswered?.();
        void refreshTodos();
      } else if (e instanceof ApiError && e.code === "send_in_doubt") {
        setError(errorText(e));
        setUncertain(true);
        void refreshTodos();
      } else if (isTransient(e)) {
        setError(t("assistant-decisionrow.reply_unconfirmed"));
        setUncertain(true);
        void refreshTodos();
      } else {
        setError(t("assistant-decisionrow.failed", { error: errorText(e) }));
      }
    } finally {
      sending.current = false;
      setBusy(false);
      onBusyChange?.(false);
    }
  };

  if (receipt) return <p id={id} role="status" data-decision-done className="text-label text-ink-2">{receipt}</p>;
  return (
    <form id={id} data-decision-reply className="flex min-w-0 flex-col gap-2 py-1" onSubmit={(e) => { e.preventDefault(); void send(); }}>
      <textarea
        aria-label={t("assistant-decisionrow.reply_label")}
        placeholder={t("assistant-decisionrow.reply_label")}
        autoFocus
        rows={3}
        value={draft}
        readOnly={busy || uncertain}
        onChange={(e) => setDraft(e.target.value)}
        onKeyDown={(e) => {
          if (composing(e.nativeEvent)) return;
          if (e.key === "Escape" && !busy && !uncertain) {
            e.preventDefault();
            e.stopPropagation();
            onCancel();
          } else if (e.key === "Enter" && (e.metaKey || e.ctrlKey)) {
            e.preventDefault();
            void send();
          }
        }}
        className="w-full resize-y rounded-control border border-line bg-surface px-3 py-2 text-meta text-ink placeholder:text-ink-3 focus-visible:outline-2 focus-visible:outline-accent"
      />
      {error && <p role="alert" className="text-label text-red [overflow-wrap:anywhere]">{error}</p>}
      <div className="flex flex-wrap items-center justify-end gap-2">
        <p role="status" className="mr-auto text-label text-ink-2">{busy ? t("assistant-decisionrow.reply_sending") : ""}</p>
        <Button tone="quiet" className="touch-hit" disabled={busy || uncertain} onClick={onCancel}>{t("common.cancel")}</Button>
        <Button tone="primary" className="touch-hit" busy={busy} disabled={!text || uncertain} type="submit">{t("assistant-decisionrow.reply_send")}</Button>
      </div>
    </form>
  );
}
