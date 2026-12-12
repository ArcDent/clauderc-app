package chat

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestInputBox341CaseInsensitive(t *testing.T) {
	lines := screenSample(t, "input-idle-341.txt")
	screen := strings.Join(lines, "\n")
	for _, c := range []struct {
		name, text, body, hidden string
		bash, ok                 bool
	}{
		{"idle", screen, "", "", false, true},
		{"shell prompt", strings.Replace(screen, "❯\u00a0", "!\u00a0ls", 1), "ls", "", true, true},
		{"missing prompt", strings.Replace(screen, "❯\u00a0", " \u00a0", 1), "", "", false, false},
		{"missing top rule", strings.Replace(screen, "\n─", "\n ", 1), "", "", false, false},
		{"scrolled", strings.Replace(screen, lines[33]+"\n❯\u00a0", "── ↑ 2 more ──\n  tail", 1), "  tail", "2", false, true},
		{"scrolled upper", strings.Replace(screen, lines[33]+"\n❯\u00a0", "── ↑ 2 MORE ──\n  tail", 1), "  tail", "2", false, true},
		{"scrolled missing arrow", strings.Replace(screen, lines[33]+"\n❯\u00a0", "── 2 MORE ──\n  tail", 1), "", "", false, false},
	} {
		t.Run(c.name, func(t *testing.T) {
			box, ok := inputBox(c.text)
			if ok != c.ok || ok && (box.body != c.body || box.hidden != c.hidden || box.bash != c.bash || !box.closed || box.top != 33 || box.bottom != 35) {
				t.Errorf("input box = %+v, %v", box, ok)
			}
		})
	}
}

func TestScreenWorking341CaseInsensitive(t *testing.T) {
	lines := screenSample(t, "working-status-341.txt")
	screen := strings.Join(lines, "\n")
	// Remove the spinner to exercise the footer hint independently.
	footer := withStatusLine(t, lines, "")
	for _, c := range []struct {
		name, text string
		want       bool
	}{
		{"original", screen, true},
		{"footer lower", footer, true},
		{"footer upper", strings.Replace(footer, "esc to interrupt", "ESC TO INTERRUPT", 1), true},
		{"hint above input", "ESC TO INTERRUPT\n" + strings.Replace(footer, "esc to interrupt", "", 1), false},
		{"missing prompt", strings.Replace(footer, "❯\u00a0", " \u00a0", 1), false},
		{"interrupted", strings.Join(screenSample(t, "interrupted-341.txt"), "\n"), false},
	} {
		t.Run(c.name, func(t *testing.T) {
			if got := screenWorking(c.text); got != c.want {
				t.Errorf("working = %v, want %v", got, c.want)
			}
		})
	}
}

func TestQueueAndInterruptMarkers341CaseInsensitive(t *testing.T) {
	for _, name := range []string{"queued-message-341.txt", "interrupt-queued-message-341.txt"} {
		screen := strings.Join(screenSample(t, name), "\n")
		for _, c := range []struct {
			name, text string
			want       bool
		}{
			{"original", screen, true},
			{"upper", strings.Replace(screen, "Queued ·", "QUEUED ·", 1), true},
			{"lower", strings.Replace(screen, "Queued ·", "queued ·", 1), true},
			{"missing prefix", strings.Replace(screen, "⎿  Queued", "   Queued", 1), false},
			{"not at start", strings.Replace(screen, "⎿  Queued", "⎿  Not Queued", 1), false},
		} {
			t.Run(name+"/"+c.name, func(t *testing.T) {
				if got := interruptQueued(c.text, nil); got != c.want {
					t.Errorf("queued = %v, want %v", got, c.want)
				}
			})
		}
	}
	for _, c := range []struct {
		name   string
		latest bool
	}{{"interrupted-341.txt", true}, {"interrupt-queued-marker-341.txt", false}} {
		screen := strings.Join(screenSample(t, c.name), "\n")
		t.Run(c.name+"/original", func(t *testing.T) {
			n, latest := interruptMarkers(strings.Split(screen, "\n"))
			if n != 1 || latest != c.latest {
				t.Errorf("markers = %d, %v, want 1, %v", n, latest, c.latest)
			}
		})
		// The ⎿ form of earlier versions is still read.
		marker := strings.Replace(screen, "∷ Interrupted", "⎿ Interrupted", 1)
		for _, label := range []string{"Interrupted", "INTERRUPTED", "interrupted"} {
			t.Run(c.name+"/existing prefix/"+label, func(t *testing.T) {
				text := strings.Replace(marker, "Interrupted", label, 1)
				if n, latest := interruptMarkers(strings.Split(text, "\n")); n != 1 || latest != c.latest {
					t.Errorf("markers = %d, %v, want 1, %v", n, latest, c.latest)
				}
				text = strings.Replace(text, label+" · What should Claude do instead?", label, 1)
				if n, latest := interruptMarkers(strings.Split(text, "\n")); n != 1 || latest != c.latest {
					t.Errorf("bare markers = %d, %v, want 1, %v", n, latest, c.latest)
				}
			})
		}
		text := strings.Replace(marker, "⎿ Interrupted · What should Claude do instead?", "", 1) + "\n⎿ INTERRUPTED · What should Claude do instead?"
		if n, latest := interruptMarkers(strings.Split(text, "\n")); n != 0 || latest {
			t.Errorf("marker below input counted: %d, %v", n, latest)
		}
	}
}

func TestBtwAnswer341CaseInsensitive(t *testing.T) {
	screen := strings.Join(screenSample(t, "btw-answer-341.txt"), "\n")
	for _, c := range []struct {
		name, text string
		want       bool
	}{
		{"original", screen, true},
		{"upper", strings.Replace(strings.Replace(screen, "esc to close", "ESC TO CLOSE", 1), "f to fork", "F TO FORK", 1), true},
		{"split hints", strings.Replace(screen, "f to fork · esc to close", "f to fork\nesc to close", 1), false},
	} {
		t.Run(c.name, func(t *testing.T) {
			if got := btwAnswer(c.text); got != c.want {
				t.Errorf("answer = %v, want %v", got, c.want)
			}
		})
	}
}

func TestScreenActivity341CaseInsensitive(t *testing.T) {
	lines := screenSample(t, "working-status-341.txt")
	for _, c := range []struct{ name, line, want string }{
		{"original", "✶ Contemplating…", "Contemplating…"},
		{"upper", "✶ CONTEMPLATING…", "CONTEMPLATING…"},
		{"lower", "✶ contemplating…", "contemplating…"},
		{"upper key hint", "✶ Contemplating… (ESC TO INTERRUPT)", "Contemplating…"},
		{"lower key hint", "✶ Contemplating… (esc to interrupt)", "Contemplating…"},
		{"missing glyph", "Contemplating…", ""},
		{"missing space", "✶Contemplating…", ""},
		{"missing ellipsis", "✶ Contemplating", ""},
	} {
		t.Run(c.name, func(t *testing.T) {
			text := withStatusLine(t, lines, c.line)
			if got := screenActivity(strings.Split(text, "\n")); got != c.want {
				t.Errorf("activity = %q, want %q", got, c.want)
			}
		})
	}
}

func TestRewindListAndWatch341CaseInsensitive(t *testing.T) {
	read := func(name string) string {
		t.Helper()
		b, err := os.ReadFile(filepath.Join("..", "attach", "testdata", name+"-341.txt"))
		if err != nil {
			t.Fatal(err)
		}
		return string(b)
	}
	list, options := read("rewind-list"), read("rewind-options")
	msgs := []string{
		"请调用 AskUserQuestion 工具问我一个多选题（multiSelect 设为 true）：你喜欢哪些水果？选项依次只有：苹果、香蕉，拿到答案后复述我的选择",
		"请调用一次 AskUserQuestion 工具，questions 数组里放两个题：第一题多选（multiSelect 设为 true）「你喜欢哪些水果？」选项依次只有 苹果、香蕉；第二题单选「你喜欢哪种颜色？」选项依次只有 红、绿。拿到答案后只复述我的选择",
	}
	for _, marker := range []string{"(current)", "(CURRENT)"} {
		text := strings.Replace(list, "(current)", marker, 1)
		if !listShows(text, msgs) {
			t.Errorf("branch not recognized with %q", marker)
		}
		if ups, row, ok := listAt(text); !ok || ups != 0 || row != marker {
			t.Errorf("cursor = %d, %q, %v", ups, row, ok)
		}
	}
	if _, _, ok := listAt(strings.Replace(list, "❯ (current)", "  (current)", 1)); ok {
		t.Error("list cursor recognized without its mark")
	}
	for _, label := range []string{"Restore conversation", "RESTORE CONVERSATION", "restore conversation"} {
		t.Run(label, func(t *testing.T) {
			s := &session{}
			s.watchRewind(strings.Replace(options, "Restore conversation", label, 1))
			if !s.rw.open || s.rw.label != label || s.rw.quote != "请调用一次 AskUserQuestion 工具，questions 数组里放两个题：第一题多选（multiSelect 设为\ntrue）「你喜欢哪些水果？」选项依次只有 苹果、香蕉；第二题单选「你喜欢哪种颜色？」选项依次只有\n红、绿。拿到答案后只复述我的选择" {
				t.Fatalf("rewind watch = %+v", s.rw)
			}
			// Without restored input, a conversation choice must remain pending.
			s.watchRewind("not an input box")
			if !s.rw.open || s.rw.closed.IsZero() {
				t.Errorf("conversation choice was discarded: %+v", s.rw)
			}
		})
	}
}

// withStatusLine puts line in place of the sample's status line, whichever
// spinner glyph and word the capture happened to show.
func withStatusLine(t *testing.T, lines []string, line string) string {
	t.Helper()
	i, _ := statusLine(lines)
	if i < 0 {
		t.Fatal("sample has no status line")
	}
	out := append([]string(nil), lines...)
	out[i] = line
	return strings.Join(out, "\n")
}
