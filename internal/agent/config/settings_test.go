package config_test

import (
	"bytes"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"clauderc/internal/agent/config"
)

func TestDisableIdleCompaction(t *testing.T) {
	const fresh = "{\n  \"idleCompaction\": false\n}\n"
	for _, tc := range []struct{ name, before, want, level string }{
		{"multiline", " \r\n{\r\n\t\"env\" : { \"idleCompaction\":true }\r\n}\r\n", " \r\n{\r\n\t\"idleCompaction\": false,\r\n\t\"env\" : { \"idleCompaction\":true }\r\n}\r\n", "INFO"},
		{"single line", `{ "x": 1e+05 }`, `{"idleCompaction":false, "x": 1e+05 }`, "INFO"},
		{"explicit true", `{"idleCompaction": true}`, `{"idleCompaction": true}`, ""},
		{"explicit false", `{"idleCompaction":false}`, `{"idleCompaction":false}`, ""},
		{"missing", "", fresh, "INFO"}, {"empty", "{   }\n", fresh, "INFO"},
		{"invalid", `{"broken":`, `{"broken":`, "WARN"}, {"array", `[]`, `[]`, "WARN"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			dir := t.TempDir()
			p := filepath.Join(dir, "settings.json")
			var orig os.FileInfo
			if tc.before != "" {
				if err := os.WriteFile(p, []byte(tc.before), 0640); err != nil {
					t.Fatal(err)
				}
				orig, _ = os.Stat(p)
			}
			var log bytes.Buffer
			config.DisableIdleCompaction(dir, slog.New(slog.NewTextHandler(&log, nil)))
			got, err := os.ReadFile(p)
			if err != nil || string(got) != tc.want {
				t.Fatalf("file = %q, %v; want %q", got, err, tc.want)
			}
			fi, err := os.Stat(p)
			if err != nil {
				t.Fatal(err)
			}
			if orig == nil {
				if fi.Mode().Perm() != 0600 {
					t.Fatal(fi.Mode())
				}
			} else if fi.Mode() != orig.Mode() || tc.before == tc.want && (!os.SameFile(fi, orig) || fi.ModTime() != orig.ModTime()) {
				t.Fatalf("settings were replaced or chmodded: %v", fi)
			}
			if tc.level == "" {
				if log.Len() != 0 {
					t.Fatal(log.String())
				}
				return
			}
			msg := "idle compaction turned off in user settings"
			if tc.level == "WARN" {
				msg = "user settings are not valid JSON; idle compaction left as is"
			}
			if strings.Count(log.String(), "\n") != 1 || !strings.Contains(log.String(), "level="+tc.level) || !strings.Contains(log.String(), msg) {
				t.Fatal(log.String())
			}
		})
	}
}

func TestDisableIdleCompactionFollowsSymlink(t *testing.T) {
	dir := t.TempDir()
	dst := filepath.Join(dir, "actual.json")
	link := filepath.Join(dir, "settings.json")
	if err := os.WriteFile(dst, []byte(`{"other":true}`), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink("actual.json", link); err != nil {
		t.Fatal(err)
	}
	config.DisableIdleCompaction(dir, slog.New(slog.DiscardHandler))
	p, err := os.Readlink(link)
	if p != "actual.json" || err != nil {
		t.Fatalf("link = %s, %v", p, err)
	}
	b, err := os.ReadFile(dst)
	if string(b) != `{"idleCompaction":false,"other":true}` || err != nil {
		t.Fatalf("target = %s, %v", b, err)
	}
}
