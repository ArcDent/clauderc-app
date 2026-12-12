//go:build e2e

package claude

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"clauderc/internal/agent/attach"
	"clauderc/internal/protocol"
)

func saveScreenSample(t *testing.T, s *session, pkg, name, screen string) {
	t.Helper()
	if os.Getenv("CLAUDERC_E2E_SAVE_SAMPLES") != "1" {
		return
	}
	home, _ := os.UserHomeDir()
	scrub := scrubber(home, s.ws, s.sessionID)
	writeSample(t, filepath.Join(s.x.root, "internal", "agent", pkg, "testdata", name+".txt"), []byte(scrub(screen)))
}

func saveSessionScreen(t *testing.T, s *session, pkg, name string) {
	t.Helper()
	if os.Getenv("CLAUDERC_E2E_SAVE_SAMPLES") != "1" {
		return
	}
	var sc protocol.TermScreen
	s.x.must(t, protocol.MethodTermOpen, protocol.TermOpenRequest{SessionID: s.id}, &sc)
	defer s.x.call(t, protocol.MethodTermClose, protocol.TermCloseRequest{SessionID: s.id})
	saveScreenSample(t, s, pkg, name, strings.Join(sc.Lines, "\n"))
}

func TestScreenSamples(t *testing.T) {
	if os.Getenv("CLAUDERC_E2E_SAVE_SAMPLES") != "1" {
		t.Skip("只在抓画面样例时运行")
	}
	t.Run("model", func(t *testing.T) {
		s := launch(t, "model_samples")
		s.term(t, time.Minute, func(term *attach.Term) {
			if err := term.Send(attach.OpenModelPickerKeys()); err != nil {
				t.Fatal(err)
			}
			if !term.WaitFor(attach.PickerOpen, 10*time.Second) {
				t.Fatalf("没有出现模型选择框：\n%s", term.View().Text())
			}
			term.WaitQuiet(time.Second, 3*time.Second)
			saveScreenSample(t, s, "attach", "model-picker-341", term.View().Text())
			items, _ := attach.ParsePicker(term.View().Text())
			from, to := 0, 0
			for _, it := range items {
				if it.Cursor {
					from = it.Number
				}
				if !it.Current && to == 0 {
					to = it.Number
				}
			}
			if from == 0 || to == 0 {
				t.Fatalf("模型选择框没有当前光标或其他模型：%+v", items)
			}
			// 's' changes only this session; Enter here would save a default.
			if err := term.Send(attach.PickModelKeys(from, to)); err != nil {
				t.Fatal(err)
			}
			if !term.WaitFor(attach.ConfirmOpen, 10*time.Second) {
				t.Fatalf("没有出现 Switch model? 确认框：\n%s", term.View().Text())
			}
			saveScreenSample(t, s, "attach", "model-confirm-341", term.View().Text())
			if err := term.Send(attach.CancelKeys()); err != nil {
				t.Fatal(err)
			}
		})
	})
	t.Run("trust", func(t *testing.T) {
		x := h(t)
		ws, err := os.MkdirTemp("", "clauderc-trust-")
		if err != nil {
			t.Fatal(err)
		}
		defer os.RemoveAll(ws)
		ws, err = filepath.EvalSymlinks(ws)
		if err != nil {
			t.Fatal(err)
		}
		pool := attach.NewPool(attach.Options{Command: func(string) []string {
			return []string{"/bin/sh", "-c", `cd "$1" && exec "$2"`, "sh", ws, x.src.ClaudePath}
		}})
		defer pool.Close()
		ctx, cancel := context.WithTimeout(t.Context(), 45*time.Second)
		defer cancel()
		conn, err := pool.Acquire(ctx, "trust-sample")
		if err != nil {
			t.Fatal(err)
		}
		defer pool.Release("trust-sample")
		if err := conn.Do(ctx, func(term *attach.Term) error {
			if !term.WaitFor(func(screen string) bool {
				flat := squeeze(screen)
				return strings.Contains(flat, "No,exit") && (strings.Contains(flat, "Yes,Itrustthisfolder") || strings.Contains(flat, "Yes,proceed"))
			}, 30*time.Second) {
				t.Fatalf("没有出现目录信任框：\n%s", term.View().Text())
			}
			s := &session{x: x, ws: ws, sessionID: "trust-sample"}
			saveScreenSample(t, s, "attach", "trust-341", term.View().Text())
			// Close the process without accepting or recording directory trust.
			return nil
		}); err != nil {
			t.Fatal(err)
		}
	})
}
