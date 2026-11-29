package db

import (
	"context"
	"encoding/json"
	"fmt"
	"io/fs"
	"slices"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/assistantwire"
)

var archiveNow = time.Date(2026, 11, 28, 12, 0, 0, 0, time.UTC)

func archiveUUID(i int) assistantwire.HealthArchiveSampleUUID {
	return assistantwire.HealthArchiveSampleUUID(fmt.Sprintf("3C1E0000-0000-4000-8000-%012d", i))
}

func archiveSample(i int, value float64) assistantwire.HealthArchiveUploadSample {
	zero := 0
	at := time.Date(2026, 11, 27, 0, 0, 0, 0, time.UTC).Add(time.Duration(i) * time.Minute)
	return assistantwire.HealthArchiveUploadSample{UUID: archiveUUID(i), Start: assistantwire.HealthArchiveAt(at),
		End: assistantwire.HealthArchiveAt(at), Value: &value, Unit: "count/min", Source: &zero, Device: &zero,
		Metadata: assistantwire.HealthArchiveMetadata(`{"HKWasUserEntered":false,"HKMetadataKeyHeartRateMotionContext":1}`)}
}

type archiveBatchOpt func(*assistantwire.HealthArchiveBatch)

func archiveBatch(id string, stream string, gen int, samples []assistantwire.HealthArchiveUploadSample, opts ...archiveBatchOpt) assistantwire.HealthArchiveBatch {
	b := assistantwire.HealthArchiveBatch{V: 1, Batch: assistantwire.HealthArchiveBatchID(id),
		Stream:  assistantwire.HealthArchiveStream{Install: assistantwire.HealthArchiveStreamID(stream), TimeZone: "Europe/Berlin", DeviceModel: "iPhone17,1"},
		Trigger: assistantwire.HealthArchiveTriggerForeground, Of: "heart_rate", Class: assistantwire.HealthArchiveKindQuantity,
		Generation: gen, Phase: assistantwire.HealthArchiveBackfill,
		Sources: []assistantwire.HealthArchiveSource{{BundleID: "com.apple.health.example", Name: "Apple Watch", Version: "11.1"}},
		Devices: []assistantwire.HealthArchiveDevice{{Name: "Apple Watch", Model: "Watch", Hardware: "Watch7,1", ProductType: "Watch7,1"}},
		Samples: samples}
	for _, o := range opts {
		o(&b)
	}
	return b
}

func complete(b *assistantwire.HealthArchiveBatch) { b.Complete = true }

func archiveWrite(t *testing.T, d *DB, b assistantwire.HealthArchiveBatch) assistantwire.HealthArchiveBatchResult {
	t.Helper()
	res, err := d.HealthArchiveWrite(context.Background(), b, archiveNow)
	if err != nil {
		t.Fatalf("write %s: %v", b.Batch, err)
	}
	return res
}

func archiveAll(t *testing.T, d *DB) []assistantwire.HealthArchiveSample {
	t.Helper()
	page, err := d.HealthArchiveChanges(context.Background(), 0, 2000, nil)
	if err != nil || page.HasMore {
		t.Fatalf("changes: %+v %v", page, err)
	}
	return page.Changes
}

func TestHealthArchiveMigrationIsManagerOnlyAndRerunnable(t *testing.T) {
	files, err := fs.Glob(migrations, "migrations/manager/*_health_archive.sql")
	if err != nil || len(files) != 1 {
		t.Fatalf("migration: %v %v", files, err)
	}
	for _, table := range []string{"health_archive_samples", "health_archive_streams", "health_archive_batches", "health_archive_progress"} {
		if !slices.Contains(ManagerTables(), table) || slices.Contains(HubTables(), table) {
			t.Fatalf("%s belongs only to the manager's migration set", table)
		}
	}
	sql, err := migrations.ReadFile(files[0])
	if err != nil {
		t.Fatal(err)
	}
	d, ctx := open(t), context.Background()
	archiveWrite(t, d, archiveBatch("6f0c0000-0000-4000-8000-000000000001", "s1", 0, []assistantwire.HealthArchiveUploadSample{archiveSample(1, 60)}))
	// Applied again over a migrated database with rows: nothing changes and nothing fails.
	if _, err := d.pool.Exec(ctx, string(sql)); err != nil {
		t.Fatalf("rerun: %v", err)
	}
	if rows := archiveAll(t, d); len(rows) != 1 {
		t.Fatalf("rerun changed the rows: %+v", rows)
	}
	// A drill on a fresh schema: applied inside a transaction that rolls back leaves no trace.
	tx, err := d.pool.Begin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := tx.Exec(ctx, `CREATE SCHEMA health_archive_drill; SET LOCAL search_path TO health_archive_drill`); err != nil {
		t.Fatal(err)
	}
	if _, err := tx.Exec(ctx, string(sql)); err != nil {
		t.Fatalf("drill: %v", err)
	}
	if _, err := tx.Exec(ctx, string(sql)); err != nil {
		t.Fatalf("drill rerun: %v", err)
	}
	if err := tx.Rollback(ctx); err != nil {
		t.Fatal(err)
	}
	var n int
	if err := d.pool.QueryRow(ctx, `SELECT count(*) FROM pg_namespace WHERE nspname = 'health_archive_drill'`).Scan(&n); err != nil || n != 0 {
		t.Fatalf("rollback left the drill schema: %d %v", n, err)
	}
}

func TestHealthArchiveDedupesByUUIDAndReplaysBatches(t *testing.T) {
	d, ctx := open(t), context.Background()
	b := archiveBatch("6f0c0000-0000-4000-8000-000000000001", "s1", 0, []assistantwire.HealthArchiveUploadSample{archiveSample(1, 60), archiveSample(2, 61)})
	first := archiveWrite(t, d, b)
	if first.Inserted != 2 || first.Duplicate || first.SeqMax <= 0 || first.Reconcile != assistantwire.HealthArchiveReconcileNone {
		t.Fatalf("first: %+v", first)
	}
	again := archiveWrite(t, d, b)
	if !again.Duplicate || again.Inserted != 2 || again.SeqMax != first.SeqMax {
		t.Fatalf("a retried batch returns its first answer: %+v", again)
	}
	status, ok, err := d.HealthArchiveBatchStatus(ctx, b.Batch)
	if err != nil || !ok || status.Inserted != 2 || status.Stream != "s1" || status.Of != "heart_rate" || !status.ReceivedAt.Time().Equal(archiveNow) {
		t.Fatalf("batch status: %+v %v %v", status, ok, err)
	}
	if _, ok, err := d.HealthArchiveBatchStatus(ctx, "unknown"); ok || err != nil {
		t.Fatalf("unknown batch: %v %v", ok, err)
	}
	// The same samples in a new batch: no new sequence numbers.
	same := archiveWrite(t, d, archiveBatch("6f0c0000-0000-4000-8000-000000000002", "s1", 0, []assistantwire.HealthArchiveUploadSample{archiveSample(1, 60), archiveSample(2, 61)}))
	if same.Unchanged != 2 || same.Inserted != 0 || same.SeqMax != first.SeqMax {
		t.Fatalf("unchanged re-upload: %+v", same)
	}
	// Different content for one uuid: a revision and a new seq.
	rev := archiveWrite(t, d, archiveBatch("6f0c0000-0000-4000-8000-000000000003", "s1", 0, []assistantwire.HealthArchiveUploadSample{archiveSample(1, 62)}))
	if rev.Revised != 1 || rev.SeqMax != first.SeqMax+1 {
		t.Fatalf("revision: %+v", rev)
	}
	rows := archiveAll(t, d)
	if len(rows) != 2 || rows[1].UUID != archiveUUID(1) || rows[1].Revision != 2 || *rows[1].Value != 62 {
		t.Fatalf("latest state: %+v", rows)
	}
	s := rows[0]
	if s.Op != assistantwire.HealthArchiveUpsert || s.Of != "heart_rate" || s.Class != "quantity" || s.Unit != "count/min" ||
		s.SourceBundle != "com.apple.health.example" || s.SourceName != "Apple Watch" || s.SourceVer != "11.1" ||
		s.Device != (assistantwire.HealthArchiveDevice{Name: "Apple Watch", Model: "Watch", Hardware: "Watch7,1", ProductType: "Watch7,1"}) ||
		s.TZ != "Europe/Berlin" || s.TZSource != assistantwire.HealthArchiveTZFromStream || s.Stream != "s1" ||
		string(s.Metadata) != `{"HKWasUserEntered":false,"HKMetadataKeyHeartRateMotionContext":1}` {
		t.Fatalf("stored sample: %+v", s)
	}
}

func TestHealthArchiveKeepsRawValuesAndEveryClass(t *testing.T) {
	d := open(t)
	sleep := archiveSample(10, 3)
	sleep.Unit, sleep.ValueLabel, sleep.TZ = "", "asleepCore", "Asia/Tokyo"
	sleep.Metadata = assistantwire.HealthArchiveMetadata(`{"HKTimeZone":"Asia/Tokyo","b":1.50,"a":[1,2]}`)
	spo2 := archiveSample(11, 0.97)
	spo2.Unit = "%"
	workout := archiveSample(12, 0)
	workout.Value, workout.Unit = nil, ""
	workout.Extra = assistantwire.HealthArchiveExtra(`{"activity_type":37,"duration_s":1800.5}`)
	workout.Associations = []assistantwire.HealthArchiveAssociation{{UUID: archiveUUID(11), Of: "oxygen_saturation"}}
	archiveWrite(t, d, archiveBatch("b-sleep", "s1", 0, []assistantwire.HealthArchiveUploadSample{sleep}, func(b *assistantwire.HealthArchiveBatch) {
		b.Of, b.Class = "sleep_analysis", assistantwire.HealthArchiveKindCategory
	}))
	archiveWrite(t, d, archiveBatch("b-spo2", "s1", 0, []assistantwire.HealthArchiveUploadSample{spo2}, func(b *assistantwire.HealthArchiveBatch) {
		b.Of = "oxygen_saturation"
	}))
	archiveWrite(t, d, archiveBatch("b-workout", "s1", 0, []assistantwire.HealthArchiveUploadSample{workout}, func(b *assistantwire.HealthArchiveBatch) {
		b.Of, b.Class, b.Sources, b.Devices = "a_type_from_a_later_ios", "a_later_class", nil, nil
	}))
	rows := archiveAll(t, d)
	if len(rows) != 3 {
		t.Fatalf("rows: %+v", rows)
	}
	if r := rows[0]; *r.Value != 3 || r.ValueLabel != "asleepCore" || r.TZ != "Asia/Tokyo" || r.TZSource != assistantwire.HealthArchiveTZFromSample ||
		string(r.Metadata) != `{"HKTimeZone":"Asia/Tokyo","b":1.50,"a":[1,2]}` {
		t.Fatalf("sleep stage and metadata must be kept verbatim: %+v %s", r, r.Metadata)
	}
	if r := rows[1]; *r.Value != 0.97 || r.Unit != "%" {
		t.Fatalf("a percent stays HealthKit's 0-1 fraction: %+v", r)
	}
	if r := rows[2]; r.Value != nil || r.Of != "a_type_from_a_later_ios" || r.Class != "a_later_class" || string(r.Extra) != `{"activity_type":37,"duration_s":1800.5}` ||
		len(r.Associations) != 1 || r.Associations[0].UUID != archiveUUID(11) || r.SourceBundle != "" || r.Device != (assistantwire.HealthArchiveDevice{}) {
		t.Fatalf("workout: %+v", r)
	}
	b, _ := json.Marshal(rows[0])
	if !strings.Contains(string(b), `"start":"2026-11-27T00:10:00.000Z"`) {
		t.Fatalf("UTC with milliseconds: %s", b)
	}
}

func TestHealthArchiveTombstonesArePermanent(t *testing.T) {
	d := open(t)
	archiveWrite(t, d, archiveBatch("b1", "s1", 0, []assistantwire.HealthArchiveUploadSample{archiveSample(1, 60), archiveSample(2, 61)}))
	del := archiveWrite(t, d, archiveBatch("b2", "s1", 0, nil, func(b *assistantwire.HealthArchiveBatch) {
		b.Phase = assistantwire.HealthArchiveIncremental
		b.Deleted = []assistantwire.HealthArchiveSampleUUID{archiveUUID(1), archiveUUID(3)} // 3: deleted before it arrives
	}))
	if del.Deleted != 2 {
		t.Fatalf("deleted: %+v", del)
	}
	again := archiveWrite(t, d, archiveBatch("b3", "s1", 0, []assistantwire.HealthArchiveUploadSample{archiveSample(1, 60), archiveSample(3, 1)}, func(b *assistantwire.HealthArchiveBatch) {
		b.Deleted = []assistantwire.HealthArchiveSampleUUID{archiveUUID(1)}
	}))
	if again.Inserted != 0 || again.Revived != 0 || again.Deleted != 0 || again.SeqMax != del.SeqMax {
		t.Fatalf("a HealthKit deletion is never revived: %+v", again)
	}
	rows := archiveAll(t, d)
	byID := map[assistantwire.HealthArchiveSampleUUID]assistantwire.HealthArchiveSample{}
	for _, r := range rows {
		byID[r.UUID] = r
	}
	if r := byID[archiveUUID(1)]; r.Op != assistantwire.HealthArchiveDelete || r.Reason != assistantwire.HealthArchiveDeletedByHealthKit || r.DeletedAt.IsZero() || r.Unit != "count/min" {
		t.Fatalf("tombstone keeps the sample's last state: %+v", r)
	}
	if r := byID[archiveUUID(3)]; r.Op != assistantwire.HealthArchiveDelete || r.Of != "heart_rate" || !r.Start.IsZero() {
		t.Fatalf("tombstone before insert: %+v", r)
	}
	if r := byID[archiveUUID(2)]; r.Op != assistantwire.HealthArchiveUpsert {
		t.Fatalf("live: %+v", r)
	}
}

func archiveRound(n, from int) []assistantwire.HealthArchiveUploadSample {
	var out []assistantwire.HealthArchiveUploadSample
	for i := from; i < from+n; i++ {
		out = append(out, archiveSample(i, float64(60+i%20)))
	}
	return out
}

func TestHealthArchiveReconcileSweepsWhatAFullReReadMissed(t *testing.T) {
	d, ctx := open(t), context.Background()
	first := archiveWrite(t, d, archiveBatch("b1", "install-a", 0, archiveRound(10, 0), complete))
	if first.Reconcile != assistantwire.HealthArchiveReconcileSwept || first.Swept != 0 {
		t.Fatalf("a first complete round sweeps nothing: %+v", first)
	}
	// A reinstall re-reads the type: 8 of the 10 are still in HealthKit, and one new sample.
	archiveWrite(t, d, archiveBatch("b2", "install-b", 0, archiveRound(6, 0)))
	res := archiveWrite(t, d, archiveBatch("b3", "install-b", 0, archiveRound(3, 6), complete))
	if res.Reconcile != assistantwire.HealthArchiveReconcileSwept || res.Swept != 1 {
		t.Fatalf("the sample the re-read missed is swept: %+v", res)
	}
	rows := archiveAll(t, d)
	last := rows[len(rows)-1]
	if last.UUID != archiveUUID(9) || last.Op != assistantwire.HealthArchiveDelete || last.Reason != assistantwire.HealthArchiveDeletedByReconcile {
		t.Fatalf("swept row: %+v", last)
	}
	// It reappears later (it was there after all): revived with a higher revision.
	back := archiveWrite(t, d, archiveBatch("b4", "install-b", 0, archiveRound(1, 9), func(b *assistantwire.HealthArchiveBatch) { b.Phase = assistantwire.HealthArchiveIncremental }))
	if back.Revived != 1 {
		t.Fatalf("revive: %+v", back)
	}
	rows = archiveAll(t, d)
	if r := rows[len(rows)-1]; r.UUID != archiveUUID(9) || r.Op != assistantwire.HealthArchiveUpsert || r.Revision != 2 {
		t.Fatalf("revived: %+v", r)
	}
	st, err := d.HealthArchiveStatus(ctx)
	if err != nil || st.Live != 10 || st.Deleted != 0 || len(st.Streams) != 2 || len(st.Types) != 1 || st.Types[0].Live != 10 {
		t.Fatalf("status: %+v %v", st, err)
	}
	p := st.Streams[1].Types[0]
	if st.Streams[1].Stream != "install-b" || p.Phase != assistantwire.HealthArchiveIncremental || p.Reconcile != assistantwire.HealthArchiveReconcileSwept || p.CompleteAt.IsZero() || p.Samples != 10 {
		t.Fatalf("progress: %+v", p)
	}
}

func TestHealthArchiveReconcileIsHeldBelowHalfOrAtZero(t *testing.T) {
	for _, tc := range []struct {
		name  string
		round int
	}{{"zero rows (read access revoked)", 0}, {"fewer than half", 4}} {
		t.Run(tc.name, func(t *testing.T) {
			d, ctx := open(t), context.Background()
			archiveWrite(t, d, archiveBatch("b1", "install-a", 0, archiveRound(10, 0), complete))
			res := archiveWrite(t, d, archiveBatch("b2", "install-b", 0, archiveRound(tc.round, 0), complete))
			if res.Reconcile != assistantwire.HealthArchiveReconcileHeld || res.Swept != 0 {
				t.Fatalf("held: %+v", res)
			}
			st, err := d.HealthArchiveStatus(ctx)
			if err != nil || st.Live != 10 || st.Deleted != 0 {
				t.Fatalf("history must survive: %+v %v", st, err)
			}
			if p := st.Streams[1].Types[0]; p.Reconcile != assistantwire.HealthArchiveReconcileHeld {
				t.Fatalf("status reports held: %+v", p)
			}
		})
	}
	if !HealthArchiveSweepAllowed(5, 10) || HealthArchiveSweepAllowed(4, 9) || HealthArchiveSweepAllowed(0, 0) || !HealthArchiveSweepAllowed(1, 1) {
		t.Fatal("guard")
	}
}

func TestHealthArchiveChangesPagingFilterAndSamples(t *testing.T) {
	d, ctx := open(t), context.Background()
	archiveWrite(t, d, archiveBatch("b1", "s1", 0, archiveRound(5, 0)))
	archiveWrite(t, d, archiveBatch("b2", "s1", 0, []assistantwire.HealthArchiveUploadSample{archiveSample(100, 0.5)}, func(b *assistantwire.HealthArchiveBatch) {
		b.Of = "body_fat_percentage"
	}))
	page, err := d.HealthArchiveChanges(ctx, 0, 2, nil)
	if err != nil || len(page.Changes) != 2 || !page.HasMore || page.Next != strconv.FormatInt(int64(page.Changes[1].Seq), 10) || page.HighWater == "0" {
		t.Fatalf("page: %+v %v", page, err)
	}
	var seqs []assistantwire.HealthArchiveSeq
	after := assistantwire.HealthArchiveSeq(0)
	for {
		p, err := d.HealthArchiveChanges(ctx, after, 2, nil)
		if err != nil {
			t.Fatal(err)
		}
		for _, c := range p.Changes {
			seqs = append(seqs, c.Seq)
		}
		n, _ := strconv.ParseInt(p.Next, 10, 64)
		after = assistantwire.HealthArchiveSeq(n)
		if !p.HasMore {
			break
		}
	}
	if len(seqs) != 6 || !slices.IsSorted(seqs) {
		t.Fatalf("seqs: %v", seqs)
	}
	only, err := d.HealthArchiveChanges(ctx, 0, 10, []assistantwire.HealthArchiveSampleType{"body_fat_percentage"})
	if err != nil || len(only.Changes) != 1 || only.HasMore || only.Next != only.HighWater {
		t.Fatalf("filtered: %+v %v", only, err)
	}
	// Samples of a type by start, keyset paged, with a time window.
	q := assistantwire.HealthArchiveSampleQuery{Of: "heart_rate", Limit: 2, From: time.Date(2026, 11, 27, 0, 1, 0, 0, time.UTC)}
	var got []assistantwire.HealthArchiveSampleUUID
	for {
		p, err := d.HealthArchiveSamples(ctx, q)
		if err != nil {
			t.Fatal(err)
		}
		for _, s := range p.Samples {
			got = append(got, s.UUID)
		}
		if !p.HasMore {
			break
		}
		q.Cursor = p.NextCursor
	}
	if want := []assistantwire.HealthArchiveSampleUUID{archiveUUID(1), archiveUUID(2), archiveUUID(3), archiveUUID(4)}; !slices.Equal(got, want) {
		t.Fatalf("samples: %v", got)
	}
	if _, err := d.HealthArchiveSamples(ctx, assistantwire.HealthArchiveSampleQuery{Of: "heart_rate", Limit: 2, Cursor: "!!"}); err != ErrHealthArchiveCursor {
		t.Fatalf("bad cursor: %v", err)
	}
	archiveWrite(t, d, archiveBatch("b3", "s1", 0, nil, func(b *assistantwire.HealthArchiveBatch) {
		b.Deleted = []assistantwire.HealthArchiveSampleUUID{archiveUUID(0)}
	}))
	live, _ := d.HealthArchiveSamples(ctx, assistantwire.HealthArchiveSampleQuery{Of: "heart_rate", Limit: 10})
	all, _ := d.HealthArchiveSamples(ctx, assistantwire.HealthArchiveSampleQuery{Of: "heart_rate", Limit: 10, IncludeDeleted: true})
	if len(live.Samples) != 4 || len(all.Samples) != 5 {
		t.Fatalf("include_deleted: %d %d", len(live.Samples), len(all.Samples))
	}
}

// TestHealthArchiveFailedBatchRollsBack: a batch the database refuses leaves no sample, receipt or sequence behind.
func TestHealthArchiveFailedBatchRollsBack(t *testing.T) {
	d, ctx := open(t), context.Background()
	before := archiveWrite(t, d, archiveBatch("b1", "s1", 0, archiveRound(1, 0)))
	bad := archiveSample(5, 1)
	bad.Metadata = assistantwire.HealthArchiveMetadata(`{not json`) // the json column refuses it
	if _, err := d.HealthArchiveWrite(ctx, archiveBatch("b2", "s1", 0, []assistantwire.HealthArchiveUploadSample{archiveSample(4, 1), bad}), archiveNow); err == nil {
		t.Fatal("bad batch accepted")
	}
	if _, ok, _ := d.HealthArchiveBatchStatus(ctx, "b2"); ok {
		t.Fatal("receipt of a failed batch")
	}
	rows := archiveAll(t, d)
	if len(rows) != 1 {
		t.Fatalf("rolled back rows: %+v", rows)
	}
	next := archiveWrite(t, d, archiveBatch("b3", "s1", 0, archiveRound(1, 7)))
	if next.Inserted != 1 || next.SeqMax <= before.SeqMax {
		t.Fatalf("after rollback: %+v", next)
	}
}

// TestHealthArchiveCursorNeverSkipsConcurrentCommits: writers on several connections, a reader following the cursor at
// the same time. Every sample is read, and sequence numbers only rise across pages.
func TestHealthArchiveCursorNeverSkipsConcurrentCommits(t *testing.T) {
	d, ctx := open(t), context.Background()
	const writers, batches, per = 6, 8, 25
	var wg sync.WaitGroup
	errs := make(chan error, writers)
	for w := range writers {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for b := range batches {
				base := (w*batches + b) * per
				batch := archiveBatch(fmt.Sprintf("w%d-b%d", w, b), fmt.Sprintf("s%d", w), 0, archiveRound(per, base))
				if _, err := d.HealthArchiveWrite(ctx, batch, archiveNow); err != nil {
					errs <- err
					return
				}
			}
		}()
	}
	done := make(chan struct{})
	go func() { wg.Wait(); close(done) }()
	seen := map[assistantwire.HealthArchiveSampleUUID]bool{}
	after, last := assistantwire.HealthArchiveSeq(0), assistantwire.HealthArchiveSeq(0)
	finished := false
	for {
		select {
		case <-done:
			finished = true
		default:
		}
		p, err := d.HealthArchiveChanges(ctx, after, 7, nil)
		if err != nil {
			t.Fatal(err)
		}
		for _, c := range p.Changes {
			if c.Seq <= last {
				t.Fatalf("seq went back: %d after %d", c.Seq, last)
			}
			last = c.Seq
			seen[c.UUID] = true
		}
		n, _ := strconv.ParseInt(p.Next, 10, 64)
		after = assistantwire.HealthArchiveSeq(n)
		if finished && !p.HasMore {
			break
		}
	}
	close(errs)
	for err := range errs {
		t.Fatal(err)
	}
	if len(seen) != writers*batches*per {
		t.Fatalf("the cursor reader saw %d of %d samples", len(seen), writers*batches*per)
	}
}

// TestHealthArchiveWritersTakeTheLock pins the transaction lock every writer takes before nextval.
func TestHealthArchiveWritersTakeTheLock(t *testing.T) {
	d, ctx := open(t), context.Background()
	tx, err := d.pool.Begin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = tx.Rollback(ctx) }()
	if _, err := tx.Exec(ctx, healthArchiveLock); err != nil {
		t.Fatal(err)
	}
	wrote := make(chan error, 1)
	go func() {
		_, err := d.HealthArchiveWrite(ctx, archiveBatch("b1", "s1", 0, archiveRound(1, 0)), archiveNow)
		wrote <- err
	}()
	select {
	case err := <-wrote:
		t.Fatalf("a writer went past a held lock: %v", err)
	case <-time.After(300 * time.Millisecond):
	}
	if err := tx.Rollback(ctx); err != nil {
		t.Fatal(err)
	}
	select {
	case err := <-wrote:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("the writer never got the lock")
	}
}
