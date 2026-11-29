package node

import (
	"slices"
	"strings"
)

var logicalDriveRoots = enumerateLogicalDriveRoots

// machineDriveRootsFromUTF16 decodes GetLogicalDriveStringsW's NUL-separated list and normalizes each drive root.
func machineDriveRootsFromUTF16(raw []uint16) []string {
	var roots []string
	start := 0
	for i, c := range raw {
		if c != 0 {
			continue
		}
		if i > start {
			var b strings.Builder
			for _, r := range raw[start:i] {
				b.WriteRune(rune(r))
			}
			if root := normalizeDriveRoot(b.String()); root != "" {
				roots = append(roots, root)
			}
		}
		start = i + 1
	}
	slices.Sort(roots)
	return slices.Compact(roots)
}

func normalizeDriveRoot(root string) string {
	root = strings.TrimSpace(root)
	if len(root) >= 2 && root[1] == ':' {
		letter := root[0]
		if letter >= 'a' && letter <= 'z' {
			letter -= 'a' - 'A'
		}
		if letter >= 'A' && letter <= 'Z' && strings.Trim(root[2:], `/\`) == "" {
			return string(letter) + `:\`
		}
	}
	return ""
}
