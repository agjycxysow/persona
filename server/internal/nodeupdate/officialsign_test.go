package nodeupdate

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"testing"
)

func TestOfficialSignaturePreservedWithoutResigning(t *testing.T) {
	oldReq, oldVerify := officialRequirement, officialVerify
	t.Cleanup(func() { officialRequirement, officialVerify = oldReq, oldVerify })
	officialRequirement = func(context.Context, string) ([]byte, error) {
		return []byte(`designated => identifier "com.nwverse.personad" and anchor apple generic and certificate leaf[subject.OU] = "TEAM"`), nil
	}
	officialVerify = func(context.Context, string) error { return nil }
	m, data, logs := signingManager(t, &fakeSigner{})
	id := receive(t, m, data, spec(data, "next"))
	if _, err := m.Commit(context.Background(), id, nil); err != nil {
		t.Fatal(err)
	}
	// Only macOS has codesign: elsewhere OfficialSigned is false, so the update is signed as any other (#9796).
	if runtime.GOOS != "darwin" {
		if logs.has("keeps its official release signature") || !logs.has("installs signed with the certificate") {
			t.Fatalf("off macOS the update must be signed as usual: %q", logs.lines)
		}
		return
	}
	if !logs.has("keeps its official release signature") {
		t.Fatalf("preservation not logged: %q", logs.lines)
	}
}

func TestOfficialSignatureMustVerifyBeforePreservation(t *testing.T) {
	oldReq, oldVerify := officialRequirement, officialVerify
	t.Cleanup(func() { officialRequirement, officialVerify = oldReq, oldVerify })
	officialRequirement = func(context.Context, string) ([]byte, error) {
		return []byte(`designated => identifier "com.nwverse.personad" and anchor apple generic and certificate leaf[subject.OU] = "TEAM"`), nil
	}
	officialVerify = func(context.Context, string) error { return errors.New("broken signature") }
	if OfficialSigned(context.Background(), "/tmp/example") || preserveOfficial(context.Background(), "/tmp/example") {
		t.Fatal("accepted an invalid official signature")
	}
}

func TestAdHocIsNotAnOfficialSignature(t *testing.T) {
	oldReq := officialRequirement
	t.Cleanup(func() { officialRequirement = oldReq })
	officialRequirement = func(context.Context, string) ([]byte, error) {
		return []byte(`designated => cdhash H"1234"`), nil
	}
	if OfficialSigned(context.Background(), "/tmp/example") {
		t.Fatal("accepted ad-hoc cdhash as an official signature")
	}
}

func TestInAppBundleDetection(t *testing.T) {
	cases := []struct {
		path string
		want bool
	}{
		{"", false},
		{"/Users/example/.persona/bin/persona-node", false},
		{"/usr/local/bin/personad", false},
		{"/tmp/foo.app", false},
		{"/tmp/.app/persona-node", false},
		{"/Applications/Persona Link.app/Contents/Helpers/persona-node", true},
		{"/Users/example/Applications/Persona Link.app/Contents/MacOS/persona-node", true},
		{"/Applications/Persona.App/Contents/Helpers/persona-node", true},
		{"/Applications/Outer.app/Contents/Applications/Inner.app/Contents/MacOS/persona-node", true},
	}
	for _, tc := range cases {
		if got := inAppBundle(tc.path); got != tc.want {
			t.Errorf("inAppBundle(%q) = %v, want %v", tc.path, got, tc.want)
		}
	}
}

func TestMacLaunchdUpdateGuards(t *testing.T) {
	cert := func(context.Context, string) bool { return true }
	adhoc := func(context.Context, string) bool { return false }
	appExe := "/Applications/Persona Link.app/Contents/Helpers/persona-node"
	plainExe := "/Users/example/.persona/bin/persona-node"

	t.Run("capability-matrix", func(t *testing.T) {
		if got := macLaunchdUpdateReason(t.Context(), "darwin", true, appExe, &fakeSigner{}, true, cert); got != macAppBundleUpdate {
			t.Fatalf(".app bundle reason = %q, want %q", got, macAppBundleUpdate)
		}
		if got := macLaunchdUpdateReason(t.Context(), "darwin", false, appExe, nil, false, adhoc); got != "" {
			t.Fatalf("non-launchd .app bundle refused unexpectedly: %q", got)
		}
		if got := macLaunchdUpdateReason(t.Context(), "linux", true, appExe, nil, false, adhoc); got != "" {
			t.Fatalf("non-darwin refused unexpectedly: %q", got)
		}
		if got := macLaunchdUpdateReason(t.Context(), "darwin", true, plainExe, nil, false, adhoc); got != macLaunchdAdHocUpdate {
			t.Fatalf("ad-hoc launchd reason = %q, want %q", got, macLaunchdAdHocUpdate)
		}
		if got := macLaunchdUpdateReason(t.Context(), "darwin", true, plainExe, nil, true, adhoc); got != "" {
			t.Fatalf("ad-hoc opt-in refused unexpectedly: %q", got)
		}
		if got := macLaunchdUpdateReason(t.Context(), "darwin", true, plainExe, nil, false, cert); got != "" {
			t.Fatalf("officially signed launchd binary refused unexpectedly: %q", got)
		}
		if got := macLaunchdUpdateReason(t.Context(), "darwin", true, plainExe, &fakeSigner{}, false, adhoc); got != "" {
			t.Fatalf("configured signer launchd binary refused unexpectedly: %q", got)
		}
	})

	t.Run("stage-signature-guard", func(t *testing.T) {
		dir := t.TempDir()
		certStage := filepath.Join(dir, "cert-stage")
		adhocStage := filepath.Join(dir, "adhoc-stage")
		if err := os.WriteFile(certStage, trailer("cert"), 0o600); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(adhocStage, trailer("adhoc"), 0o600); err != nil {
			t.Fatal(err)
		}
		if err := macLaunchdStageAllowed(t.Context(), "darwin", true, nil, false, adhocStage, adhoc); err == nil || err.Error() != macLaunchdAdHocUpdate {
			t.Fatalf("ad-hoc stage allowed error = %v, want %q", err, macLaunchdAdHocUpdate)
		}
		if err := macLaunchdStageAllowed(t.Context(), "darwin", true, nil, true, adhocStage, adhoc); err != nil {
			t.Fatalf("ad-hoc stage opt-in failed: %v", err)
		}
		if err := macLaunchdStageAllowed(t.Context(), "darwin", true, nil, false, adhocStage, cert); err != nil {
			t.Fatalf("officially signed stage failed: %v", err)
		}
		if err := macLaunchdStageAllowed(t.Context(), "darwin", true, &fakeSigner{}, false, certStage, adhoc); err != nil {
			t.Fatalf("configured-signer cert stage failed: %v", err)
		}
		if err := macLaunchdStageAllowed(t.Context(), "darwin", true, &fakeSigner{}, false, adhocStage, adhoc); err == nil || err.Error() != macLaunchdAdHocUpdate {
			t.Fatalf("configured-signer ad-hoc fallback allowed error = %v, want %q", err, macLaunchdAdHocUpdate)
		}
		if err := macLaunchdStageAllowed(t.Context(), "darwin", true, &fakeSigner{}, true, adhocStage, adhoc); err != nil {
			t.Fatalf("configured-signer ad-hoc opt-in failed: %v", err)
		}
		if err := macLaunchdStageAllowed(t.Context(), "darwin", true, &fakeSigner{}, false, adhocStage, cert); err != nil {
			t.Fatalf("configured-signer official stage failed: %v", err)
		}
		if err := macLaunchdStageAllowed(t.Context(), "linux", true, nil, false, adhocStage, adhoc); err != nil {
			t.Fatalf("non-darwin stage failed: %v", err)
		}
	})
}

func TestMacLaunchdNewAndCommitBehavior(t *testing.T) {
	if runtime.GOOS != "darwin" {
		t.Skip("launchd codesign guards run on macOS")
	}
	old, next := fixtures(t)
	oldExeHook := currentExecutable
	oldReq, oldVerify := officialRequirement, officialVerify
	t.Cleanup(func() {
		currentExecutable = oldExeHook
		officialRequirement, officialVerify = oldReq, oldVerify
	})
	setOfficial := func(official bool) {
		if official {
			officialRequirement = func(context.Context, string) ([]byte, error) {
				return []byte(`designated => identifier "com.nwverse.personad" and anchor apple generic and certificate leaf[subject.OU] = "TEAM"`), nil
			}
			officialVerify = func(context.Context, string) error { return nil }
		} else {
			officialRequirement = func(context.Context, string) ([]byte, error) {
				return []byte(`designated => cdhash H"1234"`), nil
			}
			officialVerify = func(context.Context, string) error { return nil }
		}
	}

	t.Run("bundle-refusal-skips-write-probe", func(t *testing.T) {
		tmp := t.TempDir()
		bundleHelpers := filepath.Join(tmp, "Persona Link.app", "Contents", "Helpers")
		if err := os.MkdirAll(bundleHelpers, 0o755); err != nil {
			t.Fatal(err)
		}
		exe := filepath.Join(bundleHelpers, "persona-node")
		if err := copyFile(old, exe); err != nil {
			t.Fatal(err)
		}
		if err := os.Chmod(bundleHelpers, 0o555); err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = os.Chmod(bundleHelpers, 0o755) })
		currentExecutable = func() (string, error) { return exe, nil }
		t.Setenv("XPC_SERVICE_NAME", "com.persona.node")
		t.Setenv(allowAdHocMacUpdateEnv, "1")
		setOfficial(true)

		m := New("old", func(string) {}, Options{Signer: &fakeSigner{}})
		t.Cleanup(m.Close)
		if ok, reason := m.Capability(); ok || reason != macAppBundleUpdate {
			t.Fatalf("Capability() = (%v, %q), want (false, %q)", ok, reason, macAppBundleUpdate)
		}
		if m.SignInstalled(t.Context()) {
			t.Fatal("SignInstalled modified a bundle binary")
		}
	})

	t.Run("adhoc-refusal-and-opt-in-and-official-commit-guard", func(t *testing.T) {
		tmp := t.TempDir()
		exe := filepath.Join(tmp, "persona-node")
		if err := copyFile(old, exe); err != nil {
			t.Fatal(err)
		}
		currentExecutable = func() (string, error) { return exe, nil }
		t.Setenv("XPC_SERVICE_NAME", "com.persona.node")

		setOfficial(false)
		t.Setenv(allowAdHocMacUpdateEnv, "")
		refused := New("old", func(string) {}, Options{})
		t.Cleanup(refused.Close)
		if ok, reason := refused.Capability(); ok || reason != macLaunchdAdHocUpdate {
			t.Fatalf("ad-hoc launchd Capability() = (%v, %q), want (false, %q)", ok, reason, macLaunchdAdHocUpdate)
		}

		// With nodesign signer configured, ad-hoc base is still update-capable.
		withSigner := New("old", func(string) {}, Options{Signer: &fakeSigner{}})
		t.Cleanup(withSigner.Close)
		if ok, reason := withSigner.Capability(); !ok {
			t.Fatalf("signed launchd Capability() = (false, %q), want true", reason)
		}

		// Without launchd (--supervised), ad-hoc stays update-capable.
		t.Setenv("XPC_SERVICE_NAME", "")
		sup := New("old", func(string) {}, Options{Supervised: true})
		t.Cleanup(sup.Close)
		if ok, reason := sup.Capability(); !ok {
			t.Fatalf("supervised macOS Capability() = (false, %q), want true", reason)
		}

		// With explicit opt-in, ad-hoc launchd becomes update-capable.
		t.Setenv("XPC_SERVICE_NAME", "com.persona.node")
		t.Setenv(allowAdHocMacUpdateEnv, "1")
		optIn := New("old", func(string) {}, Options{})
		t.Cleanup(optIn.Close)
		if ok, reason := optIn.Capability(); !ok {
			t.Fatalf("opt-in ad-hoc launchd Capability() = (false, %q), want true", reason)
		}

		// An officially signed launchd binary enables updates, but rejects an ad-hoc uploaded stage unless opted in.
		setOfficial(true)
		t.Setenv(allowAdHocMacUpdateEnv, "")
		official := New("old", func(string) {}, Options{})
		t.Cleanup(official.Close)
		if ok, reason := official.Capability(); !ok {
			t.Fatalf("official launchd Capability() = (false, %q), want true", reason)
		}
		data, err := os.ReadFile(next)
		if err != nil {
			t.Fatal(err)
		}
		id := receive(t, official, data, spec(data, "next"))
		officialRequirement = func(context.Context, string) ([]byte, error) {
			return []byte(`designated => cdhash H"1234"`), nil
		}
		if _, err := official.Commit(t.Context(), id, nil); err == nil || err.Error() != macLaunchdAdHocUpdate {
			t.Fatalf("ad-hoc stage Commit() = %v, want %q", err, macLaunchdAdHocUpdate)
		}
	})

	t.Run("signer-fallback-refused-without-opt-in", func(t *testing.T) {
		tmp := t.TempDir()
		exe := filepath.Join(tmp, "persona-node")
		if err := copyFile(old, exe); err != nil {
			t.Fatal(err)
		}
		oldHash := hash(t, exe)
		currentExecutable = func() (string, error) { return exe, nil }
		t.Setenv("XPC_SERVICE_NAME", "com.persona.node")
		t.Setenv(allowAdHocMacUpdateEnv, "")
		setOfficial(false)

		m := New("old", func(string) {}, Options{
			Signer: &fakeSigner{certErr: errors.New("certificate unavailable")},
		})
		t.Cleanup(m.Close)
		if ok, reason := m.Capability(); !ok {
			t.Fatalf("Capability() = (false, %q), want true", reason)
		}
		data, err := os.ReadFile(next)
		if err != nil {
			t.Fatal(err)
		}
		id := receive(t, m, data, spec(data, "next"))
		if _, err := m.Commit(t.Context(), id, nil); err == nil || err.Error() != macLaunchdAdHocUpdate {
			t.Fatalf("signer ad-hoc fallback Commit() = %v, want %q", err, macLaunchdAdHocUpdate)
		}
		if hash(t, exe) != oldHash {
			t.Fatal("refused fallback altered installed executable")
		}
		if _, err := os.Stat(markerPath(exe)); !os.IsNotExist(err) {
			t.Fatalf("refused fallback created pending marker: %v", err)
		}
		if left := stages(t, m); len(left) != 1 || left[0] != m.upload.Path {
			t.Fatalf("refused fallback left extra staged files: %v", left)
		}

		// With explicit development opt-in, retrying the same upload installs the ad-hoc fallback cleanly.
		t.Setenv(allowAdHocMacUpdateEnv, "1")
		res, err := m.Commit(t.Context(), id, nil)
		if err != nil || !res.Accepted {
			t.Fatalf("opt-in fallback Commit() = %+v, %v", res, err)
		}
		if !signedAs(exe, "adhoc") {
			t.Fatal("opt-in fallback did not install ad-hoc copy")
		}
		if err := m.RollbackKeepCurrent(id); err != nil {
			t.Fatalf("cleanup opt-in fallback: %v", err)
		}
	})
}
