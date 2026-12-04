package chat

import (
	"bytes"
	"fmt"
	"log/slog"
	"maps"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"clauderc/internal/agent/discovery"
)

func TestHandbackLimits(t *testing.T) {
	path := filepath.Join(t.TempDir(), "handbacks.json")
	log := slog.New(slog.DiscardHandler)
	b := loadHandbacks(path, log)
	add := func(i int) bool {
		return b.add(discovery.Target{ID: fmt.Sprint(i), SessionID: "full"}, rewindMark{"u", "last"}, "original", "original", nil) != nil
	}
	if err := os.Mkdir(path+".tmp", 0700); err != nil {
		t.Fatal(err)
	}
	if add(0) || len(b.list("0")) != 0 {
		t.Fatal("published an unwritten offer")
	}
	if err := os.Remove(path + ".tmp"); err != nil {
		t.Fatal(err)
	}
	for i := range 20 {
		if !add(i) {
			t.Fatalf("refused offer %d", i)
		}
	}
	if add(20) {
		t.Fatal("accepted offer 21")
	}
	now := b.now()
	for i := range 1002 {
		b.Done[fmt.Sprint(i)] = handbackOutcome{State: handbackTaken, At: now.Add(time.Duration(i-1002) * time.Second)}
	}
	b.Done["expired"] = handbackOutcome{State: handbackTaken, At: now.Add(-31 * 24 * time.Hour)}
	prefix, seq := b.Prefix, b.Seq
	if !b.saveLocked() {
		t.Fatal("could not seed history")
	}
	b = loadHandbacks(path, log)
	if b.Prefix != prefix || b.Seq != seq || len(b.Done) != 1000 || b.Done["2"].State != handbackTaken || b.Done["1"].State != "" || b.Done["0"].State != "" || b.Done["expired"].State != "" {
		t.Fatal("prefix, sequence or pruned history did not survive restart")
	}
	oldResults := maps.Clone(b.Done)
	if err := os.Mkdir(path+".tmp", 0700); err != nil {
		t.Fatal(err)
	}
	if b.finish("0", b.Offers["0"][0], handbackOutcome{State: handbackVoid}) || !maps.Equal(b.Done, oldResults) || len(b.Offers["0"]) != 1 {
		t.Fatal("failed finish changed a previous result or removed the offer")
	}
	if err := os.Remove(path + ".tmp"); err != nil {
		t.Fatal(err)
	}
	if !b.finish("0", b.Offers["0"][0], handbackOutcome{State: handbackVoid}) || len(b.Done) != 1000 || b.Done["2"].State != "" {
		t.Fatal("finish did not evict the oldest result")
	}
	if !add(20) || b.list("20")[0].ID != fmt.Sprintf("%s%d", prefix, seq+1) {
		t.Fatal("new offer did not continue the sequence")
	}
	if fi, err := os.Stat(path); err != nil || fi.Mode().Perm() != 0600 {
		t.Fatalf("handbacks file mode: %v, %v", fi, err)
	}
}

func TestHandbackBadLedgerIsMovedAside(t *testing.T) {
	path := filepath.Join(t.TempDir(), "handbacks.json")
	var logs bytes.Buffer
	log := slog.New(slog.NewTextHandler(&logs, nil))
	b := loadHandbacks(path, log)
	for _, bad := range []string{"{", `{"prefix":"old-","offers":null,"done":{}}`} {
		if err := os.WriteFile(path, []byte(bad), 0600); err != nil {
			t.Fatal(err)
		}
		logs.Reset()
		next := loadHandbacks(path, log)
		backup, err := os.ReadFile(path + ".bad")
		if err != nil || string(backup) != bad || next.Prefix == b.Prefix || len(next.Offers) != 0 || len(next.Done) != 0 || strings.Count(logs.String(), "load handbacks failed") != 1 {
			t.Fatalf("backup=%q error=%v new prefix=%q log=%s", backup, err, next.Prefix, logs.String())
		}
		if again := loadHandbacks(path, log); again.Prefix != next.Prefix {
			t.Fatal("new ledger not written")
		}
		b = next
	}
}
