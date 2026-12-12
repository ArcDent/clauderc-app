package attach

import (
	"fmt"
	"reflect"
	"strings"
	"testing"

	"clauderc/internal/protocol"
)

func TestModelPickerAndConfirmation341CaseInsensitive(t *testing.T) {
	picker := screenOf(t, "model-picker-341.txt")
	want := []PickerItem{
		{Number: 1, Label: "Default (recommended)", Description: "Opus 5.5 · Best for everyday, complex tasks"},
		{Number: 2, Label: "Opus 5.5", Description: "For complex work and everyday tasks"},
		{Number: 3, Label: "Sonnet 5.5", Description: "Most efficient for simpler tasks"},
		{Number: 4, Label: "Fable 5.2", Description: "For your toughest challenges"},
		{Number: 5, Label: "Haiku 5.5", Description: "Fastest for quick answers", Current: true, Cursor: true},
	}
	for _, c := range []struct{ name, title, hint string }{
		{"original", "Select model", pickerHint},
		{"upper", "SELECT MODEL", "S TO USE THIS SESSION ONLY"},
		{"lower", "select model", pickerHint},
	} {
		t.Run("picker/"+c.name, func(t *testing.T) {
			screen := strings.Replace(strings.Replace(picker, "Select model", c.title, 1), pickerHint, c.hint, 1)
			items, ok := ParsePicker(screen)
			if !ok || !PickerOpen(screen) || len(items) != len(want) {
				t.Fatalf("picker = %+v, %v, open = %v", items, ok, PickerOpen(screen))
			}
			for i, item := range items {
				description := item.Description
				item.Description = want[i].Description
				if item != want[i] {
					t.Errorf("item %d = %+v, want %+v", i, item, want[i])
				}
				t.Run(fmt.Sprintf("description/%d", i+1), func(t *testing.T) {
					if description != want[i].Description {
						t.Errorf("description = %q, want %q", description, want[i].Description)
					}
				})
			}
		})
	}
	for name, screen := range map[string]string{
		"title not standalone": strings.Replace(picker, "  Select model", "  About Select model", 1),
		"missing hint":         strings.Replace(picker, pickerHint, "", 1),
	} {
		t.Run("picker/"+name, func(t *testing.T) {
			if PickerOpen(screen) {
				t.Error("invalid picker recognized")
			}
			if name == "title not standalone" {
				if _, ok := ParsePicker(screen); ok {
					t.Error("picker parsed without its standalone title")
				}
			}
		})
	}

	confirmation := screenOf(t, "model-confirm-341.txt")
	for _, c := range []struct{ name, title, yes, no string }{
		{"original", "Switch model?", "Yes, switch to", "No, go back"},
		{"upper", "SWITCH MODEL?", "YES, SWITCH TO", "NO, GO BACK"},
		{"lower", "switch model?", "yes, switch to", "no, go back"},
	} {
		t.Run("confirmation/"+c.name, func(t *testing.T) {
			screen := strings.Replace(confirmation, "Switch model?", c.title, 1)
			screen = strings.Replace(strings.Replace(screen, "Yes, switch to", c.yes, 1), "No, go back", c.no, 1)
			if !ConfirmOpen(screen) || !ConfirmSelected(screen) {
				t.Fatal("selected confirmation not recognized")
			}
			m := confirmOption.FindStringSubmatch("  ❯ 1. " + c.yes + " Opus 5.5 (default)")
			if len(m) != 3 || m[2] != "Opus 5.5 (default)" {
				t.Fatalf("model name changed: %q", m)
			}
			no := strings.Replace(strings.Replace(screen, "❯ 1.", "  1.", 1), "    2.", "  ❯ 2.", 1)
			if !ConfirmOpen(no) || ConfirmSelected(no) {
				t.Error("No cursor was not preserved")
			}
		})
	}
	for name, screen := range map[string]string{
		"title not at start": strings.Replace(confirmation, "  Switch model?", "  About Switch model?", 1),
		"option out of span": strings.Replace(confirmation, "  ❯ 1.", "\n  ❯ 1.", 1),
		"wrong option":       strings.Replace(confirmation, "❯ 1.", "❯ 3.", 1),
		"prompt below":       confirmation + "\n❯ another prompt",
	} {
		t.Run("confirmation/"+name, func(t *testing.T) {
			if ConfirmOpen(screen) || ConfirmSelected(screen) {
				t.Error("invalid confirmation recognized")
			}
		})
	}
}

func TestTrustRows341CaseInsensitive(t *testing.T) {
	screen := screenOf(t, "trust-341.txt")
	for _, c := range []struct{ name, yes, no string }{
		{"original", "Yes, I trust this folder", "No, exit"},
		{"upper", "YES, I TRUST THIS FOLDER", "NO, EXIT"},
		{"lower", "yes, i trust this folder", "no, exit"},
		{"proceed upper", "YES, PROCEED", "NO, EXIT"},
		{"proceed lower", "yes, proceed", "no, exit"},
	} {
		t.Run(c.name, func(t *testing.T) {
			text := strings.Replace(strings.Replace(screen, "Yes, I trust this folder", c.yes, 1), "No, exit", c.no, 1)
			at, yes, ok := trustRows(strings.Split(text, "\n"))
			if !ok || at != 13 || yes != 14 {
				t.Errorf("trust rows = %d, %d, %v, want 13, 14, true", at, yes, ok)
			}
		})
	}
	for name, text := range map[string]string{
		"missing cursor": strings.Replace(screen, "❯ No, exit", "  No, exit", 1),
		"missing no":     strings.Replace(screen, "No, exit", "", 1),
	} {
		t.Run(name, func(t *testing.T) {
			if _, _, ok := trustRows(strings.Split(text, "\n")); ok {
				t.Error("incomplete trust prompt recognized")
			}
		})
	}
}

func TestInputSuggestion341(t *testing.T) {
	screen := screenOf(t, "input-idle-341.txt")
	for _, c := range []struct {
		name, screen, suggestion string
		strip                    bool
	}{
		{"idle", screen, "", false},
		{"suggestion", screen, "Try /model", true},
		{"upper suggestion", screen, "TRY /MODEL", true},
		{"lower suggestion", screen, "try /model", true},
		{"missing prompt", strings.Replace(screen, "❯\u00a0", " \u00a0", 1), "Try /model", false},
		{"missing top rule", strings.Replace(screen, "\n─", "\n ", 1), "Try /model", false},
	} {
		t.Run(c.name, func(t *testing.T) {
			text := strings.Replace(c.screen, "\u00a0\n", "\u00a0\x1b[2m"+c.suggestion+"\x1b[22m\n", 1)
			s := NewScreen(40, 120)
			s.Write([]byte(strings.ReplaceAll(text, "\n", "\r\n") + "\x1b[35;3H"))
			v := s.View()
			if v.Row != 34 || v.Col != 2 || !v.Cursor {
				t.Fatalf("input cursor = (%d, %d), visible = %v", v.Row, v.Col, v.Cursor)
			}
			if v.Lines[34] != strings.Split(c.screen, "\n")[34]+c.suggestion {
				t.Errorf("visible input = %q", v.Lines[34])
			}
			want := v.Lines[34]
			if c.strip {
				want = "❯\u00a0"
			}
			if got := strings.Split(v.Text(), "\n")[34]; got != want {
				t.Errorf("automatic input = %q, want %q", got, want)
			}
		})
	}
}

func TestPermissionMode341CaseInsensitive(t *testing.T) {
	for _, c := range []struct {
		name, glyph, hint string
		want              protocol.PermissionMode
	}{
		{"default", "⏸", "manual mode on", protocol.PermissionDefault},
		{"acceptEdits", "⏵⏵", "accept edits on", protocol.PermissionAcceptEdits},
		{"plan", "⏸", "plan mode on", protocol.PermissionPlan},
		{"auto", "⏵⏵", "auto mode on", protocol.PermissionAuto},
		{"bypassPermissions", "⏵⏵", "bypass permissions on", protocol.PermissionBypass},
	} {
		t.Run(c.name, func(t *testing.T) {
			screen := screenOf(t, "mode-"+c.name+"-341.txt")
			for _, text := range []string{screen, strings.Replace(screen, c.hint, strings.ToUpper(c.hint), 1), strings.Replace(screen, c.hint, strings.ToLower(c.hint), 1)} {
				if mode, ok := ParseMode(text); !ok || mode != c.want {
					t.Errorf("mode = %q, %v, want %q", mode, ok, c.want)
				}
			}
			for _, glyph := range []string{"", "⏵", "⏹"} {
				if _, ok := ParseMode(strings.Replace(screen, c.glyph+" ", glyph+" ", 1)); ok {
					t.Errorf("mode recognized with glyph %q", glyph)
				}
			}
		})
	}
}

func TestRewindCurrentAndOptions341CaseInsensitive(t *testing.T) {
	list := screenOf(t, "rewind-list-341.txt")
	for _, current := range []string{"(current)", "(CURRENT)"} {
		t.Run(current, func(t *testing.T) {
			screen := strings.Replace(list, "(current)", current, 1)
			got, ok := ParseRewindList(screen)
			want := []RewindRow{
				{Text: "请调用 AskUserQuestion 工具问我一个多选题（multiSelect 设为 true）：你喜欢哪些水果？选项依次只有：苹果、香蕉…"},
				{Text: "请调用一次 AskUserQuestion 工具，questions 数组里放两个题：第一题多选（multiSelect 设为 true）「你喜欢哪些水…"},
				{Text: current, Cursor: true},
			}
			if !ok || !reflect.DeepEqual(got.Rows, want) || got.Above != 0 || got.Below != 0 {
				t.Errorf("list = %+v, %v, want rows %+v", got, ok, want)
			}
			if RewindRowMatches(current, current) {
				t.Error("current marker was treated as a user message")
			}
		})
	}
	if _, ok := ParseRewindList(strings.Replace(list, "(current)", "current", 1)); ok {
		t.Error("current marker recognized without parentheses")
	}
	options := screenOf(t, "rewind-options-341.txt")
	for _, label := range []string{"Restore conversation", "RESTORE CONVERSATION", "restore conversation"} {
		t.Run(label, func(t *testing.T) {
			screen := strings.Replace(options, "Restore conversation", label, 1)
			got, ok := ParseRewindOptions(screen)
			want := []RewindOption{{1, label, true}, {2, "Summarize from here", false}, {3, "Summarize up to here", false}, {4, "Never mind", false}}
			if !ok || !reflect.DeepEqual(got.Options, want) || got.Picked != "" || RewindQuote(screen) != rewindQuote341 {
				t.Errorf("options = %+v, %v, quote = %q", got, ok, RewindQuote(screen))
			}
		})
	}
	for name, screen := range map[string]string{"list": list, "options": options} {
		t.Run("missing rule/"+name, func(t *testing.T) {
			lines := strings.Split(screen, "\n")
			for i, line := range lines {
				if strings.HasPrefix(line, "▔") {
					lines[i] = ""
				}
			}
			text := strings.Join(lines, "\n")
			if _, ok := ParseRewindList(text); ok {
				t.Error("list recognized without its top rule")
			}
			if _, ok := ParseRewindOptions(text); ok || RewindQuote(text) != "" {
				t.Error("options or quote recognized without the top rule")
			}
		})
	}
}

func TestRewindHintsCaseInsensitive(t *testing.T) {
	for _, c := range []struct{ name, sample, old, replacement string }{
		{"options instruction", "rewind-options-341.txt", "Restore to the point before", "RESTORE TO THE POINT BEFORE"},
		{"navigation hint", "rewind-list-341.txt", "to navigate", "TO NAVIGATE"},
		{"list instruction", "rewind-list-341.txt", "  Restore the code", "    RESTORE THE CODE"},
		{"list title", "rewind-list-341.txt", "  Rewind\n", "  REWIND\n"},
		{"options title", "rewind-options-341.txt", "  Rewind\n", "  rewind\n"},
	} {
		t.Run(c.name, func(t *testing.T) {
			screen := strings.Replace(screenOf(t, c.sample), c.old, c.replacement, 1)
			if c.sample == "rewind-options-341.txt" {
				opts, ok := ParseRewindOptions(screen)
				if !ok || len(opts.Options) != 4 || opts.Options[0] != (RewindOption{1, "Restore conversation", true}) || RewindQuote(screen) != rewindQuote341 {
					t.Fatalf("options = %+v, %v, quote = %q", opts, ok, RewindQuote(screen))
				}
			} else {
				list, ok := ParseRewindList(screen)
				if !ok || len(list.Rows) != 3 || list.Rows[2] != (RewindRow{RewindCurrent, true}) || list.Above != 0 || list.Below != 0 {
					t.Fatalf("list = %+v, %v", list, ok)
				}
			}
		})
	}
}
