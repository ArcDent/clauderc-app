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
