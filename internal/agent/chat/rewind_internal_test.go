package chat

import (
	"os"
	"path/filepath"
	"testing"
)

// The frame that marks the picked way back keeps it as the choice; the
// panel can stand on that frame when the screen is read.
func TestWatchRewindKeepsThePickedWayBack(t *testing.T) {
	s := &session{}
	for _, name := range []string{"rewind-list", "rewind-options", "rewind-options-picked"} {
		b, err := os.ReadFile(filepath.Join("..", "attach", "testdata", name+".txt"))
		if err != nil {
			t.Fatal(err)
		}
		s.watchRewind(string(b))
	}
	if !s.rw.open || s.rw.label != "Restore conversation" {
		t.Errorf("after the picked frame: %+v, want the way back under ✔", s.rw)
	}
}
