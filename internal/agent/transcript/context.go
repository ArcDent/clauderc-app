package transcript

import (
	"bytes"
	"encoding/json"
	"io"
	"os"
	"strings"
	"time"

	"clauderc/internal/protocol"
)

// Context windows as Claude Code 2.1.325 counts them: a model id ending in
// [1m] gets the long window, as do the models that have it natively;
// everything else, other vendors' models included, the standard one.
const (
	standardWindow = 200_000
	longWindow     = 1_000_000
)

// nativeLong lists the model id prefixes whose standard window is already
// the long one, from Claude Code's model table.
var nativeLong = []string{
	"claude-opus-4-7", "claude-opus-4-8", "claude-opus-5",
	"claude-sonnet-5", "claude-haiku-5", "claude-fable-5", "claude-mythos-5",
}

// contextTails are how much of the file end is searched for the last
// reply, branch and cache write, the larger one only when the smaller
// holds no reply or branch.
var contextTails = []int64{256 << 10, 4 << 20}

// WindowOf returns the context window of a model id.
func WindowOf(model string) int {
	m := strings.ToLower(strings.TrimSpace(model))
	if strings.HasSuffix(m, "[1m]") {
		return longWindow
	}
	// Ids through a router may carry a vendor prefix and dots: anthropic/claude-fable-5.2.
	m = strings.ReplaceAll(m[strings.LastIndex(m, "/")+1:], ".", "-")
	for _, p := range nativeLong {
		if m == p || strings.HasPrefix(m, p+"-") {
			return longWindow
		}
	}
	return standardWindow
}

// usageRecord holds the main-chain fields used by the session list.
type usageRecord struct {
	Timestamp      string            `json:"timestamp"`
	Subtype        string            `json:"subtype"`
	GitBranch      *string           `json:"gitBranch"`
	RequestedTTL   protocol.CacheTTL `json:"promptCacheRequested"`
	Type           string            `json:"type"`
	IsSidechain    bool              `json:"isSidechain"`
	RequestedModel string            `json:"requestedModel"`
	Message        json.RawMessage   `json:"message"`
}

type usageMessage struct {
	ID    string `json:"id"`
	Model string `json:"model"`
	Usage *struct {
		Creation struct {
			Hour int `json:"ephemeral_1h_input_tokens"`
		} `json:"cache_creation"`
		InputTokens              int `json:"input_tokens"`
		CacheCreationInputTokens int `json:"cache_creation_input_tokens"`
		CacheReadInputTokens     int `json:"cache_read_input_tokens"`
	} `json:"usage"`
}

// ContextOf returns how full the context window was after the last reply
// of the main chain in the transcript at path: the prompt of that reply,
// input plus cache reads and writes, as Claude Code's status line counts
// it. Nil when no reply is found near the end.
func ContextOf(path string) (*protocol.SessionContext, error) {
	tail, err := TailOf(path)
	return tail.Context, err
}

// Cache is when the session's last request went to Anthropic and how
// long its prompt cache lasts; nil when the transcript shows no cache
// write near its end.
type Cache struct {
	RequestAt time.Time
	TTL       protocol.CacheTTL
}

// Status includes a keep-alive only if the agent has one for this session.
func (c *Cache) Status(sentAt time.Time, keep *protocol.KeepAlive) *protocol.SessionCache {
	if c == nil {
		return nil
	}
	at := c.RequestAt
	if sentAt.After(at) {
		at = sentAt
	}
	ttl := 5 * time.Minute
	if c.TTL == protocol.CacheTTL1h {
		ttl = time.Hour
	}
	return &protocol.SessionCache{TTL: c.TTL, ExpiresAt: at.Add(ttl).UTC(), KeepAlive: keep}
}

// Tail is what the session list reads from the end of a transcript.
type Tail struct {
	Cache *Cache
	// Context is as ContextOf returns it.
	Context *protocol.SessionContext
	// Branch is the git branch of the last main-chain entry that records
	// one. Empty outside a git repository, where Claude Code records
	// "HEAD", and on a detached head.
	Branch string
}

// TailOf reads the context, branch and prompt cache in one pass over each tail.
func TailOf(path string) (Tail, error) {
	var t Tail
	fh, err := os.Open(path)
	if err != nil {
		return t, err
	}
	defer fh.Close()
	fi, err := fh.Stat()
	if err != nil {
		return t, err
	}
	branchSeen := false
	for _, tail := range contextTails {
		from := max(fi.Size()-tail, 0)
		buf := make([]byte, fi.Size()-from)
		if _, err := fh.ReadAt(buf, from); err != nil && err != io.EOF {
			return Tail{}, err
		}
		if from > 0 {
			// The first line is cut off.
			if i := bytes.IndexByte(buf, '\n'); i >= 0 {
				buf = buf[i+1:]
			} else {
				buf = nil
			}
		}
		t, branchSeen = scanTail(buf)
		if from == 0 || t.Context != nil && branchSeen {
			break
		}
	}
	return t, nil
}

func scanTail(buf []byte) (t Tail, branchSeen bool) {
	type reply struct {
		request          time.Time
		requested, write protocol.CacheTTL
	}
	replies := map[string]reply{}
	var prev, latest time.Time
	var written protocol.CacheTTL
	for line := range bytes.SplitSeq(buf, []byte{'\n'}) {
		var r usageRecord
		if json.Unmarshal(line, &r) != nil || r.IsSidechain {
			continue
		}
		before := prev
		at, err := time.Parse(time.RFC3339Nano, r.Timestamp)
		if err == nil {
			prev = at
		}
		if r.GitBranch != nil {
			branchSeen = true
			t.Branch = *r.GitBranch
			if t.Branch == "HEAD" {
				t.Branch = ""
			}
		}
		if r.Type == "system" && r.Subtype == "away_summary" && t.Cache != nil && at.After(t.Cache.RequestAt) {
			t.Cache.RequestAt = at
			latest = at
		}
		var m usageMessage
		if r.Type != "assistant" || json.Unmarshal(r.Message, &m) != nil {
			continue
		}
		id := m.ID
		group, seen := replies[id]
		if !seen {
			group.request = before
			if before.IsZero() {
				group.request = at
			}
		}
		if r.RequestedTTL != "" {
			group.requested = r.RequestedTTL
		}
		u := m.Usage
		if u != nil && u.CacheCreationInputTokens > 0 {
			group.write = protocol.CacheTTL5m
			if u.Creation.Hour > 0 {
				group.write = protocol.CacheTTL1h
			}
		}
		if id != "" {
			replies[id] = group
		}
		if u == nil {
			continue
		}
		// Synthetic replies, such as a usage limit message, are written by
		// Claude Code itself: no request went to Anthropic.
		used := u.InputTokens + u.CacheCreationInputTokens + u.CacheReadInputTokens
		if used == 0 || m.Model == "<synthetic>" {
			continue
		}
		model := r.RequestedModel
		if model == "" {
			model = m.Model
		}
		t.Context = &protocol.SessionContext{UsedTokens: used, WindowTokens: WindowOf(model)}
		if u.CacheCreationInputTokens <= 0 && u.CacheReadInputTokens <= 0 {
			continue
		}
		if group.request.Before(latest) {
			continue
		}
		latest = group.request
		if group.write != "" {
			written = group.write
			if group.requested != "" {
				written = group.requested
			}
		}
		if group.request.IsZero() {
			t.Cache = nil
			continue
		}
		if written != "" {
			ttl := group.requested
			if ttl == "" {
				ttl = written
			}
			t.Cache = &Cache{RequestAt: group.request, TTL: ttl}
		}
	}
	return t, branchSeen
}
