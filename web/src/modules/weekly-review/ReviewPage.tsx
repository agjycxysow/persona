// The presenter's address, /reviews/<id> (docs/assistant/weekly-review.md): the review while the hub prepares it, why it
// failed with Try again, or its pages. /reviews alone opens the review's Settings category, where the past ones are.
import { useEffect, useState } from "react";
import type { ModulePageProps } from "../../core/module-host";
import { t } from "../../i18n";
import { errorText } from "../../lib/api";
import { navigate } from "../../lib/router";
import { settingsHref } from "../../lib/settings-href";
import { Button, IconButton, Loading, toast } from "../../ui/atoms";
import { reviewPath, startReview, useReview } from "./api";
import { Presenter } from "./Presenter";

export function ReviewPage({ path, onToggleSidebar }: ModulePageProps) {
  const id = path[0];
  useEffect(() => {
    if (!id) navigate(settingsHref("weekly-review", null, false), true);
  }, [id]);
  if (!id) return null;
  return <ReviewView key={id} id={id} onToggleSidebar={onToggleSidebar} />;
}

function ReviewView({ id, onToggleSidebar }: { id: string; onToggleSidebar?: () => void }) {
  const { review, error, reload, replace } = useReview(id);
  const [starting, setStarting] = useState(false);
  const again = async () => {
    setStarting(true);
    try {
      const r = await startReview();
      if (r.id === id) reload();
      else navigate(reviewPath(r.id));
    } catch (e) {
      toast(t("weekly-review.start_failed", { error: errorText(e) }), "error");
    } finally {
      setStarting(false);
    }
  };
  if (review?.state === "ready") return <Presenter review={review} onToggleSidebar={onToggleSidebar} onReview={replace} onStale={reload} />;
  return (
    <div className="flex h-full flex-col">
      <header className="flex h-14 shrink-0 items-center gap-2 px-3 sm:px-4">
        {onToggleSidebar && <IconButton icon="sidebar" label={t("weekly-review.sidebar")} onClick={onToggleSidebar} className="lg:hidden" />}
        <IconButton icon="arrowLeft" label={t("weekly-review.back")} onClick={() => navigate(settingsHref("weekly-review", null, false))} />
        {review && <h1 className="min-w-0 flex-1 truncate text-card-title font-semibold text-ink">{review.title}</h1>}
      </header>
      <div className="flex min-h-0 flex-1 flex-col items-center justify-center gap-3 px-5 text-center" role={error || review?.state === "failed" ? "alert" : "status"}>
        {error ? (
          <>
            <p className="max-w-md text-meta break-words text-ink-2">{t("weekly-review.load_failed", { error })}</p>
            <Button onClick={reload} icon="retry">{t("weekly-review.retry")}</Button>
          </>
        ) : !review ? (
          <Loading />
        ) : review.state === "failed" ? (
          <>
            <p className="max-w-md text-meta break-words text-ink-2">{review.problem || t("weekly-review.failed")}</p>
            <Button onClick={() => void again()} busy={starting} icon="retry">{t("weekly-review.try_again")}</Button>
          </>
        ) : (
          <>
            <Loading label={t("weekly-review.preparing")} />
            <p className="max-w-md text-meta text-ink-3">{t("weekly-review.preparing_hint")}</p>
          </>
        )}
      </div>
    </div>
  );
}
