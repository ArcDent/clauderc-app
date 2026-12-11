package transcript

import (
	"fmt"
	"time"

	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"

	"clauderc/internal/protocol"
)

func TestWindowOf(t *testing.T) {
	for model, want := range map[string]int{
		"claude-opus-5-5":            longWindow,
		"claude-opus-4-7":            longWindow,
		"claude-fable-5-2":           longWindow,
		"anthropic/claude-fable-5.2": longWindow,
		"claude-sonnet-5-5-20261001": longWindow,
		"claude-opus-4-5":            standardWindow,
		"claude-opus-4-5[1m]":        longWindow,
		"claude-sonnet-4-6":          standardWindow,
		"claude-opus-4-70":           standardWindow,
		"deepseek-v4.1-flash":        standardWindow,
		"deepseek-v4.1-flash[1m]":    longWindow,
		"":                           standardWindow,
	} {
		if got := WindowOf(model); got != want {
			t.Errorf("WindowOf(%q) = %d, want %d", model, got, want)
		}
	}
}

func reply(model, requested string, input, write, read int, sidechain bool) string {
	side := "false"
	if sidechain {
		side = "true"
	}
	req := ""
	if requested != "" {
		req = `"requestedModel":"` + requested + `",`
	}
	return `{"type":"assistant","isSidechain":` + side + `,` + req + `"message":{"model":"` + model + `","content":[],"usage":{"input_tokens":` +
		strconv.Itoa(input) + `,"cache_creation_input_tokens":` + strconv.Itoa(write) + `,"cache_read_input_tokens":` + strconv.Itoa(read) + `,"output_tokens":9}}}`
}

func writeLines(t *testing.T, lines ...string) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "s.jsonl")
	if err := os.WriteFile(path, []byte(strings.Join(lines, "\n")+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	return path
}

func TestTailOfTakesTheLastMainReply(t *testing.T) {
	path := writeLines(t,
		`{"type":"user","message":{"role":"user","content":"hi"}}`,
		reply("claude-opus-4-5", "", 10, 20, 30, false),
		reply("deepseek-v4.1-flash", "deepseek-v4.1-flash[1m]", 2, 1118, 148085, false),
		// A subagent's reply and Claude Code's own error reply do not count.
		reply("claude-haiku-4-5", "", 1, 1, 900000, true),
		`{"type":"assistant","message":{"model":"<synthetic>","content":[],"usage":{"input_tokens":0,"output_tokens":0}}}`,
		`{"type":"system","subtype":"turn_duration"}`,
	)
	tail, err := TailOf(path)
	got := tail.Context
	want := protocol.SessionContext{UsedTokens: 149205, WindowTokens: longWindow}
	if err != nil || got == nil || *got != want {
		t.Fatalf("TailOf.Context = %+v, %v; want %+v", got, err, want)
	}
}

func TestTailOfWithoutReply(t *testing.T) {
	path := writeLines(t, `{"type":"user","message":{"role":"user","content":"hi"}}`)
	if got, err := TailOf(path); err != nil || got.Context != nil {
		t.Errorf("TailOf.Context = %+v, %v; want nil", got.Context, err)
	}
	if _, err := TailOf(filepath.Join(t.TempDir(), "missing.jsonl")); err == nil {
		t.Error("missing file: no error")
	}
}

func TestTailOfLooksFurtherBehindLongLines(t *testing.T) {
	// A pasted image makes a user line longer than the first tail.
	big := `{"type":"user","message":{"role":"user","content":"` + strings.Repeat("x", int(contextTails[0])+10) + `"}}`
	path := writeLines(t, reply("claude-opus-5-5", "claude-opus-5-5", 5, 0, 70000, false), big)
	tail, err := TailOf(path)
	got := tail.Context
	if err != nil || got == nil || got.UsedTokens != 70005 || got.WindowTokens != longWindow {
		t.Errorf("TailOf.Context = %+v, %v", got, err)
	}
}
func TestForkSourceText(t *testing.T) {
	marker := func(who string) string {
		return "<task-notification>\n<fork-source>\nThis session began as a fork (copy) of another session that is still running: " +
			who + " The conversation up to 2026-11-19T00:26:00.224Z is shared history with it.\n</fork-source>\n</task-notification>"
	}
	for _, tc := range []struct{ who, want string }{
		{"a session whose self-reported name is 'repo work'.", "以上来自「repo work」"},
		{"a session whose self-reported name is 'it's done'.", "以上来自「it's done」"},
		{"a session whose self-reported name is ''.", "以上来自另一个会话"},
		{"an unnamed session.", "以上来自另一个会话"},
	} {
		if got := taskNotificationText(marker(tc.who)); got != tc.want {
			t.Errorf("%q: got %q, want %q", tc.who, got, tc.want)
		}
	}
}

func TestTailCache(t *testing.T) {
	at := time.Date(2026, 12, 9, 11, 0, 0, 0, time.UTC)
	line := func(min int, fields string) string {
		return fmt.Sprintf(`{"timestamp":%q,%s}`, at.Add(time.Duration(min)*time.Minute).Format(time.RFC3339), fields)
	}
	user := line(0, `"type":"user"`)
	write := line(2, `"type":"assistant","promptCacheRequested":"1h","message":{"id":"a","usage":{"cache_creation_input_tokens":100}}`)
	hit := line(3, `"type":"assistant","message":{"id":"a","usage":{"cache_read_input_tokens":100}}`)
	next := line(8, `"type":"assistant","message":{"id":"b","usage":{"cache_read_input_tokens":100}}`)
	short := line(8, `"type":"assistant","message":{"id":"b","usage":{"cache_creation_input_tokens":10}}`)
	late := line(9, `"type":"assistant","message":{"id":"a","usage":{"cache_read_input_tokens":100}}`)
	breakdown := line(2, `"type":"assistant","message":{"usage":{"cache_creation_input_tokens":123,"cache_creation":{"ephemeral_1h_input_tokens":123}}}`)
	summary := line(10, `"type":"system","subtype":"away_summary","message":"recap"`)
	for _, tc := range []struct {
		name       string
		lines      []string
		requestMin int
		ttl        protocol.CacheTTL
	}{
		{"first record of reply", []string{user, line(1, `"type":"user","isSidechain":true`), write, line(2, `"type":"assistant","message":{"id":"other","usage":{"input_tokens":1}}`), hit}, 0, protocol.CacheTTL1h},
		{"older fragment after short write", []string{user, write, line(7, `"type":"user"`), short, late}, 7, protocol.CacheTTL5m},
		{"hit after interleaved writes", []string{user, write, short, late, line(10, `"type":"assistant","message":{"id":"c","usage":{"cache_read_input_tokens":10}}`)}, 9, protocol.CacheTTL5m},
		{"hit inherits write", []string{user, breakdown, line(7, `"type":"user"`), next}, 7, protocol.CacheTTL1h},
		{"equal request time keeps later reply", []string{write, short, late}, 2, protocol.CacheTTL5m},
		{"late write before newer hit", []string{user, line(2, `"type":"assistant","message":{"id":"a"}`), next, line(9, `"type":"assistant","promptCacheRequested":"1h","message":{"id":"a","usage":{"cache_creation_input_tokens":100}}`)}, 2, protocol.CacheTTL1h},
		{"away summary before late write", []string{user, line(2, `"type":"assistant","message":{"id":"a"}`), next, summary,
			line(11, `"type":"assistant","promptCacheRequested":"1h","message":{"id":"a","usage":{"cache_creation_input_tokens":100}}`)}, 10, protocol.CacheTTL1h},
		{"missing predecessor", []string{write, hit}, 2, protocol.CacheTTL1h},
		{"old predecessor", []string{line(-4, `"type":"user"`), write, hit}, -4, protocol.CacheTTL1h},
		{"read only", []string{strings.Replace(write, `"type":`, `"isSidechain":true,"type":`, 1), hit, next}, 0, ""},
		{"away summary", []string{user, write, hit, summary, line(20, `"type":"system","subtype":"away_summary","isSidechain":true`)}, 10, protocol.CacheTTL1h},
		{"last reply requests short cache", []string{user, write, strings.Replace(next, `"type":`, `"promptCacheRequested":"5m","type":`, 1)}, 2, protocol.CacheTTL5m},
		{"api request before metadata", []string{user, line(1, `"type":"api-request"`), `{"type":"permission-mode"}`, `{"type":"custom-title"}`, write}, 1, protocol.CacheTTL1h},
		{"uncached reply", []string{user, write, line(19, `"type":"user"`), line(20, `"type":"assistant","promptCacheRequested":"5m","message":{"usage":{"input_tokens":42}}`)}, 0, protocol.CacheTTL1h},
		{"group requested ttl", []string{user, write, line(7, `"type":"user"`), strings.Replace(next, `"type":`, `"promptCacheRequested":"5m","type":`, 1), next}, 7, protocol.CacheTTL5m},
		{"no timestamp", []string{`{"type":"assistant","message":{"usage":{"cache_creation_input_tokens":1}}}`}, 0, ""},
		{"synthetic reply sends nothing", []string{user, write, hit, line(30, `"type":"user"`),
			line(31, `"type":"assistant","message":{"id":"s","model":"<synthetic>","usage":{"input_tokens":0,"cache_read_input_tokens":0}}`)}, 0, protocol.CacheTTL1h},
	} {
		t.Run(tc.name, func(t *testing.T) {
			tail, err := TailOf(writeLines(t, tc.lines...))
			if err != nil {
				t.Fatal(err)
			}
			c := tail.Cache
			if tc.ttl == "" {
				if c != nil {
					t.Fatalf("read-only cache = %+v", c)
				}
				return
			}
			want := at.Add(time.Duration(tc.requestMin) * time.Minute)
			if c == nil || c.TTL != tc.ttl || !c.RequestAt.Equal(want) {
				t.Fatalf("cache = %+v, want %v at %v", c, tc.ttl, want)
			}
		})
	}
}
