package mergetrain

import (
	"go/parser"
	"go/token"
	"path/filepath"
	"reflect"
	"slices"
	"strconv"
	"strings"
	"testing"
	"time"
)

// TestMergeTrainStaysPure guards the queue projection against accidental IO and dependencies.
func TestMergeTrainStaysPure(t *testing.T) {
	allowed := []string{"cmp", "net/url", "slices", "strconv", "strings", "time"}
	files, err := filepath.Glob("*.go")
	if err != nil {
		t.Fatal(err)
	}
	if len(files) == 0 {
		t.Fatal("expected non-empty Go source files in mergetrain package")
	}
	fset := token.NewFileSet()
	for _, name := range files {
		if strings.HasSuffix(name, "_test.go") {
			continue
		}
		f, err := parser.ParseFile(fset, name, nil, parser.SkipObjectResolution)
		if err != nil {
			t.Fatal(err)
		}
		for _, imp := range f.Imports {
			p, _ := strconv.Unquote(imp.Path.Value)
			if !slices.Contains(allowed, p) {
				t.Errorf("%s imports %s: mergetrain package must stay pure (allowed: %v)", name, p, allowed)
			}
		}
	}
}

func TestProjectKeepsFIFOAcrossRepositories(t *testing.T) {
	at := time.Unix(100, 0)
	a := Entry{TodoID: "shared", RepoKey: "github.com/example/api", PRURL: "https://github.com/example/api/pull/9",
		QueuedAt: at, ChecksGreen: true}
	b := Entry{TodoID: "shared", RepoKey: a.RepoKey, PRURL: "https://github.com/example/api/pull/1",
		QueuedAt: at.Add(time.Second), Approved: true, ChecksGreen: true}
	c := Entry{TodoID: "other", RepoKey: "github.com/example/web", PRURL: "https://github.com/example/web/pull/210",
		QueuedAt: at.Add(2 * time.Second)}
	duplicate := b
	duplicate.TodoID = "duplicate"
	duplicate.QueuedAt = at.Add(3 * time.Second)
	entries := []Entry{c, b, duplicate, a}
	want := Project(entries)
	if len(want.Repos) != 2 || want.Repos[0].Head.PRURL != a.PRURL || want.Repos[0].Head.State != StateAwaitingApproval ||
		len(want.Repos[0].Queue) != 1 || want.Repos[0].Queue[0].PRURL != b.PRURL || want.Repos[0].Queue[0].State != StateQueued ||
		want.Repos[1].Head.PRURL != c.PRURL || want.Repos[1].Head.State != StateActive {
		t.Fatalf("unexpected queue projection: %+v", want.Repos)
	}
	slices.Reverse(entries)
	if got := Project(entries); !reflect.DeepEqual(got, want) {
		t.Fatalf("input order changed the queue: %+v", got.Repos)
	}
	if got, ok := Project([]Entry{b, c}).Head(a.RepoKey); !ok || got.PRURL != b.PRURL || got.State != StateActive {
		t.Fatalf("projected head after its predecessor left: %+v", got)
	}
}

func TestParsePRURLCanonicalIdentity(t *testing.T) {
	for _, tc := range []struct {
		raw, repo, canonical string
		number               int
	}{
		{"https://GitHub.com/Example/Repo/pull/10/files?x=1", "github.com/example/repo", "https://github.com/example/repo/pull/10", 10},
		{"https://gitlab.example.com/team/repo/merge_requests/3/", "gitlab.example.com/team/repo", "https://gitlab.example.com/team/repo/-/merge_requests/3", 3},
	} {
		repo, number, url, ok := ParsePRURL(tc.raw)
		if !ok || repo != tc.repo || url != tc.canonical || number != tc.number {
			t.Errorf("ParsePRURL(%q) = %q, %d, %q, %v", tc.raw, repo, number, url, ok)
		}
	}
	for _, url := range []string{"", "https://github.com/example/repo/issues/1", "https://github.com/example/repo/pull/0"} {
		if _, _, _, ok := ParsePRURL(url); ok {
			t.Errorf("matched non-PR URL %q", url)
		}
	}
}
