package archguard

import (
	"go/ast"
	"go/parser"
	"go/token"
	"io/fs"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

// dbTxBoundaryViolation describes one structural R1/R2 transaction-boundary violation (#18578).
type dbTxBoundaryViolation struct {
	Rule string
	File string
	Line int
	Msg  string
}

var bannedReentrantSymbols = []string{
	"WithConversationEpoch",
	"WithDrainedConversationEpoch",
	"WithTodoRecoverySweep",
	"WithExternalInboxSweep",
}

// checkDBTxBoundaryAST enforces the #18578 structural rules over parsed Go files:
//   - db-tx-callback-no-tx (R2): an exported With* function/method that starts a transaction
//     must not invoke a callback parameter whose signature omits pgx.Tx.
//   - db-pure-callback-no-ctx (R2): a transaction-bearing function/method that invokes a
//     non-tx callback (e.g. a pure in-memory guard) must not pass or accept context.Context
//     in that callback signature.
//   - db-rows-callback (R1): a function/method must not invoke a callback parameter while
//     iterating an open pgx.Rows (`for rows.Next()`).
//   - db-banned-symbol: removed legacy re-entrant lock wrappers must never reappear.
func checkDBTxBoundaryAST(fset *token.FileSet, files map[string]*ast.File) []dbTxBoundaryViolation {
	var out []dbTxBoundaryViolation
	names := make([]string, 0, len(files))
	for name := range files {
		names = append(names, name)
	}
	slices.Sort(names)

	for _, name := range names {
		f := files[name]
		for _, decl := range f.Decls {
			fn, ok := decl.(*ast.FuncDecl)
			if !ok || fn.Body == nil || fn.Type == nil {
				continue
			}
			// Rule 4: banned historical symbol names.
			for _, banned := range bannedReentrantSymbols {
				if fn.Name.Name == banned {
					pos := fset.Position(fn.Pos())
					out = append(out, dbTxBoundaryViolation{
						Rule: "db-banned-symbol",
						File: name,
						Line: pos.Line,
						Msg:  "banned re-entrant transaction wrapper " + banned + " must not be reintroduced (#18578)",
					})
				}
			}

			cbParams := funcCallbackParams(fn.Type)
			if len(cbParams) == 0 {
				continue
			}

			// Rule 3: invoking a callback parameter inside `for <rows>.Next()`.
			ast.Inspect(fn.Body, func(n ast.Node) bool {
				forStmt, ok := n.(*ast.ForStmt)
				if !ok || !isRowsNextCall(forStmt.Cond) {
					return true
				}
				ast.Inspect(forStmt.Body, func(inner ast.Node) bool {
					call, ok := inner.(*ast.CallExpr)
					if !ok {
						return true
					}
					if id, ok := call.Fun.(*ast.Ident); ok {
						if _, isCB := cbParams[id.Name]; isCB {
							pos := fset.Position(call.Pos())
							out = append(out, dbTxBoundaryViolation{
								Rule: "db-rows-callback",
								File: name,
								Line: pos.Line,
								Msg:  fn.Name.Name + " invokes callback " + id.Name + " while holding open pgx.Rows",
							})
						}
					}
					return true
				})
				return true
			})

			if !startsDBTransaction(fn.Body) {
				continue
			}

			for paramName, ft := range cbParams {
				if !callsIdent(fn.Body, paramName) {
					continue
				}
				hasTx := funcTypeHasParamMatching(ft, isPgxTxExpr)
				hasCtx := funcTypeHasParamMatching(ft, isContextExpr)

				// Rule 1: exported With* holding a transaction must pass pgx.Tx to its callback.
				if ast.IsExported(fn.Name.Name) && strings.HasPrefix(fn.Name.Name, "With") && !hasTx {
					pos := fset.Position(fn.Pos())
					out = append(out, dbTxBoundaryViolation{
						Rule: "db-tx-callback-no-tx",
						File: name,
						Line: pos.Line,
						Msg:  fn.Name.Name + " holds a DB transaction and invokes callback " + paramName + " without passing pgx.Tx (R2)",
					})
				}
				// Rule 2: non-tx callbacks invoked inside a transaction must never accept context.Context.
				if !hasTx && hasCtx {
					pos := fset.Position(fn.Pos())
					out = append(out, dbTxBoundaryViolation{
						Rule: "db-pure-callback-no-ctx",
						File: name,
						Line: pos.Line,
						Msg:  fn.Name.Name + " holds a DB transaction and invokes non-tx callback " + paramName + " that accepts context.Context (R2)",
					})
				}
			}
		}
	}
	return out
}

func funcCallbackParams(ft *ast.FuncType) map[string]*ast.FuncType {
	out := map[string]*ast.FuncType{}
	if ft.Params == nil {
		return out
	}
	for _, field := range ft.Params.List {
		sub, ok := field.Type.(*ast.FuncType)
		if !ok {
			continue
		}
		for _, id := range field.Names {
			out[id.Name] = sub
		}
	}
	return out
}

func funcTypeHasParamMatching(ft *ast.FuncType, match func(ast.Expr) bool) bool {
	if ft == nil || ft.Params == nil {
		return false
	}
	for _, field := range ft.Params.List {
		if match(field.Type) {
			return true
		}
	}
	return false
}

func isPgxTxExpr(expr ast.Expr) bool {
	sel, ok := expr.(*ast.SelectorExpr)
	if !ok {
		return false
	}
	id, ok := sel.X.(*ast.Ident)
	return ok && id.Name == "pgx" && sel.Sel.Name == "Tx"
}

func isContextExpr(expr ast.Expr) bool {
	sel, ok := expr.(*ast.SelectorExpr)
	if !ok {
		return false
	}
	id, ok := sel.X.(*ast.Ident)
	return ok && id.Name == "context" && sel.Sel.Name == "Context"
}

func isRowsNextCall(expr ast.Expr) bool {
	call, ok := expr.(*ast.CallExpr)
	if !ok {
		return false
	}
	sel, ok := call.Fun.(*ast.SelectorExpr)
	if !ok || sel.Sel.Name != "Next" {
		return false
	}
	id, ok := sel.X.(*ast.Ident)
	return ok && strings.Contains(strings.ToLower(id.Name), "row")
}

func startsDBTransaction(body *ast.BlockStmt) bool {
	found := false
	ast.Inspect(body, func(n ast.Node) bool {
		if found {
			return false
		}
		call, ok := n.(*ast.CallExpr)
		if !ok {
			return true
		}
		switch fun := call.Fun.(type) {
		case *ast.SelectorExpr:
			switch fun.Sel.Name {
			case "Begin", "BeginTx", "BeginFunc", "BeginTxFunc", "Transaction", "TransactionContext", "ReadSnapshot", "txFunc":
				found = true
				return false
			}
		case *ast.Ident:
			switch fun.Name {
			case "ReadSnapshot", "conversationTransaction":
				found = true
				return false
			}
		}
		return true
	})
	return found
}

func callsIdent(body *ast.BlockStmt, name string) bool {
	found := false
	ast.Inspect(body, func(n ast.Node) bool {
		if found {
			return false
		}
		call, ok := n.(*ast.CallExpr)
		if !ok {
			return true
		}
		if id, ok := call.Fun.(*ast.Ident); ok && id.Name == name {
			found = true
			return false
		}
		return true
	})
	return found
}

// TestDBTxBoundaryGuardProduction enforces R1/R2 across all production files in internal/db
// and internal/assistant/externalsourcestore, and verifies banned legacy symbols are absent
// across the entire server/internal tree.
func TestDBTxBoundaryGuardProduction(t *testing.T) {
	dirs := []string{
		filepath.Join("..", "db"),
		filepath.Join("..", "assistant", "externalsourcestore"),
	}
	fset := token.NewFileSet()
	files := map[string]*ast.File{}
	for _, dir := range dirs {
		entries, err := os.ReadDir(dir)
		if err != nil {
			t.Fatalf("read %s: %v", dir, err)
		}
		for _, e := range entries {
			if e.IsDir() || !strings.HasSuffix(e.Name(), ".go") || strings.HasSuffix(e.Name(), "_test.go") {
				continue
			}
			full := filepath.Join(dir, e.Name())
			parsed, err := parser.ParseFile(fset, full, nil, 0)
			if err != nil {
				t.Fatalf("parse %s: %v", full, err)
			}
			files[filepath.ToSlash(full)] = parsed
		}
	}

	violations := checkDBTxBoundaryAST(fset, files)
	for _, v := range violations {
		t.Errorf("[%s] %s:%d: %s", v.Rule, v.File, v.Line, v.Msg)
	}

	// Ensure banned re-entrant wrappers do not exist anywhere in server/internal production code.
	internalRoot := filepath.Join("..")
	err := filepath.WalkDir(internalRoot, func(path string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if d.IsDir() {
			if d.Name() == "testdata" {
				return filepath.SkipDir
			}
			return nil
		}
		if !strings.HasSuffix(path, ".go") || strings.HasSuffix(path, "_test.go") {
			return nil
		}
		raw, err := os.ReadFile(path)
		if err != nil {
			return err
		}
		text := string(raw)
		for _, sym := range bannedReentrantSymbols {
			if strings.Contains(text, sym) {
				t.Errorf("[db-banned-symbol] %s still references removed symbol %s", filepath.ToSlash(path), sym)
			}
		}
		return nil
	})
	if err != nil {
		t.Fatalf("walk server/internal: %v", err)
	}
}

// TestDBTxBoundaryGuardCatchesPlantedViolations proves with planted negative cases that every
// R1/R2 rule catches violations 100% deterministically while accepting compliant patterns.
func TestDBTxBoundaryGuardCatchesPlantedViolations(t *testing.T) {
	planted := map[string]string{
		"bad_with_no_tx.go": `package db
import (
	"context"
	"github.com/jackc/pgx/v5"
)
func (d *DB) WithLeakyLock(ctx context.Context, fn func() error) error {
	return d.Transaction(ctx, func(tx pgx.Tx) error { return fn() })
}
`,
		"bad_guard_with_ctx.go": `package db
import (
	"context"
	"github.com/jackc/pgx/v5"
)
func (d *DB) SaveWithCtxGuard(ctx context.Context, guard func(context.Context) error) error {
	return d.Transaction(ctx, func(tx pgx.Tx) error { return guard(ctx) })
}
`,
		"bad_rows_callback.go": `package db
import "context"
func (d *DB) StreamItems(ctx context.Context, each func([]byte) error) error {
	rows, err := d.pool.Query(ctx, "SELECT data FROM t")
	if err != nil { return err }
	defer rows.Close()
	for rows.Next() {
		if err := each(rows.RawValues()[0]); err != nil { return err }
	}
	return rows.Err()
}
`,
		"bad_banned_name.go": `package db
import "context"
func (d *DB) WithTodoRecoverySweep(ctx context.Context, fn func() error) error { return fn() }
`,
		"good_compliant.go": `package db
import (
	"bytes"
	"context"
	"github.com/jackc/pgx/v5"
)
func (d *DB) WithProperTx(ctx context.Context, fn func(pgx.Tx) error) error {
	return d.Transaction(ctx, func(tx pgx.Tx) error { return fn(tx) })
}
func (d *DB) SafeOwnedItems(ctx context.Context, each func([]byte) error) error {
	rows, err := d.pool.Query(ctx, "SELECT data FROM t")
	if err != nil { return err }
	var out [][]byte
	for rows.Next() {
		out = append(out, bytes.Clone(rows.RawValues()[0]))
	}
	rows.Close()
	for _, b := range out {
		if err := each(b); err != nil { return err }
	}
	return nil
}
`,
	}

	fset := token.NewFileSet()
	parsed := map[string]*ast.File{}
	for name, src := range planted {
		f, err := parser.ParseFile(fset, name, src, 0)
		if err != nil {
			t.Fatalf("parse planted %s: %v", name, err)
		}
		parsed[name] = f
	}

	got := checkDBTxBoundaryAST(fset, parsed)
	want := map[string]bool{
		"db-tx-callback-no-tx@bad_with_no_tx.go":        false,
		"db-pure-callback-no-ctx@bad_guard_with_ctx.go": false,
		"db-rows-callback@bad_rows_callback.go":         false,
		"db-banned-symbol@bad_banned_name.go":           false,
	}
	for _, v := range got {
		key := v.Rule + "@" + v.File
		if _, expected := want[key]; !expected {
			t.Errorf("unexpected finding (false positive): %s (line %d: %s)", key, v.Line, v.Msg)
			continue
		}
		want[key] = true
	}
	for key, seen := range want {
		if !seen {
			t.Errorf("planted violation %s was NOT caught", key)
		}
	}
}
