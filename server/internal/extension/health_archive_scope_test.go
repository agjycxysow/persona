package extension

import (
	"slices"
	"testing"

	"github.com/nwverse/persona/server/internal/i18n"
)

// TestHealthArchiveReadIsGrantedByNameOnly: health.archive.read is a scope an extension names, never part of a token
// of every scope, and the install screen says it in every language.
func TestHealthArchiveReadIsGrantedByNameOnly(t *testing.T) {
	if !slices.Contains(HubScopes, ScopeHealthArchiveRead) || InEveryScope(ScopeHealthArchiveRead) || slices.Contains(EveryScope(), ScopeHealthArchiveRead) {
		t.Fatal("health.archive.read must be a hub scope granted by name only")
	}
	for _, l := range []i18n.Lang{i18n.En, i18n.ZhHans, i18n.Ja} {
		if title, ok := ScopeTitleIn(l, ScopeHealthArchiveRead); !ok || title == "" || title == "scope_health_archive_read" {
			t.Errorf("%s: title %q %v", l, title, ok)
		}
	}
}
