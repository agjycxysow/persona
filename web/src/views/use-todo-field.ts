import { useEffect, useRef, useState } from "react";
import { credentialOwner, onCredentialChange } from "../lib/api";
import { refreshTodos } from "../lib/store";

function newDraft(remote: string) {
  return {
    value: remote, remote, revision: 0, savedRevision: 0, sentRevision: -1,
    saving: false, saved: false, savedTimer: undefined as ReturnType<typeof setTimeout> | undefined,
    queued: undefined as { revision: number; leaving: boolean } | undefined,
    listeners: new Set<() => void>(),
  };
}

const drafts = new Map<string, ReturnType<typeof newDraft>>();
onCredentialChange(() => {
  for (const draft of drafts.values()) {
    if (draft.savedTimer) clearTimeout(draft.savedTimer);
  }
  drafts.clear();
});

/** A keyed edit survives selection changes until its own revision is acknowledged. */
export function useTodoField({
  key, remote, owner, allowEmpty, write, onError,
}: {
  key: string;
  remote: string;
  owner: string;
  allowEmpty: boolean;
  write: (value: string) => Promise<string>;
  onError: (error: unknown) => void;
}) {
  const [draft] = useState(() => drafts.get(key) ?? newDraft(remote));
  const [state, setState] = useState(() => ({ value: draft.value, saving: draft.saving, saved: draft.saved }));
  const publish = () => draft.listeners.forEach((listener) => listener());
  const current = () => owner === credentialOwner();
  const clearSavedFlag = () => {
    if (draft.savedTimer) {
      clearTimeout(draft.savedTimer);
      draft.savedTimer = undefined;
    }
    draft.saved = false;
  };
  const keepDraft = () => {
    if (draft.savedRevision === draft.revision) drafts.delete(key);
    else drafts.set(key, draft);
  };

  useEffect(() => {
    draft.remote = remote;
    if (draft.revision === draft.savedRevision) draft.value = remote;
    draft.listeners.forEach((listener) => listener());
  }, [draft, remote]);

  const edit = (value: string) => {
    clearSavedFlag();
    draft.value = value;
    draft.revision++;
    draft.queued = undefined;
    keepDraft();
    publish();
  };

  const revert = () => {
    clearSavedFlag();
    draft.value = draft.remote;
    draft.savedRevision = draft.revision;
    draft.queued = undefined;
    keepDraft();
    publish();
  };

  const save = async (leaving = false) => {
    if (!current() || draft.revision === draft.savedRevision) return;
    if (draft.saving) {
      const queued = draft.queued;
      draft.queued = { revision: draft.revision, leaving: leaving || queued?.leaving === true };
      return;
    }
    const value = draft.value.trim();
    if ((!allowEmpty && !value) || value === (allowEmpty ? draft.remote.trim() : draft.remote)) {
      draft.value = draft.remote;
      draft.savedRevision = draft.revision;
      keepDraft();
      publish();
      return;
    }
    const revision = draft.revision;
    // A failed write stays available to retry when the field is opened again.
    if (leaving && revision === draft.sentRevision) return;
    draft.sentRevision = revision;
    clearSavedFlag();
    draft.saving = true;
    publish();
    let succeeded = false;
    try {
      const saved = await write(value);
      if (!current()) return;
      draft.remote = saved;
      draft.savedRevision = revision;
      if (draft.revision === revision) {
        draft.value = saved;
        if (!leaving) {
          draft.saved = true;
          draft.savedTimer = setTimeout(() => {
            draft.saved = false;
            draft.savedTimer = undefined;
            publish();
          }, 2000);
        }
      }
      keepDraft();
      succeeded = true;
    } catch (error) {
      if (current()) onError(error);
    } finally {
      draft.saving = false;
      publish();
    }
    const queued = draft.queued;
    draft.queued = undefined;
    if (queued?.revision === draft.revision && queued.revision !== revision && (succeeded || queued.leaving)) {
      void save(queued.leaving);
    }
    if (succeeded) void refreshTodos().catch(() => {});
  };

  const flush = useRef(save);
  flush.current = save;
  useEffect(() => {
    const update = () => setState({ value: draft.value, saving: draft.saving, saved: draft.saved });
    draft.listeners.add(update);
    update();
    return () => {
      draft.listeners.delete(update);
      void flush.current(true);
    };
  }, [draft]);

  return { value: state.value, saving: state.saving, saved: state.saved, edit, revert, save: () => save() };
}
