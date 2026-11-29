//go:build !linux

package node

// readProcArgv: there is no procfs to walk off Linux.
func readProcArgv(string, uint32) map[int][]string { return nil }

// readProcArgvChecked: neither the process table nor completeness can be read from procfs off Linux.
func readProcArgvChecked(string, uint32) (map[int][]string, bool) { return nil, false }
