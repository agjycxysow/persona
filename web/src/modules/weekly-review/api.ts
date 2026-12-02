// The weekly review's hub routes (docs/assistant/weekly-review.md "API"); their bodies are the generated wire types.
import { useCallback, useEffect, useRef, useState } from "react";
import { api, errorText } from "../../lib/api";
import type { WeeklyReview, WeeklyReviewList, WeeklyReviewMeetingPick, WeeklyReviewSettings } from "../../lib/weekly-review-wire";

/** The presenter's address for a review. */
export const reviewPath = (id: string) => `/reviews/${encodeURIComponent(id)}`;

export const listReviews = () => api<WeeklyReviewList>("/weekly-reviews");
export const getReview = (id: string) => api<WeeklyReview>(`/weekly-reviews/${encodeURIComponent(id)}`);
/** Prepares the last seven days now: the hub answers at once with the review as preparing. */
export const startReview = () => api<WeeklyReview>("/weekly-reviews", { method: "POST" });
/** The owner's pick for a review's meeting; the hub answers the review with its meeting as it is now. */
export const pickMeeting = (id: string, pick: WeeklyReviewMeetingPick) =>
  api<WeeklyReview>(`/weekly-reviews/${encodeURIComponent(id)}/meeting`, { method: "POST", json: pick });
export const getReviewSettings = () => api<WeeklyReviewSettings>("/weekly-review/settings");
export const putReviewSettings = (v: WeeklyReviewSettings) => api<WeeklyReviewSettings>("/weekly-review/settings", { method: "PUT", json: v });

/** How often a review being prepared is read again. */
export const PREPARING_POLL_MS = 2000;

/** One review, read again while the hub is still preparing it (the hub sends no event when it is ready). */
export function useReview(id: string): { review: WeeklyReview | null; error: string | null; reload: () => void; replace: (r: WeeklyReview) => void } {
  const [review, setReview] = useState<WeeklyReview | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [round, setRound] = useState(0);
  const live = useRef(true);
  useEffect(() => {
    live.current = true;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const read = () => {
      getReview(id).then((r) => {
        if (!live.current) return;
        setReview(r);
        setError(null);
        if (r.state === "preparing") timer = setTimeout(read, PREPARING_POLL_MS);
      }, (e: unknown) => {
        if (live.current) setError(errorText(e));
      });
    };
    read();
    return () => {
      live.current = false;
      if (timer) clearTimeout(timer);
    };
  }, [id, round]);
  const reload = useCallback(() => {
    setError(null);
    setRound((n) => n + 1);
  }, []);
  return { review, error, reload, replace: setReview };
}
