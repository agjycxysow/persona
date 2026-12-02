package assistant

import (
	"context"
	"strings"
	"time"

	"github.com/nwverse/persona/server/internal/compat"
	"github.com/nwverse/persona/server/internal/devicewire"
	"github.com/nwverse/persona/server/internal/i18n"
	"github.com/nwverse/persona/server/internal/proto"
)

const (
	// doctorExecutionChannelsCheck is the manager-side self-check verifying that selectable launchers on a
	// computer match ready channels in the execution catalog.
	doctorExecutionChannelsCheck = "execution-channels"

	doctorLauncherTimeout = 10 * time.Second
)

// machineDoctorChecks produces manager-side checks appended to a computer's node.doctor / node.doctor.fix report.
// On fix, it refreshes that computer's launcher snapshot first so stale-snapshot gaps clear before checking.
func (s *Service) machineDoctorChecks(ctx context.Context, machine string, lang i18n.Lang, fix bool) []devicewire.DoctorCheck {
	if fix {
		s.invalidateLauncherListCache(machine)
		rctx, cancel := context.WithTimeout(ctx, doctorLauncherTimeout)
		_ = s.zshrcLaunchers(rctx, true, machine)
		cancel()
	}
	picker := s.doctorPickerLaunchers(ctx, machine)
	d := s.execDecl(ctx)
	if _, ok := d.machines[machine]; !ok {
		return nil
	}
	return []devicewire.DoctorCheck{checkExecutionChannels(d, machine, picker, lang)}
}

// doctorPickerLaunchers returns the launchers the picker offers on machine, asking the node live first and falling
// back to the last-seen snapshot when the node does not answer in time.
func (s *Service) doctorPickerLaunchers(ctx context.Context, machine string) []proto.Launcher {
	lctx, cancel := context.WithTimeout(ctx, doctorLauncherTimeout)
	defer cancel()
	if list, _, _, err := s.machineLaunchersOn(lctx, machine, ""); err == nil {
		return list
	}
	seen, _ := s.zshrcLaunchersLastSeen(ctx)
	var devSeen []proto.Launcher
	for _, z := range seen {
		if z.MachineID == machine {
			devSeen = append(devSeen, z.Launchers...)
		}
	}
	configured := s.pickerLaunchersSeen(ctx, machine, devSeen, false)
	out := make([]proto.Launcher, 0, len(configured))
	for _, c := range configured {
		out = append(out, c.Launcher)
	}
	return out
}

// onlyBlockedByMissingRuntime reports whether every blocking reason on v is ReasonRuntimeNotReady
// (for example, a shared managed gateway scoped to a computer that does not have that runtime CLI installed).
func onlyBlockedByMissingRuntime(v execVerdict) bool {
	sawBlocking := false
	for _, r := range v.reasons {
		if !r.code.Blocks() {
			continue
		}
		if r.code != proto.ReasonRuntimeNotReady {
			return false
		}
		sawBlocking = true
	}
	return sawBlocking
}

func firstBlockingReasonText(v execVerdict, lang i18n.Lang) string {
	for _, r := range v.reasons {
		if r.code.Blocks() {
			return i18n.T(lang, r.messageKey(), r.args)
		}
	}
	if w := v.wire(lang); len(w.Reasons) > 0 {
		return w.Reasons[0].Text
	}
	return ""
}

// checkExecutionChannels checks that every selectable non-external launcher offered by the picker on machine has
// a usable channel in the execution declarations d.
func checkExecutionChannels(d execDecl, machine string, picker []proto.Launcher, lang i18n.Lang) devicewire.DoctorCheck {
	lang = i18n.Resolve(string(lang)).Or(i18n.Default)
	seen := map[string]bool{}
	var names []string
	var items []string
	for _, l := range picker {
		name := strings.TrimSpace(l.Name)
		if name == "" || seen[name] || proto.IsExternalLauncher(name) || l.Source == proto.ExternalLauncherSource {
			continue
		}
		seen[name] = true
		spec, ok := d.specOfLauncher(name, "", "")
		if !ok {
			reason := i18n.T(lang, "node-doctor.execution_channels_no_alias")
			names = append(names, name)
			items = append(items, i18n.T(lang, "node-doctor.execution_channels_item", i18n.Args{"launcher": name, "reason": reason}))
			continue
		}
		v := d.judge(spec, machine)
		if !v.blocked() {
			continue
		}
		if compat.Source(l.Source) == "persona" && onlyBlockedByMissingRuntime(v) {
			continue
		}
		reason := firstBlockingReasonText(v, lang)
		if reason == "" {
			reason = i18n.T(lang, "node-doctor.execution_channels_no_alias")
		}
		names = append(names, name)
		items = append(items, i18n.T(lang, "node-doctor.execution_channels_item", i18n.Args{"launcher": name, "reason": reason}))
	}
	if len(items) == 0 {
		return devicewire.DoctorCheck{
			Name:   doctorExecutionChannelsCheck,
			Status: devicewire.DoctorStatusOK,
			Detail: i18n.T(lang, "node-doctor.execution_channels_ok"),
			Items:  []string{},
		}
	}
	sep := i18n.T(lang, "node-doctor.list_separator")
	return devicewire.DoctorCheck{
		Name:   doctorExecutionChannelsCheck,
		Status: devicewire.DoctorStatusWarn,
		Detail: i18n.T(lang, "node-doctor.execution_channels_mismatch", i18n.Args{"count": len(items), "first": items[0]}),
		Hint:   i18n.T(lang, "node-doctor.execution_channels_mismatch_hint", i18n.Args{"launchers": strings.Join(names, sep)}),
		Items:  items,
	}
}
