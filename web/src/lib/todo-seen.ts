// Seen to-dos (#5707, docs/assistant/todo-status-sop.md "Seen").
import { api, enc } from "./api";
import { sameManager, stampedHeaders } from "./manager-choice";
import { getState, hubHas, previewTodoSeen, refreshTodos } from "./store";
import type { Todo } from "./todos";

export const TODO_SEEN_FEATURE = "todo_seen";

export function todoSeenOn(features: string[]): boolean {
  return hubHas(features, TODO_SEEN_FEATURE);
}

/** Show the mark at once, then use the server's timestamp on success or restore the confirmed row on failure. */
export async function setTodoSeen(id: string, seen: boolean, after = 0, manager?: string): Promise<boolean> {
  const { todos, todoBoard } = getState();
  const todo = todos.find((t) => t.id === id && (!manager || sameManager(t.manager, manager)));
  if (!todo) return false;
  const settle = previewTodoSeen(todo, seen ? new Date(Math.max(Date.now(), after)).toISOString() : null);
  if (!settle) return false;
  let saved: Todo;
  try {
    ({ todo: saved } = await api<{ todo: Todo }>(`/todos/${enc(id)}/seen`, {
      method: seen ? "PUT" : "DELETE", headers: stampedHeaders(todo.manager),
    }));
  } catch (error) {
    settle();
    throw error;
  }
  const applied = settle(saved);
  if (applied && todoBoard) void refreshTodos().catch(() => {});
  return applied;
}
