package config

import (
	"bytes"
	"fmt"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestIdleCompactionConcurrentSave(t *testing.T) {
	for _, twice := range []bool{false, true} {
		t.Run(fmt.Sprintf("twice=%t", twice), func(t *testing.T) {
			dir := t.TempDir()
			path := filepath.Join(dir, "actual.json")
			if err := os.Symlink("actual.json", filepath.Join(dir, "settings.json")); err != nil {
				t.Fatal(err)
			}
			reads := 0
			var log bytes.Buffer
			disableIdleCompaction(dir, slog.New(slog.NewTextHandler(&log, nil)), func(dir string) (settingsFile, error) {
				reads++
				if reads == 2 || twice && reads == 4 {
					if err := os.WriteFile(path, []byte(fmt.Sprintf(`{"edit":%d}`, reads)), 0600); err != nil {
						t.Fatal(err)
					}
				}
				return readUserSettings(dir)
			})
			want := `{"idleCompaction":false,"edit":2}`
			msg := "idle compaction turned off in user settings"
			if twice {
				want = `{"edit":4}`
				msg = "user settings changed while idle compaction was being turned off; left as is"
			}
			b, err := os.ReadFile(path)
			if err != nil || string(b) != want || reads != 4 || !strings.Contains(log.String(), msg) || twice && !strings.Contains(log.String(), "level=WARN") {
				t.Fatalf("file %q, reads %d, log %q, err %v", b, reads, log.String(), err)
			}
		})
	}
}
