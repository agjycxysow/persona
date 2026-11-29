package extwire

import (
	"net/netip"
	"strings"
	"testing"
)

func TestValidateLoopbackCallbackURL(t *testing.T) {
	valid := []string{
		"",
		"http://127.0.0.1:43210/callback",
		"http://localhost:8080/callback",
		"http://[::1]:9000/api/v1/auth/extension-loopback/token",
		"HTTP://LOCALHOST:7777/",
		"http://127.0.0.1:1/cb",
		"http://127.0.0.1:65535/cb/path",
	}
	for _, raw := range valid {
		if err := ValidateLoopbackCallbackURL(raw); err != nil {
			t.Errorf("ValidateLoopbackCallbackURL(%q) = %v, want nil", raw, err)
		}
	}

	invalid := []string{
		"https://127.0.0.1:8080/callback",
		"https://example.com/callback",
		"http://example.com:8080/callback",
		"http://127.0.0.2:8080/callback",
		"http://127.1:8080/callback",
		"http://0.0.0.0:8080/callback",
		"http://" + netip.AddrFrom4([4]byte{10, 0, 0, 1}).String() + ":8080/callback",
		"http://" + netip.AddrFrom4([4]byte{192, 168, 1, 2}).String() + ":8080/callback",
		"http://[::ffff:127.0.0.1]:8080/callback",
		"http://localhost.evil.com:8080/callback",
		"http://127.0.0.1/callback",
		"http://localhost/callback",
		"http://[::1]/callback",
		"http://127.0.0.1:0/callback",
		"http://127.0.0.1:65536/callback",
		"http://127.0.0.1:08080/callback",
		"http://127.0.0.1:8080",
		"http://127.0.0.1:8080?x=1",
		"http://user@127.0.0.1:8080/callback",
		"http://user:pass@localhost:8080/callback",
		"http://127.0.0.1:8080/callback#frag",
		"http://127.0.0.1:8080/callback#",
		"http://127.0.0.1:8080\\callback",
		"http://127.0.0.1:8080/callback\n",
		" http://127.0.0.1:8080/callback",
		"http://127.0.0.1:8080/call back",
		"javascript:alert(1)",
		"http://127.0.0.1:8080/" + strings.Repeat("a", 2050),
	}
	for _, raw := range invalid {
		if err := ValidateLoopbackCallbackURL(raw); err == nil {
			t.Errorf("ValidateLoopbackCallbackURL(%q) = nil, want error", raw)
		}
	}
}

func TestLoopbackOriginFromHost(t *testing.T) {
	cases := []struct {
		host string
		want string
		ok   bool
	}{
		{"127.0.0.1:7777", "http://127.0.0.1:7777", true},
		{"localhost:7777", "http://localhost:7777", true},
		{"LOCALHOST:7777", "http://localhost:7777", true},
		{"[::1]:7777", "http://[::1]:7777", true},
		{"localhost", "http://localhost:80", true},
		{"127.0.0.1", "http://127.0.0.1:80", true},
		{"[::1]", "http://[::1]:80", true},
		{"evil.com:7777", "", false},
		{netip.AddrFrom4([4]byte{192, 168, 1, 5}).String() + ":7777", "", false},
		{"user@127.0.0.1:7777", "", false},
		{"127.0.0.1:7777/path", "", false},
		{"127.0.0.1:0", "", false},
		{"", "", false},
	}
	for _, tc := range cases {
		got, ok := LoopbackOriginFromHost(tc.host)
		if ok != tc.ok || got != tc.want {
			t.Errorf("LoopbackOriginFromHost(%q) = (%q, %v), want (%q, %v)", tc.host, got, ok, tc.want, tc.ok)
		}
	}
}

func TestValidLoopbackToken(t *testing.T) {
	if !ValidLoopbackToken(strings.Repeat("aB0-_", 8)) {
		t.Fatal("valid token rejected")
	}
	for _, bad := range []string{"", "short", strings.Repeat("a", 129), strings.Repeat("a", 31) + "/"} {
		if ValidLoopbackToken(bad) {
			t.Errorf("invalid token accepted: %q", bad)
		}
	}
}
