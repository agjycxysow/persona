package proto

import (
	"unicode"
	"unicode/utf8"
)

const (
	currentSummaryMax      = 80
	currentSummaryEllipsis = '…'
)

// currentSummarySource is the text a working Session's current_summary derives from: its activity, or its last text
// when the activity has no visible text. It reads only fields already on the row.
func currentSummarySource(s *Session) string {
	if s == nil || s.State != StateWorking {
		return ""
	}
	if currentSummaryHasText(s.Activity) {
		return s.Activity
	}
	if currentSummaryHasText(s.LastText) {
		return s.LastText
	}
	return ""
}

func currentSummaryHasText(s string) bool {
	for len(s) > 0 {
		r, size := utf8.DecodeRuneInString(s)
		if !unicode.IsSpace(r) {
			return true
		}
		s = s[size:]
	}
	return false
}

// appendCurrentSummaryText writes src as one trimmed line at most currentSummaryMax Unicode code points long.
// A longer line keeps its first currentSummaryMax-1 code points and ends with an ellipsis. Invalid UTF-8 becomes
// U+FFFD one byte at a time, so a cut never splits a UTF-8 sequence.
func appendCurrentSummaryText(dst []byte, src string) []byte {
	runes := 0
	pendingSpace := false
	for len(src) > 0 && runes < currentSummaryMax {
		r, size := utf8.DecodeRuneInString(src)
		src = src[size:]
		if unicode.IsSpace(r) {
			if runes > 0 {
				pendingSpace = true
			}
			continue
		}
		if pendingSpace {
			dst = append(dst, ' ')
			runes++
			pendingSpace = false
			if runes == currentSummaryMax {
				dst = dropLastSummaryRune(dst)
				return utf8.AppendRune(dst, currentSummaryEllipsis)
			}
		}
		dst = utf8.AppendRune(dst, r)
		runes++
	}
	if runes == currentSummaryMax && currentSummaryHasText(src) {
		dst = dropLastSummaryRune(dst)
		dst = utf8.AppendRune(dst, currentSummaryEllipsis)
	}
	return dst
}

func dropLastSummaryRune(b []byte) []byte {
	_, size := utf8.DecodeLastRune(b)
	return b[:len(b)-size]
}

// currentSummary is the reference string form. Encoding writes appendCurrentSummaryText straight into its buffer.
func currentSummary(s *Session) string {
	src := currentSummarySource(s)
	if src == "" {
		return ""
	}
	var buf [currentSummaryMax * utf8.UTFMax]byte
	return string(appendCurrentSummaryText(buf[:0], src))
}
