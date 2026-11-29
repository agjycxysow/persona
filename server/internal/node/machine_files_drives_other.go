//go:build !windows

package node

func enumerateLogicalDriveRoots() []string { return nil }
