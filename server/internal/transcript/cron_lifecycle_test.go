package transcript

import (
	"encoding/json"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/proto"
)

func cronTestCall(recordType, uuid string, at time.Time, id, name string, input any) []byte {
	line, _ := json.Marshal(map[string]any{
		"type": recordType, "uuid": uuid, "timestamp": at,
		"message": map[string]any{"role": "assistant", "content": []any{
			map[string]any{"type": "tool_use", "id": id, "name": name, "input": input},
		}},
	})
	return line
}

func cronTestResult(recordType, uuid string, at time.Time, id, content string, result any, failed bool) []byte {
	line := map[string]any{
		"type": recordType, "uuid": uuid,
		"message": map[string]any{"role": "user", "content": []any{
			map[string]any{"type": "tool_result", "tool_use_id": id, "content": content, "is_error": failed},
		}},
	}
	if !at.IsZero() {
		line["timestamp"] = at
	}
	if result != nil {
		line["toolUseResult"] = result
	}
	raw, _ := json.Marshal(line)
	return raw
}

func cronTestFire(at time.Time, id, cron string) []byte {
	line, _ := json.Marshal(map[string]any{
		"type": "system", "subtype": "scheduled_task_fire", "uuid": "fire-" + id, "timestamp": at,
		"taskId": id, "cron": cron, "prompt": "Check the synthetic build",
	})
	return line
}

func cronTestCreate(at time.Time, id, cron string, recurring *bool, next time.Time) (call, result []byte) {
	input := map[string]any{"cron": cron, "prompt": "Check the synthetic build"}
	if recurring != nil {
		input["recurring"] = *recurring
	}
	call = cronTestCall("assistant", "call-"+id, at, id, "CronCreate", input)
	result = cronTestResult("user", "result-"+id, at.Add(time.Second), id, "Synthetic schedule created", map[string]any{
		"id": id, "nextFireAt": next.UnixMilli(), "recurring": recurring != nil && *recurring,
	}, false)
	return call, result
}

func oneShotCronTestCreate(at time.Time, id, cron string, next time.Time) (call, result []byte) {
	no := false
	return cronTestCreate(at, id, cron, &no, next)
}

func TestOneShotCronCreateUsesStructuredNextFireAt(t *testing.T) {
	at := time.Date(2026, 11, 29, 10, 0, 0, 0, time.UTC)
	next := at.Add(30 * time.Minute)
	no := false
	for _, tc := range []struct {
		name      string
		cron      string
		recurring *bool
	}{{"recurring false", "*/15 * * * *", &no}, {"fixed month and day", "5 9 31 12 *", nil}} {
		t.Run(tc.name, func(t *testing.T) {
			var meta Meta
			call, result := cronTestCreate(at, "job-one", tc.cron, tc.recurring, next)
			ParseLine(1, call, &meta)
			ParseLine(2, result, &meta)
			loop := meta.Loop
			if loop == nil || loop.Kind != "wakeup" || loop.Cron != tc.cron || loop.Ticks != 1 || !loop.NextAt.Equal(next) {
				t.Fatalf("one-shot loop = %+v, want exact next %s for %q", loop, next, tc.cron)
			}
		})
	}
}

func TestOneShotCronCreateRejectsInvalidResults(t *testing.T) {
	at := time.Date(2026, 11, 29, 10, 0, 0, 0, time.UTC)
	next := at.Add(time.Hour)
	for _, tc := range []struct {
		name   string
		result any
		failed bool
	}{
		{name: "tool error", result: map[string]any{"id": "job-bad", "nextFireAt": next.UnixMilli()}, failed: true},
		{name: "missing structured result"},
		{name: "zero", result: map[string]any{"nextFireAt": 0}},
		{name: "negative", result: map[string]any{"nextFireAt": -1}},
		{name: "already past", result: map[string]any{"nextFireAt": at.Add(-time.Second).UnixMilli()}},
		{name: "wrong type", result: map[string]any{"nextFireAt": "not-a-number"}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			existing := &proto.LoopInfo{Kind: "wakeup", NextAt: at.Add(2 * time.Hour)}
			meta := Meta{Loop: existing}
			no := false
			call := cronTestCall("assistant", "call-bad", at, "job-bad", "CronCreate", map[string]any{
				"cron": "*/15 * * * *", "prompt": "Check the synthetic build", "recurring": no,
			})
			ParseLine(1, call, &meta)
			ParseLine(2, cronTestResult("user", "result-bad", at.Add(time.Second), "job-bad", "Synthetic failed result", tc.result, tc.failed), &meta)
			if meta.Loop != existing {
				t.Fatalf("invalid result replaced the existing wake: %+v", meta.Loop)
			}
		})
	}
}

func TestOneShotCronIgnoresAPIRequestBlob(t *testing.T) {
	at := time.Date(2026, 11, 29, 10, 0, 0, 0, time.UTC)
	next := at.Add(time.Hour)
	var meta Meta
	call, result := oneShotCronTestCreate(at, "job-blob", "*/15 * * * *", next)
	ParseLine(1, call, &meta)
	ParseLine(2, cronTestResult("api-request-blob", "blob", time.Time{}, "job-blob", "Synthetic schedule created", nil, false), &meta)
	if meta.Loop != nil {
		t.Fatalf("a replay blob consumed the pending create: %+v", meta.Loop)
	}
	ParseLine(3, result, &meta)
	if meta.Loop == nil || !meta.Loop.NextAt.Equal(next) {
		t.Fatalf("the formal result after a replay blob was lost: %+v", meta.Loop)
	}
}

func TestOneShotCronFireAndDeleteMatchJob(t *testing.T) {
	at := time.Date(2026, 11, 29, 10, 0, 0, 0, time.UTC)
	next := at.Add(time.Hour)
	t.Run("fire", func(t *testing.T) {
		var meta Meta
		call, result := oneShotCronTestCreate(at, "job-a", "*/15 * * * *", next)
		ParseLine(1, call, &meta)
		ParseLine(2, result, &meta)
		ParseLine(3, cronTestFire(next, "job-other", "*/15 * * * *"), &meta)
		if meta.Loop == nil {
			t.Fatal("a different job's fire cleared the pending wake")
		}
		ParseLine(4, cronTestFire(next, "job-a", "*/15 * * * *"), &meta)
		if meta.Loop != nil {
			t.Fatalf("the matching one-shot fire did not clear the wake: %+v", meta.Loop)
		}
	})
	t.Run("delete", func(t *testing.T) {
		var meta Meta
		call, result := oneShotCronTestCreate(at, "job-a", "*/15 * * * *", next)
		ParseLine(1, call, &meta)
		ParseLine(2, result, &meta)
		ParseLine(3, cronTestCall("assistant", "delete-other", next, "delete-other", "CronDelete", map[string]any{"id": "job-other"}), &meta)
		if meta.Loop == nil {
			t.Fatal("a different job's deletion cleared the pending wake")
		}
		ParseLine(4, cronTestCall("assistant", "delete-a", next, "delete-a", "CronDelete", map[string]any{"id": "job-a"}), &meta)
		if meta.Loop != nil {
			t.Fatalf("the matching deletion did not clear the wake: %+v", meta.Loop)
		}
	})
}

func TestCronLifecycleDoesNotCrossJobs(t *testing.T) {
	at := time.Date(2026, 11, 29, 10, 0, 0, 0, time.UTC)
	next := at.Add(time.Hour)
	var meta Meta
	callA, resultA := cronTestCreate(at, "job-a", "*/15 * * * *", nil, next)
	ParseLine(1, callA, &meta)
	ParseLine(2, resultA, &meta)
	yes := true
	callB, resultB := cronTestCreate(at.Add(2*time.Second), "job-b", "*/5 * * * *", &yes, at.Add(5*time.Minute))
	ParseLine(3, callB, &meta)
	ParseLine(4, resultB, &meta)
	ParseLine(5, cronTestCall("assistant", "delete-a", at.Add(3*time.Second), "delete-a", "CronDelete", map[string]any{"id": "job-a"}), &meta)
	if meta.Loop == nil || meta.Loop.Kind != "cron" || meta.Loop.Cron != "*/5 * * * *" {
		t.Fatalf("deleting the older one-shot cleared or replaced recurring job B: %+v", meta.Loop)
	}
	ParseLine(6, cronTestFire(at.Add(4*time.Second), "job-b", "*/5 * * * *"), &meta)
	if meta.Loop == nil || meta.Loop.Kind != "cron" {
		t.Fatalf("a recurring cron fire cleared the recurring loop: %+v", meta.Loop)
	}

	meta.Loop = &proto.LoopInfo{Kind: "wakeup", NextAt: next}
	ParseLine(7, cronTestCall("assistant", "delete-wakeup", at.Add(5*time.Second), "delete-wakeup", "CronDelete", map[string]any{"id": "job-b"}), &meta)
	if meta.Loop == nil || meta.Loop.Kind != "wakeup" || meta.Loop.Cron != "" {
		t.Fatalf("CronDelete cleared an ordinary ScheduleWakeup: %+v", meta.Loop)
	}
}

func TestRecurringCronResultsBackfillOnlyLatestCall(t *testing.T) {
	at := time.Date(2026, 11, 29, 10, 0, 0, 0, time.UTC)
	yes := true
	var meta Meta
	callA, resultA := cronTestCreate(at, "job-a", "*/15 * * * *", &yes, at.Add(15*time.Minute))
	callB, resultB := cronTestCreate(at.Add(time.Second), "job-b", "*/5 * * * *", &yes, at.Add(5*time.Minute))
	for i, line := range [][]byte{callA, callB, resultA, resultB} {
		ParseLine(i+1, line, &meta)
	}
	ParseLine(5, cronTestCall("assistant", "delete-a", at.Add(2*time.Second), "delete-a", "CronDelete", map[string]any{"id": "job-a"}), &meta)
	if meta.Loop == nil || meta.Loop.Cron != "*/5 * * * *" {
		t.Fatalf("an older recurring result or delete crossed into job B: %+v", meta.Loop)
	}
	ParseLine(6, cronTestCall("assistant", "delete-b", at.Add(3*time.Second), "delete-b", "CronDelete", map[string]any{"id": "job-b"}), &meta)
	if meta.Loop != nil {
		t.Fatalf("the current recurring job did not delete: %+v", meta.Loop)
	}
}

func TestOneShotCronResultsCannotOverwriteNewerCreate(t *testing.T) {
	at := time.Date(2026, 11, 29, 10, 0, 0, 0, time.UTC)
	t.Run("newer recurring create", func(t *testing.T) {
		var meta Meta
		callA, resultA := oneShotCronTestCreate(at, "job-a", "*/15 * * * *", at.Add(time.Hour))
		yes := true
		callB, resultB := cronTestCreate(at.Add(time.Second), "job-b", "*/5 * * * *", &yes, at.Add(5*time.Minute))
		for i, line := range [][]byte{callA, callB, resultA, resultB} {
			ParseLine(i+1, line, &meta)
		}
		if meta.Loop == nil || meta.Loop.Kind != "cron" || meta.Loop.Cron != "*/5 * * * *" {
			t.Fatalf("older one-shot result overwrote newer recurring create: %+v", meta.Loop)
		}
		ParseLine(5, cronTestCall("assistant", "delete-a", at.Add(2*time.Second), "delete-a", "CronDelete", map[string]any{"id": "job-a"}), &meta)
		if meta.Loop == nil || meta.Loop.Kind != "cron" {
			t.Fatalf("the older one-shot also lost recurring job B's id: %+v", meta.Loop)
		}
	})
	t.Run("newer one-shot create", func(t *testing.T) {
		var meta Meta
		callA, resultA := oneShotCronTestCreate(at, "job-a", "*/15 * * * *", at.Add(time.Hour))
		callB, resultB := oneShotCronTestCreate(at.Add(time.Second), "job-b", "5 9 31 12 *", at.Add(2*time.Hour))
		for i, line := range [][]byte{callA, callB, resultB, resultA} {
			ParseLine(i+1, line, &meta)
		}
		if meta.Loop == nil || meta.Loop.Cron != "5 9 31 12 *" {
			t.Fatalf("out-of-order results restored older one-shot A: %+v", meta.Loop)
		}
	})
}

func TestOneShotCronFireWithoutIDMatchesCron(t *testing.T) {
	at := time.Date(2026, 11, 29, 10, 0, 0, 0, time.UTC)
	next := at.Add(time.Hour)
	const cron = "*/15 * * * *"
	var meta Meta
	call, _ := oneShotCronTestCreate(at, "job-a", cron, next)
	ParseLine(1, call, &meta)
	ParseLine(2, cronTestResult("user", "result-a", at.Add(time.Second), "job-a", "Synthetic schedule created", map[string]any{
		"nextFireAt": next.UnixMilli(), "recurring": false,
	}, false), &meta)
	ParseLine(3, cronTestFire(next, "", "5 9 31 12 *"), &meta)
	if meta.Loop == nil {
		t.Fatal("a different cron expression cleared an id-less wake")
	}
	ParseLine(4, cronTestFire(next, "", cron), &meta)
	if meta.Loop != nil {
		t.Fatalf("the matching id-less cron fire did not clear: %+v", meta.Loop)
	}
}

func TestCronDeleteLegacyControls(t *testing.T) {
	at := time.Date(2026, 11, 29, 10, 0, 0, 0, time.UTC)
	yes := true
	t.Run("recurring without a result", func(t *testing.T) {
		var meta Meta
		call, _ := cronTestCreate(at, "job-a", "*/5 * * * *", &yes, at.Add(5*time.Minute))
		ParseLine(1, call, &meta)
		ParseLine(2, cronTestCall("assistant", "delete-a", at, "delete-a", "CronDelete", map[string]any{"id": "any-old-id"}), &meta)
		if meta.Loop != nil {
			t.Fatalf("legacy recurring delete changed behavior: %+v", meta.Loop)
		}
	})
	t.Run("delete without an id", func(t *testing.T) {
		var meta Meta
		call, result := oneShotCronTestCreate(at, "job-a", "*/15 * * * *", at.Add(time.Hour))
		ParseLine(1, call, &meta)
		ParseLine(2, result, &meta)
		ParseLine(3, cronTestCall("assistant", "delete-a", at, "delete-a", "CronDelete", map[string]any{}), &meta)
		if meta.Loop != nil {
			t.Fatalf("an id-less delete did not retain the legacy clearing behavior: %+v", meta.Loop)
		}
	})
}
