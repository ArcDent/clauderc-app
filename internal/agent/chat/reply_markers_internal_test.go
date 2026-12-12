package chat

import (
	"strings"
	"testing"
)

func TestScreenPartialAssistantMarkers(t *testing.T) {
	for _, marker := range []string{"⏺", "●"} {
		for _, tc := range []struct {
			name, block, want string
		}{
			{"reply", "The screen wraps long\n  lines at word breaks.", "The screen wraps long lines at word breaks."},
			{"tool", "Bash(ls)", ""},
			{"folded tools", "Read 2 files (ctrl+o to expand)", ""},
		} {
			t.Run(marker+"/"+tc.name, func(t *testing.T) {
				screen := "❯ hi\n\n" + marker + " " + tc.block + "\n\n✻ Working…\n────\n❯ "
				got, _, _ := screenPartial(strings.Split(screen, "\n"), "", false)
				if got != tc.want {
					t.Fatalf("partial = %q, want %q", got, tc.want)
				}
			})
		}
	}
}

func TestToolLine(t *testing.T) {
	for _, c := range []struct {
		text               string
		head, continuation bool
	}{
		{"Bash(ls)", true, false},
		{"functions.shell:run(ls)", true, false},
		{"Read 2 files (ctrl+o to expand)", true, true},
		{"server - search (MCP)(query)", true, true},
		{"server - search (MCP)", true, true},
		{"server - search (MCP) is prose", false, false},
		{"Running 1 shell command…", true, true},
		{"running 1 shell command · 2s…", true, true},
		{"Searching for 3 patterns, reading 1 file, running 1 shell command…", true, true},
		{"Ran 1 shell command", true, true},
		{"Searched for 3 patterns, read 1 file, ran 1 shell command · 1 failed", true, true},
		{"Running 1 shell command · 2s · 1 failed…", true, true},
		{"Running 1 shell command is enough.", false, false},
		{"Running 1 shell command is enough", false, false},
		{"Running shell commands…", false, false},
	} {
		for _, head := range []bool{true, false} {
			want := c.continuation
			if head {
				want = c.head
			}
			if got := toolLine(c.text, head); got != want {
				t.Errorf("toolLine(%q, %v) = %v, want %v", c.text, head, got, want)
			}
		}
	}
}
