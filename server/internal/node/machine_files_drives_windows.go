//go:build windows

package node

import "golang.org/x/sys/windows"

var getLogicalDriveStringsW = windows.GetLogicalDriveStrings

func enumerateLogicalDriveRoots() []string {
	buf := make([]uint16, 256)
	n, err := getLogicalDriveStringsW(uint32(len(buf)), &buf[0])
	if err != nil || n == 0 || int(n) > len(buf) {
		return nil
	}
	return machineDriveRootsFromUTF16(buf[:n])
}
