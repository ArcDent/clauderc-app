package usage

import (
	"context"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

const accountJSON = `{"oauthAccount":{"accountUuid":"account-42","emailAddress":"person@example.com","organizationType":"claude_max","organizationRateLimitTier":"default_claude_max_5x"}}`

func writeAccount(t *testing.T, path, data string) {
	t.Helper()
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte(data), 0o600); err != nil {
		t.Fatal(err)
	}
}

func TestAccountFromDefaultClaudeDir(t *testing.T) {
	home := t.TempDir()
	t.Setenv("HOME", home)
	f := newFixture(t)
	f.h.opts.ClaudeDir = filepath.Join(home, ".claude")
	writeAccount(t, filepath.Join(home, ".claude.json"), accountJSON)
	got := f.h.Get(context.Background()).Account
	if got == nil || got.ID != "account-42" || got.Email != "person@example.com" || got.Plan != "Max 5x" {
		t.Fatalf("account = %+v", got)
	}
}

func TestAccountFromCustomClaudeDir(t *testing.T) {
	f := newFixture(t)
	writeAccount(t, filepath.Join(f.h.opts.ClaudeDir, ".claude.json"), strings.ReplaceAll(accountJSON, "claude_max", "claude_pro"))
	got := f.h.Get(context.Background()).Account
	if got == nil || got.Plan != "Pro 5x" || got.ID != "account-42" || got.Email != "person@example.com" {
		t.Fatalf("account = %+v", got)
	}
}

func TestAccountPlan(t *testing.T) {
	for _, tt := range []struct{ kind, tier, want string }{
		{"claude_pro", "default_claude_pro", "Pro"},
		{"claude_max", "default_claude_max_20x", "Max 20x"},
		{"", "default_claude_max_5x", ""},
	} {
		t.Run(tt.want, func(t *testing.T) {
			f := newFixture(t)
			data := strings.Replace(accountJSON, "\"claude_max\"", "\""+tt.kind+"\"", 1)
			data = strings.Replace(data, "default_claude_max_5x", tt.tier, 1)
			writeAccount(t, filepath.Join(f.h.opts.ClaudeDir, ".claude.json"), data)
			got := f.h.Get(context.Background()).Account
			if got == nil || got.Plan != tt.want {
				t.Fatalf("account = %+v, want plan %q", got, tt.want)
			}
		})
	}
}

func TestAccountAbsentWithoutLogin(t *testing.T) {
	f := newFixture(t)
	writeAccount(t, filepath.Join(f.h.opts.ClaudeDir, ".claude.json"), accountJSON)
	f.h.Get(context.Background())
	f.err = ErrNoLogin
	f.later()
	if got := f.h.Get(context.Background()); got.Account != nil {
		t.Fatalf("logged out account = %+v", got.Account)
	}
}

func TestAccountUnreadableIsAbsent(t *testing.T) {
	for _, data := range []string{"{}", `{"oauthAccount":null}`, `{"oauthAccount":"person@example.com"}`} {
		f := newFixture(t)
		writeAccount(t, filepath.Join(f.h.opts.ClaudeDir, ".claude.json"), data)
		if got := f.h.Get(context.Background()); got.Account != nil {
			t.Fatalf("unreadable account = %+v", got.Account)
		}
		if strings.Contains(f.logs.String(), "person@example.com") {
			t.Fatalf("email reached log: %s", f.logs.String())
		}
	}
}

func TestAccountSurvivesUsageFailureWithoutLoggingEmail(t *testing.T) {
	f := newFixture(t)
	writeAccount(t, filepath.Join(f.h.opts.ClaudeDir, ".claude.json"), accountJSON)
	f.status.Store(http.StatusUnauthorized)
	got := f.h.Get(context.Background())
	if got.Account == nil || got.Account.Email != "person@example.com" || got.Stale == "" {
		t.Fatalf("failed usage = %+v", got)
	}
	f.later()
	f.status.Store(http.StatusInternalServerError)
	f.h.Get(context.Background())
	if strings.Contains(f.logs.String(), "person@example.com") {
		t.Fatalf("email reached log: %s", f.logs.String())
	}
}

func TestAccountFailureDoesNotReuseOtherOrUnknownAccountUsage(t *testing.T) {
	for name, data := range map[string]string{
		"changed": strings.Replace(accountJSON, "account-42", "account-99", 1),
		"unknown": `{}`,
	} {
		t.Run(name, func(t *testing.T) {
			f := newFixture(t)
			path := filepath.Join(f.h.opts.ClaudeDir, ".claude.json")
			writeAccount(t, path, accountJSON)
			if first := f.h.Get(context.Background()); first.FiveHour == nil {
				t.Fatal("initial usage missing")
			}
			writeAccount(t, path, data)
			f.later()
			f.status.Store(http.StatusUnauthorized)
			got := f.h.Get(context.Background())
			if got.Stale == "" || got.FiveHour != nil || got.SevenDay != nil || got.FetchedAt != nil {
				t.Fatalf("unrelated account reused usage: %+v", got)
			}
		})
	}
}
