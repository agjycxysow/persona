package nodeupdate

import (
	"context"
	"errors"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"time"
)

const (
	allowAdHocMacUpdateEnv = "PERSONA_ALLOW_ADHOC_MAC_UPDATE"
	officialSignTimeout    = 5 * time.Second
)

// macAppBundleUpdate is the reason a launchd node inside a macOS .app bundle gives: replacing that single binary
// breaks the bundle seal. The hub translates it by this original text (devices-deploy.node_mac_app_bundle).
const macAppBundleUpdate = "常驻 node 位于 macOS .app 应用包内，不能原地替换单个二进制文件：请更新或重新安装完整的 Persona Link.app"

// macLaunchdAdHocUpdate is the reason an ad-hoc signed macOS launchd node gives when no signer is configured: in-place
// replacement changes its cdhash and triggers launchd LWCR / BTM EX_CONFIG 78 failures. The hub translates it by this
// original text (devices-deploy.node_mac_launchd_adhoc).
const macLaunchdAdHocUpdate = "这台 Mac 的 launchd 常驻 node 使用临时签名（ad-hoc），原地替换会触发 macOS 启动约束失败（LWCR / BTM EX_CONFIG 78）：请安装带签名的 Persona Link 版本、配置 node-signing.json，或仅在开发调试时设置 PERSONA_ALLOW_ADHOC_MAC_UPDATE=1"

var officialRequirement = func(ctx context.Context, path string) ([]byte, error) {
	return exec.CommandContext(ctx, "/usr/bin/codesign", "-d", "-r-", path).CombinedOutput()
}

var officialVerify = func(ctx context.Context, path string) error {
	return exec.CommandContext(ctx, "/usr/bin/codesign", "--verify", "--strict", path).Run()
}

// OfficialSigned says whether path already carries a certificate-backed
// designated requirement, not merely an ad-hoc cdhash. It deliberately does
// not select a particular team: that is the release publisher's trust policy,
// not proof by itself that this package is authentic.
func OfficialSigned(ctx context.Context, path string) bool {
	if runtime.GOOS != "darwin" {
		return false
	}
	out, err := officialRequirement(ctx, path)
	if err != nil {
		return false
	}
	text := string(out)
	if !strings.Contains(text, "designated => identifier ") || !strings.Contains(text, "certificate") || strings.Contains(text, "cdhash") {
		return false
	}
	return officialVerify(ctx, path) == nil
}

// preserveOfficial keeps a certificate-backed signature already on a binary.
// A configured local certificate is not a license to replace another valid
// signature, and ad-hoc re-signing would break the release's permission grants.
func preserveOfficial(ctx context.Context, path string) bool {
	return OfficialSigned(ctx, path)
}

func isOfficialSigned(path string) bool {
	ctx, cancel := context.WithTimeout(context.Background(), officialSignTimeout)
	defer cancel()
	return OfficialSigned(ctx, path)
}

// inAppBundle reports whether path resides inside a macOS .app bundle directory.
func inAppBundle(path string) bool {
	if path == "" {
		return false
	}
	for dir := filepath.Dir(filepath.Clean(path)); ; {
		base := filepath.Base(dir)
		if len(base) > len(".app") && strings.HasSuffix(strings.ToLower(base), ".app") {
			return true
		}
		parent := filepath.Dir(dir)
		if parent == dir {
			return false
		}
		dir = parent
	}
}

func macLaunchdUpdateReason(ctx context.Context, goos string, launchd bool, exe string, signer Signer, allowAdHoc bool, officialSigned func(context.Context, string) bool) string {
	if goos != "darwin" || !launchd {
		return ""
	}
	if inAppBundle(exe) {
		return macAppBundleUpdate
	}
	if signer == nil && !allowAdHoc && (officialSigned == nil || !officialSigned(ctx, exe)) {
		return macLaunchdAdHocUpdate
	}
	return ""
}

func macLaunchdStageAllowed(ctx context.Context, goos string, launchd bool, signer Signer, allowAdHoc bool, stage string, officialSigned func(context.Context, string) bool) error {
	if goos != "darwin" || !launchd || allowAdHoc {
		return nil
	}
	if officialSigned != nil && officialSigned(ctx, stage) {
		return nil
	}
	if signer != nil && signer.Meets(ctx, stage) {
		return nil
	}
	return errors.New(macLaunchdAdHocUpdate)
}

var errOfficialSignature = errors.New("the official signed binary did not verify")
