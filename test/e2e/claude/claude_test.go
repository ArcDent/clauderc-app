//go:build e2e

// Package claude runs the agent against the real Claude Code (task 10.6)
// through the protocol methods the phone uses, replacing the scenarios of
// scripts/e2e-claude/run.py. It starts real background sessions, so it is
// left out of go test ./... and run by hand after upgrading Claude Code,
// with the claude the agent runs:
//
//	CLAUDERC_E2E_CLAUDE=$(npm prefix -g)/bin/claude go test -tags e2e -v -timeout 40m ./test/e2e/claude/...
//
// CLAUDERC_E2E_CLAUDE is the claude command to use, "claude" by default;
// it must not point claude at a gateway, and neither must the environment:
// a session launched with ANTHROPIC_BASE_URL set, as in a Claude Code
// session's shell or through a wrapper that exports it, is a gateway
// session the account login is refused for (No LLM gateway).
// CLAUDERC_E2E_BASE_URL and CLAUDERC_E2E_API_KEY start every session on
// that custom endpoint instead, for a machine without the account login;
// TestCreateAuth is then skipped.
// Every scenario creates its own session through session.create, in a
// fresh directory under .local/e2e-ws/, launched with --effort low and
// --permission-mode manual unless testing the default, and stops and
// removes it at the end. Sessions that existed before are never touched, and
// ~/.claude/settings.json must stay unmodified.
package claude

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"image"
	"image/color"
	"image/jpeg"
	"log/slog"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"clauderc/internal/agent"
	"clauderc/internal/agent/attach"
	"clauderc/internal/agent/chat"
	"clauderc/internal/agent/discovery"
	"clauderc/internal/agent/lifecycle"
	"clauderc/internal/agent/transcript"
	"clauderc/internal/protocol"
)

// launchMode picks what a test session starts with on top of the account
// login that session.create gives a request without endpoint.
type launchMode int

const (
	// plain asks before every tool and thinks little.
	plain launchMode = iota
	// safe adds --safe-mode, which leaves out every skill, plugin and
	// custom command: its slash popup holds built-ins only.
	safe
	// noMode starts without a permission-mode flag, so the agent's default
	// applies. Without a custom endpoint it starts on the default profile:
	// the account login reads no user settings, where Claude Code keeps the
	// bypassPermissions consent.
	noMode
	// shortCache forces 5-minute prompt caching. Its --settings comes after
	// the account login's and replaces it, so it points claude back at the
	// first-party API itself: otherwise the gateway in claude's own
	// environment is used with the login, and refused.
	shortCache
	// lightTheme starts on the light theme, replacing the account login's
	// --settings as shortCache does. On a custom endpoint the test sets the
	// theme in its workspace instead. Sonnet, as Haiku sessions showed no
	// input suggestions.
	lightTheme
)

const shortCacheSettings = `{"env":{"ANTHROPIC_BASE_URL":"https://api.anthropic.com","FORCE_PROMPT_CACHING_5M":"1"}}`

const lightThemeSettings = `{"theme":"light","model":"sonnet","env":{"ANTHROPIC_BASE_URL":"https://api.anthropic.com"}}`

// endpoint is the custom endpoint of CLAUDERC_E2E_BASE_URL and
// CLAUDERC_E2E_API_KEY; with url empty sessions start on the account login.
var endpoint = struct{ url, key string }{os.Getenv("CLAUDERC_E2E_BASE_URL"), os.Getenv("CLAUDERC_E2E_API_KEY")}

// plainFlags are the extra launch flags of plain.
var plainFlags = []string{"--permission-mode", "manual", "--effort", "low"}

const client = "c-e2e"

// longTask keeps a session busy for a while without tools.
const longTask = "请写一篇约 2000 字的中文文章，主题是%s，直接输出正文，不要使用任何工具"

type harness struct {
	t    *testing.T
	src  discovery.Source
	life *lifecycle.Handler
	// safeLife and noModeLife launch safe and noMode sessions; life serves
	// every other request.
	safeLife   *lifecycle.Handler
	noModeLife *lifecycle.Handler
	chats      *chat.Handler
	root       string // repository root
	// launch is the handlers' Options.Dir, under the repository.
	launch string

	mu     sync.Mutex
	events []protocol.Envelope
	seq    int
}

var (
	setupOnce sync.Once
	shared    *harness
	baseline  map[string]bool
	settings  string
	before    time.Time
	created   []string
	createdMu sync.Mutex
)

func TestMain(m *testing.M) {
	code := m.Run()
	if shared != nil {
		shared.chats.Close()
		// The cache picked up the machine's own launch templates.
		_ = os.RemoveAll(filepath.Dir(shared.src.ProfilesFile))
		// The launch directory sits in the repository and may hold the keys
		// of a custom endpoint.
		_ = os.RemoveAll(shared.launch)
		if left := shared.leftovers(); len(left) > 0 {
			fmt.Fprintln(os.Stderr, "未能清理的测试会话：", strings.Join(left, " "))
			code = 1
		}
		if info, err := os.Stat(settings); err == nil && !info.ModTime().Equal(before) {
			fmt.Fprintln(os.Stderr, "~/.claude/settings.json 被改动了")
			code = 1
		}
	}
	os.Exit(code)
}

// h returns the harness shared by all scenarios, built on first use.
func h(t *testing.T) *harness {
	t.Helper()
	setupOnce.Do(func() { shared = newHarness(t) })
	if shared == nil {
		t.Fatal("harness setup failed")
	}
	return shared
}

func newHarness(t *testing.T) *harness {
	if os.Getenv("ANTHROPIC_BASE_URL") != "" && endpoint.url == "" {
		t.Fatal("环境里有 ANTHROPIC_BASE_URL，账户登录的会话会以 No LLM gateway 被拒，请在不带它的环境里运行")
	}
	claude := os.Getenv("CLAUDERC_E2E_CLAUDE")
	if claude == "" {
		claude = "claude"
	}
	home, err := os.UserHomeDir()
	if err != nil {
		t.Fatal(err)
	}
	_, self, _, _ := runtime.Caller(0)
	cache, err := os.MkdirTemp("", "clauderc-e2e-")
	if err != nil {
		t.Fatal(err)
	}
	profiles := filepath.Join(cache, "profiles.json")
	x := &harness{
		t:    t,
		src:  discovery.Source{ClaudePath: claude, ClaudeDir: filepath.Join(home, ".claude"), ProfilesFile: profiles},
		root: filepath.Join(filepath.Dir(self), "..", "..", ".."),
	}
	settings = filepath.Join(home, ".claude", "settings.json")
	if info, err := os.Stat(settings); err == nil {
		before = info.ModTime()
	}
	targets, err := x.src.Targets(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	baseline = map[string]bool{}
	for _, tg := range targets {
		baseline[tg.ID] = true
	}
	// Under the repository, which the user trusts, so the account login
	// adds the user's skills without answering Claude Code's trust prompt
	// for them first.
	dir := filepath.Join(x.root, ".local", "e2e-ws", "launch")
	x.launch = dir
	// The errors behind an internal failure go to stderr, so a failed
	// create says why.
	logger := slog.New(slog.NewTextHandler(os.Stderr, nil))
	x.life = lifecycle.New(lifecycle.Options{Source: x.src, Dir: dir, ExtraFlags: plainFlags, Logger: logger})
	x.safeLife = lifecycle.New(lifecycle.Options{Source: x.src, Dir: dir, ExtraFlags: append(slices.Clone(plainFlags), "--safe-mode"), Logger: logger})
	x.noModeLife = lifecycle.New(lifecycle.Options{Source: x.src, Dir: dir, ExtraFlags: []string{"--effort", "low"}, Logger: logger})
	x.chats = chat.New(chat.Options{
		Source:              x.src,
		Push:                agent.PusherFunc(x.push),
		Waker:               x.life,
		Forker:              x.life,
		Attach:              attach.Options{Linger: 2 * time.Second},
		KeepAliveShortCache: true,
		KeepAliveInterval:   2 * time.Second,
	})
	return x
}

func (x *harness) push(e protocol.Envelope) {
	x.mu.Lock()
	defer x.mu.Unlock()
	x.events = append(x.events, e)
}

// call sends one request to the handler serving its method.
func (x *harness) call(t *testing.T, method protocol.Method, body any) (protocol.Envelope, *protocol.Error) {
	t.Helper()
	raw, _ := json.Marshal(body)
	x.mu.Lock()
	x.seq++
	id := fmt.Sprintf("r-%d", x.seq)
	x.mu.Unlock()
	req := protocol.Envelope{V: protocol.Version, Kind: protocol.KindRequest, ID: id, Method: method, Client: client, Body: raw}
	var res protocol.Envelope
	if strings.HasPrefix(string(method), "session.") {
		res = x.life.Handle(context.Background(), req)
	} else {
		res = x.chats.Handle(context.Background(), req)
	}
	return res, res.Error
}

// must is call failing the test on an error response.
// create runs session.create through the handler l picks and returns the
// new session's short id.
func (x *harness) create(t *testing.T, l launchMode, req protocol.SessionCreateRequest) string {
	t.Helper()
	life := x.life
	if l == shortCache {
		life = lifecycle.New(lifecycle.Options{Source: x.src, Dir: x.launch, ExtraFlags: append(slices.Clone(plainFlags), "--settings", shortCacheSettings)})
	} else if l == lightTheme && endpoint.url == "" {
		life = lifecycle.New(lifecycle.Options{Source: x.src, Dir: x.launch, ExtraFlags: append(slices.Clone(plainFlags), "--settings", lightThemeSettings)})
	} else if l == safe {
		life = x.safeLife
	} else if l == noMode {
		life = x.noModeLife
		if endpoint.url == "" && req.Preset == "" && req.FromSession == "" {
			req.Preset = "default"
		}
	}
	if endpoint.url != "" && req.Preset == "" && req.FromSession == "" {
		req.BaseURL, req.APIKey = endpoint.url, endpoint.key
	}
	id, err := life.Create(context.Background(), req)
	if err != nil {
		t.Fatalf("session.create: %v", err)
	}
	return id
}

func (x *harness) must(t *testing.T, method protocol.Method, body, out any) {
	t.Helper()
	res, e := x.call(t, method, body)
	if e != nil {
		t.Fatalf("%s: %s %s", method, e.Code, e.Message)
	}
	if out != nil {
		if err := json.Unmarshal(res.Body, out); err != nil {
			t.Fatalf("%s: %v", method, err)
		}
	}
}

func (x *harness) target(id string) (discovery.Target, bool) {
	targets, err := x.src.Targets(context.Background())
	if err != nil {
		return discovery.Target{}, false
	}
	for _, tg := range targets {
		if tg.ID == id {
			return tg, true
		}
	}
	return discovery.Target{}, false
}

// leftovers are the sessions this test created, by id, or that run in
// one of its workspaces, such as a copy a wrapper's extra flag started.
func (x *harness) leftovers() []string {
	createdMu.Lock()
	mine := map[string]bool{}
	for _, id := range created {
		mine[id] = true
	}
	createdMu.Unlock()
	targets, err := x.src.Targets(context.Background())
	if err != nil {
		return []string{"（读不到会话列表：" + err.Error() + "）"}
	}
	ws := filepath.Join(x.root, ".local", "e2e-ws") + string(filepath.Separator)
	var left []string
	for _, tg := range targets {
		if mine[tg.ID] || !baseline[tg.ID] && strings.HasPrefix(tg.Cwd, ws) {
			left = append(left, tg.ID)
		}
	}
	return left
}

// session is one scenario's background session.
type session struct {
	x                 *harness
	t                 *testing.T
	id, sessionID, ws string
	path              string // transcript
	keep              bool   // cleanup leaves ws in place
}

func waitFor(t *testing.T, timeout time.Duration, what string, cond func() bool) {
	t.Helper()
	deadline := time.Now().Add(timeout)
	for !cond() {
		if time.Now().After(deadline) {
			t.Fatalf("等待超时：%s", what)
		}
		time.Sleep(500 * time.Millisecond)
	}
}

// launch creates a session in a new workspace, waits for the reply to its
// first message and opens its chat; cleanup stops and removes it.
func launch(t *testing.T, name string) *session {
	t.Helper()
	return launchIn(t, name, plain)
}

// launchIn is launch with what l picks.
func launchIn(t *testing.T, name string, l launchMode) *session {
	t.Helper()
	return launchAt(t, name, l, workspace(t, name), false)
}

// workspace makes a new directory for test name under .local/e2e-ws; the
// test cleans it up even if session creation fails.
func workspace(t *testing.T, name string) string {
	t.Helper()
	tag := make([]byte, 3)
	_, _ = rand.Read(tag)
	ws := filepath.Join(h(t).root, ".local", "e2e-ws", name+"-"+hex.EncodeToString(tag))
	if err := os.MkdirAll(ws, 0o755); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = os.RemoveAll(ws) })
	return ws
}

// probeRepo is the trusted git repository under .local/e2e-ws whose
// background sessions go into worktrees; tests launch in it with launchAt
// and keep it.
func probeRepo(t *testing.T) string {
	t.Helper()
	ws := filepath.Join(h(t).root, ".local", "e2e-ws", "git-probe")
	if _, err := os.Stat(filepath.Join(ws, ".git")); err != nil {
		t.Skipf("没有 %s：要先建好并在 claude 里接受信任", ws)
	}
	return ws
}

// launchAt is launchIn in the existing workspace ws; cleanup deletes ws
// unless keep.
func launchAt(t *testing.T, name string, l launchMode, ws string, keep bool) *session {
	t.Helper()
	return start(t, name, l, ws, keep, nil)
}

// start is launchAt with the model tiers models set.
func start(t *testing.T, name string, l launchMode, ws string, keep bool, models map[protocol.ModelTier]string) *session {
	t.Helper()
	x := h(t)
	tag := make([]byte, 3)
	_, _ = rand.Read(tag)
	id := x.create(t, l, protocol.SessionCreateRequest{
		Cwd: ws, Name: "e2e-" + name + "-" + hex.EncodeToString(tag), Prompt: "只回复 OK", Models: models,
	})
	if baseline[id] {
		t.Fatalf("新建返回的 %s 是测试前已有的会话", id)
	}
	createdMu.Lock()
	created = append(created, id)
	createdMu.Unlock()
	s := &session{x: x, t: t, id: id, ws: ws, keep: keep}
	t.Cleanup(s.cleanup)

	waitFor(t, 60*time.Second, "会话出现在列表里", func() bool {
		tg, ok := x.target(s.id)
		s.sessionID = tg.SessionID
		return ok && tg.SessionID != ""
	})
	waitFor(t, 60*time.Second, "会话记录文件", func() bool {
		p, err := transcript.Find(x.src.ClaudeDir, s.sessionID)
		s.path = p
		return err == nil
	})
	s.waitIdle(120 * time.Second)
	if first := s.firstUserText(); first != "只回复 OK" {
		t.Fatalf("第一句话到达时是 %q，want 只回复 OK", first)
	}
	x.must(t, protocol.MethodChatOpen, protocol.ChatOpenRequest{SessionID: s.id}, nil)
	return s
}

// cleanup stops and removes the session and any other session in its
// workspace, then deletes the workspace.
func (s *session) cleanup() {
	x, t := s.x, s.t
	x.call(t, protocol.MethodChatClose, protocol.ChatCloseRequest{SessionID: s.id})
	ids := []string{s.id}
	if targets, err := x.src.Targets(context.Background()); err == nil {
		for _, tg := range targets {
			if tg.Cwd == s.ws && tg.ID != s.id && !baseline[tg.ID] {
				t.Logf("工作目录里还有会话 %s，一并清理", tg.ID)
				ids = append(ids, tg.ID)
			}
		}
	}
	for _, id := range ids {
		if tg, ok := x.target(id); ok && tg.Running {
			x.call(t, protocol.MethodSessionStop, protocol.SessionStopRequest{SessionID: id})
		}
		deadline := time.Now().Add(30 * time.Second)
		for time.Now().Before(deadline) {
			tg, ok := x.target(id)
			if !ok {
				break
			}
			if !tg.Running {
				x.call(t, protocol.MethodSessionRemove, protocol.SessionRemoveRequest{SessionID: id})
			}
			time.Sleep(time.Second)
		}
	}
	if !s.keep {
		_ = os.RemoveAll(s.ws)
	}
}

// entries reads the transcript, skipping a line still being written.
func (s *session) entries() []map[string]any {
	data, err := os.ReadFile(s.path)
	if err != nil {
		return nil
	}
	var es []map[string]any
	for _, line := range bytes.Split(data, []byte("\n")) {
		var e map[string]any
		// Requests as sent repeat tool results without toolUseResult, an
		// api-request-blob at times before the user record (Claude Code 2.1.336).
		if json.Unmarshal(line, &e) == nil && !noisy[fmt.Sprint(e["type"])] {
			es = append(es, e)
		}
	}
	return es
}

func (s *session) mark() int { return len(s.entries()) }

// state is the session's state as the phone sees it.
func (s *session) state() protocol.SessionState {
	tg, _ := s.x.target(s.id)
	return tg.SessionState(s.unanswered() != "")
}

// waitIdle waits for an assistant reply and a session that is neither
// working nor waiting on a tool call.
func (s *session) waitIdle(timeout time.Duration) {
	s.t.Helper()
	waitFor(s.t, timeout, "回合结束", func() bool {
		st := s.state()
		return (st == protocol.StateIdle || st == protocol.StatePending && s.unanswered() == "") && s.lastIs("assistant")
	})
}

func (s *session) lastIs(typ string) bool {
	es := s.entries()
	for i := len(es) - 1; i >= 0; i-- {
		switch es[i]["type"] {
		case "assistant", "user":
			return es[i]["type"] == typ && !isToolResult(es[i])
		}
	}
	return false
}

var pasted = regexp.MustCompile(`(?s)^<pasted_content[^>]*>\n(.*)\n</pasted_content[^>]*>$`)

// blocks returns the content blocks of type typ in an entry's message.
func blocks(e map[string]any, typ string) []map[string]any {
	msg, _ := e["message"].(map[string]any)
	list, _ := msg["content"].([]any)
	var out []map[string]any
	for _, b := range list {
		if m, ok := b.(map[string]any); ok && m["type"] == typ {
			out = append(out, m)
		}
	}
	return out
}

func isToolResult(e map[string]any) bool { return len(blocks(e, "tool_result")) > 0 }

// text is an entry's message text, without a pasted_content wrapper.
func text(e map[string]any) string {
	msg, _ := e["message"].(map[string]any)
	var s string
	if str, ok := msg["content"].(string); ok {
		s = str
	} else {
		var parts []string
		for _, b := range blocks(e, "text") {
			t, _ := b["text"].(string)
			parts = append(parts, t)
		}
		s = strings.Join(parts, "\n")
	}
	// Claude Code puts blank lines around the wrapper.
	s = strings.TrimSpace(s)
	if m := pasted.FindStringSubmatch(s); m != nil {
		return m[1]
	}
	return s
}

func (s *session) firstUserText() string {
	for _, e := range s.entries() {
		if e["type"] == "user" && e["isMeta"] != true && !isToolResult(e) {
			return text(e)
		}
	}
	return ""
}

// waitUser returns the index of the user entry with exactly msg, at or
// after since.
func (s *session) waitUser(msg string, since int, timeout time.Duration) int {
	s.t.Helper()
	at := -1
	waitFor(s.t, timeout, "user 条目："+msg, func() bool {
		es := s.entries()
		for i := since; i < len(es); i++ {
			if es[i]["type"] == "user" && text(es[i]) == msg {
				at = i
				return true
			}
		}
		return false
	})
	return at
}

// reply waits for the turn after entry i to end and returns its text.
func (s *session) reply(i int, timeout time.Duration) string {
	s.t.Helper()
	s.waitIdle(timeout)
	var parts []string
	for _, e := range s.entries()[i:] {
		if e["type"] == "assistant" {
			parts = append(parts, text(e))
		}
	}
	return strings.Join(parts, "\n")
}

// unanswered is the id of the latest tool_use without a result, or "".
func (s *session) unanswered() string {
	es := s.entries()
	answered := map[string]bool{}
	for _, e := range es {
		for _, b := range blocks(e, "tool_result") {
			id, _ := b["tool_use_id"].(string)
			answered[id] = true
		}
	}
	for i := len(es) - 1; i >= 0; i-- {
		if us := blocks(es[i], "tool_use"); len(us) > 0 {
			id, _ := us[len(us)-1]["id"].(string)
			if !answered[id] {
				return id
			}
			return ""
		}
	}
	return ""
}

// pending waits for the agent to report a pending prompt of kind.
func (s *session) pending(kind protocol.PendingKind, timeout time.Duration) protocol.Pending {
	s.t.Helper()
	var p protocol.Pending
	waitFor(s.t, timeout, "待确认："+string(kind), func() bool {
		s.x.mu.Lock()
		defer s.x.mu.Unlock()
		for i := len(s.x.events) - 1; i >= 0; i-- {
			e := s.x.events[i]
			if e.Method != protocol.EventChatPending {
				continue
			}
			var ev protocol.ChatPendingEvent
			if json.Unmarshal(e.Body, &ev) != nil || ev.SessionID != s.id {
				continue
			}
			if ev.Pending == nil || ev.Pending.Kind != kind {
				return false
			}
			p = *ev.Pending
			return true
		}
		return false
	})
	return p
}

// result waits for the tool_result of toolUseID and returns it with the
// entry's toolUseResult.
func (s *session) result(toolUseID string) (block map[string]any, toolUseResult any) {
	s.t.Helper()
	waitFor(s.t, 60*time.Second, "tool_result "+toolUseID, func() bool {
		for _, e := range s.entries() {
			for _, b := range blocks(e, "tool_result") {
				if b["tool_use_id"] == toolUseID {
					block, toolUseResult = b, e["toolUseResult"]
					return true
				}
			}
		}
		return false
	})
	return block, toolUseResult
}

func resultText(b map[string]any) string {
	if s, ok := b["content"].(string); ok {
		return s
	}
	var parts []string
	if list, ok := b["content"].([]any); ok {
		for _, c := range list {
			if m, ok := c.(map[string]any); ok {
				t, _ := m["text"].(string)
				parts = append(parts, t)
			}
		}
	}
	return strings.Join(parts, "\n")
}

func answers(toolUseResult any) map[string]any {
	m, _ := toolUseResult.(map[string]any)
	a, _ := m["answers"].(map[string]any)
	return a
}

func (s *session) send(msg string) {
	s.t.Helper()
	s.x.must(s.t, protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: s.id, Text: msg}, nil)
}

func TestSend(t *testing.T) {
	s := launch(t, "send")
	m := s.mark()
	msg := "1+1 等于几？只回答阿拉伯数字"
	s.send(msg)
	if r := s.reply(s.waitUser(msg, m, 15*time.Second), 120*time.Second); !strings.Contains(r, "2") {
		t.Errorf("回复 %q 不含 2", r)
	}
}

// TestCreateAuth starts a session without endpoint, so on the account
// login, with its main model written as in ANTHROPIC_MODEL. On a machine
// whose user settings point every launch at a gateway, Claude Code used to
// stop such a session at once with "No LLM gateway", nothing sent.
func TestCreateAuth(t *testing.T) {
	if endpoint.url != "" {
		t.Skip("设了 CLAUDERC_E2E_BASE_URL，这台机器不测账户登录")
	}
	const model, haiku = "claude-opus-5-5[1M]", "hy-4-flash[1M]"
	s := start(t, "create_auth", plain, workspace(t, "create_auth"), false, map[protocol.ModelTier]string{protocol.ModelMain: model, protocol.ModelHaiku: haiku})
	if r := s.reply(s.waitUser("只回复 OK", 0, 15*time.Second), 120*time.Second); !strings.Contains(r, "OK") {
		t.Errorf("回复 %q 不含 OK", r)
	}
	raw, err := os.ReadFile(filepath.Join(s.x.src.ClaudeDir, "jobs", s.id, "state.json"))
	if err != nil {
		t.Fatal(err)
	}
	var job struct {
		RespawnFlags []string `json:"respawnFlags"`
		Detail       string   `json:"detail"`
	}
	if err := json.Unmarshal(raw, &job); err != nil {
		t.Fatal(err)
	}
	if strings.Contains(job.Detail, "No LLM gateway") {
		t.Fatalf("会话被拒：%s", job.Detail)
	}
	if i := slices.Index(job.RespawnFlags, "--model"); i < 0 || i+1 >= len(job.RespawnFlags) || job.RespawnFlags[i+1] != model {
		t.Errorf("respawnFlags = %q，want --model %s", job.RespawnFlags, model)
	}
	// 账户登录不读用户设置，个人技能靠 --add-dir 接回来，目录被信任过才加；加了就要在技能列表里看到 ~/.claude/skills 里模型可见的每个技能
	if slices.Contains(job.RespawnFlags, "--add-dir") {
		f, err := transcript.Open(s.path)
		if err != nil {
			t.Fatal(err)
		}
		listed := map[string]bool{}
		for _, c := range f.Info().Skills {
			listed[c.Name] = true
		}
		for _, name := range modelSkills(filepath.Join(s.x.src.ClaudeDir, "skills")) {
			if !listed[name] {
				t.Errorf("技能列表里没有个人技能 %s", name)
			}
		}
	} else {
		t.Log("启动参数没有 --add-dir：个人技能目录不存在或没被信任，跳过技能检查")
	}
	// 新会话是官方档位最近的一条，档位列出的模型就是这次填的，手机下次选它看到的也是这些
	list, _, err := s.x.src.ListTargets(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	for _, p := range list.Profiles {
		if p.ID != "api.anthropic.com" {
			continue
		}
		if p.Models[protocol.ModelMain] != model || p.Models[protocol.ModelHaiku] != haiku {
			t.Errorf("api.anthropic.com 档位的模型 = %v，want main=%s haiku=%s", p.Models, model, haiku)
		}
		return
	}
	t.Errorf("档位列表里没有 api.anthropic.com：%+v", list.Profiles)
}

// modelSkills names the skills in dir that Claude Code lists to the model:
// every folder whose SKILL.md does not set disable-model-invocation.
func modelSkills(dir string) []string {
	entries, _ := os.ReadDir(dir)
	var out []string
	for _, e := range entries {
		raw, err := os.ReadFile(filepath.Join(dir, e.Name(), "SKILL.md"))
		if err != nil || strings.Contains(string(raw), "disable-model-invocation: true") {
			continue
		}
		out = append(out, e.Name())
	}
	return out
}

func TestMultiline(t *testing.T) {
	s := launch(t, "multiline")
	m := s.mark()
	msg := "第一行：苹果\n第二行：香蕉\n第三行：樱桃\n上面一共列了几种水果？只回答阿拉伯数字"
	s.send(msg)
	u := s.waitUser(msg, m, 15*time.Second)
	users := 0
	for _, e := range s.entries()[m:] {
		if e["type"] == "user" && e["isMeta"] != true && !isToolResult(e) {
			users++
		}
	}
	if r := s.reply(u, 120*time.Second); users != 1 || !strings.Contains(r, "3") {
		t.Errorf("新增 user 条目 %d 条，回复 %q；want 1 条且含 3", users, r)
	}
}

func permission(t *testing.T, name string, d protocol.Decision) (map[string]any, any, bool) {
	s := launch(t, name)
	marker := "marker_" + name + ".txt"
	s.send("请只用 Bash 工具运行这条命令：touch " + marker + "  然后用一句话告诉我结果")
	p := s.pending(protocol.PendingPermission, 120*time.Second)
	if p.ToolName != "Bash" || !strings.Contains(string(p.Input), marker) {
		t.Fatalf("待确认 = %s %s", p.ToolName, p.Input)
	}
	s.x.must(t, protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: s.id, ToolUseID: p.ToolUseID, Decision: d}, nil)
	block, tur := s.result(p.ToolUseID)
	// After a denial the turn ends on "[Request interrupted …]" without a
	// reply, so only the state is waited for.
	waitFor(t, 120*time.Second, "回合结束", func() bool { return s.state() == protocol.StateIdle })
	_, err := os.Stat(filepath.Join(s.ws, marker))
	return block, tur, err == nil
}

func TestAllow(t *testing.T) {
	block, _, exists := permission(t, "allow", protocol.DecisionAllow)
	if block["is_error"] == true || !exists {
		t.Errorf("is_error=%v，标记文件存在=%v；want 成功且文件存在", block["is_error"], exists)
	}
}

func TestDeny(t *testing.T) {
	block, tur, exists := permission(t, "deny", protocol.DecisionDeny)
	if block["is_error"] != true || !strings.Contains(resultText(block), "The user doesn't want to proceed with this tool use") || exists {
		t.Errorf("is_error=%v，结果=%q，toolUseResult=%v，标记文件存在=%v", block["is_error"], resultText(block), tur, exists)
	}
}

// TestSendOnPrompt sends a message while the session waits on a permission
// prompt, whose Enter would allow the tool: chat.send fails, and the prompt
// stays up, neither allowed nor denied.
func TestSendOnPrompt(t *testing.T) {
	s := launch(t, "send_on_prompt")
	marker := "marker_send_on_prompt.txt"
	s.send("请只用 Bash 工具运行这条命令：touch " + marker + "  然后用一句话告诉我结果")
	p := s.pending(protocol.PendingPermission, 120*time.Second)
	if _, e := s.x.call(t, protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: s.id, Text: "只回复 HI"}); e == nil {
		t.Error("停在权限提示上时 chat.send 成功了，want 失败")
	} else {
		t.Logf("chat.send：%s %s", e.Code, e.Message)
	}
	time.Sleep(3 * time.Second)
	_, err := os.Stat(filepath.Join(s.ws, marker))
	if id := s.unanswered(); id != p.ToolUseID || s.state() != protocol.StatePending || err == nil {
		t.Errorf("未回答的工具调用 %q（want %q），状态 %s，标记文件存在=%v；want 提示还在、没被批准", id, p.ToolUseID, s.state(), err == nil)
	}
	s.x.must(t, protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: s.id, ToolUseID: p.ToolUseID, Decision: protocol.DecisionDeny}, nil)
	if block, _ := s.result(p.ToolUseID); block["is_error"] != true {
		t.Errorf("拒绝后 is_error=%v", block["is_error"])
	}
}

// ask sends prompt and returns the question the session asks.
func ask(t *testing.T, s *session, prompt string) protocol.Pending {
	t.Helper()
	s.send(prompt)
	return s.pending(protocol.PendingQuestion, 120*time.Second)
}

func index(t *testing.T, q protocol.Question, label string) int {
	t.Helper()
	for i, o := range q.Options {
		if o.Label == label {
			return i
		}
	}
	t.Fatalf("问题 %q 没有选项 %q", q.Question, label)
	return -1
}

func TestChoice(t *testing.T) {
	s := launch(t, "choice")
	p := ask(t, s, "请调用 AskUserQuestion 工具问我一个单选题：你喜欢哪种颜色？选项依次只有：红、绿、蓝。拿到答案后只复述我的选择")
	q := p.Questions[0]
	s.x.must(t, protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: s.id, ToolUseID: p.ToolUseID,
		Answers: []protocol.Answer{{Selected: []int{index(t, q, "绿")}}}}, nil)
	_, tur := s.result(p.ToolUseID)
	if got := answers(tur); len(got) != 1 || got[q.Question] != "绿" {
		t.Errorf("answers = %v", got)
	}
}

func TestMultiSelect(t *testing.T) {
	s := launch(t, "multi_select")
	p := ask(t, s, "请调用 AskUserQuestion 工具问我一个多选题（multiSelect 设为 true）：你喜欢哪些水果？选项依次只有：苹果、香蕉、樱桃、葡萄。拿到答案后只复述我的选择")
	q := p.Questions[0]
	if !q.MultiSelect {
		t.Fatalf("问题不是多选：%+v", q)
	}
	s.x.must(t, protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: s.id, ToolUseID: p.ToolUseID,
		Answers: []protocol.Answer{{Selected: []int{index(t, q, "香蕉"), index(t, q, "葡萄")}}}}, nil)
	_, tur := s.result(p.ToolUseID)
	if got := answers(tur); got[q.Question] != "香蕉, 葡萄" {
		t.Errorf("answers = %v", got)
	}

	// The phone's 「其他」 is ticked along with options: both go out in one answer.
	p = ask(t, s, "请再调用一次 AskUserQuestion 工具问我一个多选题（multiSelect 设为 true）：你喜欢哪些蔬菜？选项依次只有：白菜、萝卜、茄子。拿到答案后只复述我的选择")
	q = p.Questions[0]
	s.x.must(t, protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: s.id, ToolUseID: p.ToolUseID,
		Answers: []protocol.Answer{{Selected: []int{index(t, q, "白菜"), index(t, q, "茄子")}, Custom: "南瓜"}}}, nil)
	_, tur = s.result(p.ToolUseID)
	got, _ := answers(tur)[q.Question].(string)
	for _, want := range []string{"白菜", "茄子", "南瓜"} {
		if !strings.Contains(got, want) {
			t.Errorf("answer %q lacks %q", got, want)
		}
	}
	if strings.Contains(got, "萝卜") {
		t.Errorf("answer %q has an option not picked", got)
	}
}

func TestMultiQuestion(t *testing.T) {
	s := launch(t, "multi_question")
	p := ask(t, s, "请调用一次 AskUserQuestion 工具，questions 数组里放两个单选题：第一题「你喜欢哪种颜色？」选项依次只有 红、绿、蓝；第二题「你喜欢哪种动物？」选项依次只有 猫、狗。拿到答案后只复述我的选择")
	if len(p.Questions) != 2 {
		t.Fatalf("题数 = %d", len(p.Questions))
	}
	want := []string{"绿", "狗"}
	var as []protocol.Answer
	for i, q := range p.Questions {
		as = append(as, protocol.Answer{Selected: []int{index(t, q, want[i])}})
	}
	s.x.must(t, protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: s.id, ToolUseID: p.ToolUseID, Answers: as}, nil)
	_, tur := s.result(p.ToolUseID)
	got := answers(tur)
	for i, q := range p.Questions {
		if got[q.Question] != want[i] {
			t.Errorf("answers = %v", got)
		}
	}
}

func TestBusySend(t *testing.T) {
	s := launch(t, "busy_send")
	m := s.mark()
	first := fmt.Sprintf(longTask, "城市里的树")
	s.send(first)
	u1 := s.waitUser(first, m, 15*time.Second)
	waitFor(t, 30*time.Second, "工作中", func() bool { return s.state() == protocol.StateWorking })
	time.Sleep(2 * time.Second)
	second := "第二条消息：只回复 SECOND"
	s.send(second) // chat.send answers once the enqueue record shows up
	saveSessionScreen(t, s, "chat", "queued-message-341")
	u2 := s.waitUser(second, u1+1, 240*time.Second)
	r := s.reply(u2, 120*time.Second)
	essay, interrupted := false, false
	for _, e := range s.entries()[u1:u2] {
		essay = essay || e["type"] == "assistant" && len([]rune(text(e))) > 300
		interrupted = interrupted || e["type"] == "user" && strings.Contains(text(e), "[Request interrupted")
	}
	if !essay || interrupted || !strings.Contains(r, "SECOND") {
		t.Errorf("长文写完=%v，被打断=%v，第二条回复=%q", essay, interrupted, r)
	}
}

func jpegOf(c color.Color) []byte {
	img := image.NewRGBA(image.Rect(0, 0, 64, 64))
	for y := 0; y < 64; y++ {
		for x := 0; x < 64; x++ {
			img.Set(x, y, c)
		}
	}
	var b bytes.Buffer
	_ = jpeg.Encode(&b, img, nil)
	return b.Bytes()
}

var imageSource = regexp.MustCompile(`^\[Image: source: (.+)\]$`)

func TestImage(t *testing.T) {
	s := launch(t, "image")
	m := s.mark()
	s.x.must(t, protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: s.id, Text: "不要使用任何工具，直接用一句话回答：这两张图依次是什么颜色？",
		Images: []protocol.Image{{MediaType: "image/jpeg", Data: jpegOf(color.RGBA{255, 0, 0, 255})}, {MediaType: "image/jpeg", Data: jpegOf(color.RGBA{0, 0, 255, 255})}}}, nil)
	var types, sources []string
	waitFor(t, 20*time.Second, "带图的 user 条目和 isMeta 来源条目", func() bool {
		types, sources = nil, nil
		for _, e := range s.entries()[m:] {
			if e["type"] != "user" {
				continue
			}
			for _, b := range blocks(e, "image") {
				src, _ := b["source"].(map[string]any)
				mt, _ := src["media_type"].(string)
				types = append(types, mt)
			}
			if e["isMeta"] == true {
				for _, b := range blocks(e, "text") {
					t, _ := b["text"].(string)
					if mm := imageSource.FindStringSubmatch(t); mm != nil {
						sources = append(sources, mm[1])
					}
				}
			}
		}
		return len(types) >= 2 && len(sources) >= 2
	})
	if !slices.Equal(types, []string{"image/jpeg", "image/jpeg"}) || len(sources) != 2 {
		t.Errorf("image 块 %v，来源 %v", types, sources)
	}
	// Let the turn end; a tool the model wants for reading pixels is refused.
	deadline := time.Now().Add(120 * time.Second)
	for time.Now().Before(deadline) {
		if id := s.unanswered(); id != "" && s.state() == protocol.StatePending {
			s.x.call(t, protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: s.id, ToolUseID: id, Decision: protocol.DecisionDeny})
		} else if s.state() == protocol.StateIdle && s.lastIs("assistant") {
			break
		}
		time.Sleep(time.Second)
	}
}

func TestPermissionMode(t *testing.T) {
	s := launch(t, "mode_cycle")
	saveSessionScreen(t, s, "attach", "mode-default-341")
	saveSessionScreen(t, s, "attach", "input-idle-341")
	saveSessionScreen(t, s, "chat", "input-idle-341")
	if os.Getenv("CLAUDERC_E2E_SAVE_SAMPLES") == "1" {
		for _, mode := range []protocol.PermissionMode{protocol.PermissionPlan, protocol.PermissionAuto, protocol.PermissionDefault} {
			s.x.must(t, protocol.MethodChatSetPermissionMode, protocol.ChatSetPermissionModeRequest{SessionID: s.id, Mode: mode}, nil)
			saveSessionScreen(t, s, "attach", "mode-"+string(mode)+"-341")
		}
	}
	if _, e := s.x.call(t, protocol.MethodChatSetPermissionMode, protocol.ChatSetPermissionModeRequest{SessionID: s.id, Mode: protocol.PermissionBypass}); e == nil || e.Code != protocol.CodeInvalidParams || e.Message != "这个会话启动时没开 bypass，切不过去" {
		t.Errorf("切到 bypassPermissions 返回 %+v，want invalidParams：这个会话启动时没开 bypass，切不过去", e)
	}
	s.x.must(t, protocol.MethodChatSetPermissionMode, protocol.ChatSetPermissionModeRequest{SessionID: s.id, Mode: protocol.PermissionAcceptEdits}, nil)
	saveSessionScreen(t, s, "attach", "mode-acceptEdits-341")
	m := s.mark()
	s.send("请用 Write 工具在当前目录创建 edit_ok.txt，内容为 hello，然后只回复 DONE")
	blocked := false
	waitFor(t, 120*time.Second, "写文件的回合结束", func() bool {
		st := s.state()
		blocked = blocked || st == protocol.StatePending && s.unanswered() != ""
		return blocked || st == protocol.StateIdle && s.lastIs("assistant") && s.mark() > m
	})
	_, err := os.Stat(filepath.Join(s.ws, "edit_ok.txt"))
	s.x.must(t, protocol.MethodSessionStop, protocol.SessionStopRequest{SessionID: s.id}, nil)
	waitFor(t, 30*time.Second, "会话停止", func() bool { return s.state() == protocol.StateStopped })
	var modes []string
	for _, e := range s.entries() {
		if e["type"] == "permission-mode" {
			mode, _ := e["permissionMode"].(string)
			modes = append(modes, mode)
		}
	}
	if blocked || err != nil || len(modes) == 0 || modes[len(modes)-1] != "acceptEdits" {
		t.Errorf("出现待确认=%v，文件写入=%v，记录里的权限模式=%v", blocked, err == nil, modes)
	}
}

func TestInterrupt(t *testing.T) {
	task := fmt.Sprintf(longTask, "山")
	const followUp = "只回复 AFTER"
	open := func(t *testing.T, s *session) (res protocol.ChatOpenResponse) {
		t.Helper()
		s.x.must(t, protocol.MethodChatOpen, protocol.ChatOpenRequest{SessionID: s.id}, &res)
		return res
	}
	replyAfter := func(t *testing.T, s *session) {
		t.Helper()
		m := s.mark()
		s.send(followUp)
		r := s.reply(s.waitUser(followUp, m, 15*time.Second), 120*time.Second)
		if !strings.Contains(r, "AFTER") {
			t.Errorf("后续回复 %q，不含 AFTER", r)
		}
	}
	t.Run("beforeOutput", func(t *testing.T) {
		s, res := interruptBeforeOutput(t, "interrupt_before_output", task, func(s *session) { s.send(task) })
		if res.Handback == nil || res.Handback.Text != task {
			t.Fatalf("交还内容 %+v，want %q", res.Handback, task)
		}
		s.term(t, 15*time.Second, func(term *attach.Term) {
			if !term.WaitFor(func(sc string) bool {
				input, ok := inputLine(strings.Split(sc, "\n"))
				return ok && input == task
			}, 5*time.Second) {
				t.Fatalf("确认交还前，终端输入框里没有原话：\n%s", term.Screen())
			}
		})
		waitFor(t, 10*time.Second, "确认交还前聊天里仍有原话", func() bool { return hasChatUser(s, task) })
		confirmHandback(t, s, res.Handback.ID)
		if hasChatUser(s, task) {
			t.Error("确认交还后，聊天里仍有原话")
		}
		replyAfter(t, s)
		waitFor(t, 10*time.Second, "后续消息出现在聊天里", func() bool { return hasChatUser(s, followUp) })
	})
	t.Run("afterOutput", func(t *testing.T) {
		s := launch(t, "interrupt_after_output")
		s.x.mu.Lock()
		firstEvent := len(s.x.events)
		s.x.mu.Unlock()
		m := s.mark()
		s.send(task)
		u := s.waitUser(task, m, 15*time.Second)
		waitFor(t, 90*time.Second, "模型开始输出", func() bool {
			if slices.ContainsFunc(s.entries()[u:], func(e map[string]any) bool { return e["type"] == "assistant" }) {
				return true
			}
			s.x.mu.Lock()
			defer s.x.mu.Unlock()
			return slices.ContainsFunc(s.x.events[firstEvent:], func(e protocol.Envelope) bool {
				var ev protocol.ChatStateEvent
				return e.Method == protocol.EventChatState && json.Unmarshal(e.Body, &ev) == nil && ev.SessionID == s.id && ev.Partial != ""
			})
		})
		start := time.Now()
		var res protocol.ChatInterruptResponse
		s.x.must(t, protocol.MethodChatInterrupt, protocol.ChatInterruptRequest{SessionID: s.id}, &res)
		if res.Handback != nil {
			t.Errorf("模型输出后中断不应交还原话：%+v", res.Handback)
		}
		waitFor(t, time.Until(start.Add(10*time.Second)), "中断后空闲", func() bool { return s.state() == protocol.StateIdle })
		if took := time.Since(start); took > 10*time.Second {
			t.Errorf("中断后用时 %v 才恢复空闲，超过 10 秒", took)
		}
		// claude agents may report idle before the marker reaches the file.
		waitFor(t, 15*time.Second, "中断标记写进记录", func() bool {
			return slices.ContainsFunc(s.entries()[u:], func(e map[string]any) bool { return e["type"] == "user" && text(e) == interruptMarker })
		})
		saveSessionScreen(t, s, "chat", "interrupted-341")
		waitFor(t, 10*time.Second, "聊天出现中断条目", func() bool {
			return slices.ContainsFunc(open(t, s).Items, func(it protocol.ChatItem) bool { return it.Kind == protocol.ItemInterrupted })
		})
		replyAfter(t, s)
	})
}

func modelIDs(es []map[string]any) []string {
	var ids []string
	for _, e := range es {
		a, _ := e["attachment"].(map[string]any)
		if e["type"] == "attachment" && a["type"] == "model" {
			id, _ := a["identity"].(map[string]any)
			s, _ := id["modelId"].(string)
			ids = append(ids, s)
		}
	}
	return ids
}

func TestModel(t *testing.T) {
	s := launch(t, "model")
	old := modelIDs(s.entries())
	var models protocol.ChatModelsResponse
	s.x.must(t, protocol.MethodChatModels, protocol.ChatModelsRequest{SessionID: s.id}, &models)
	var pick *protocol.ModelOption
	current := 0
	for i := range models.Models {
		mo := &models.Models[i]
		if mo.Current {
			current++
			continue
		}
		if pick == nil || strings.Contains(mo.Label, "Opus") && !strings.Contains(pick.Label, "Opus") {
			pick = mo
		}
	}
	if current != 1 || pick == nil || len(old) == 0 {
		t.Fatalf("模型列表 %+v，记录里的模型 %v", models.Models, old)
	}
	m := s.mark()
	s.x.must(t, protocol.MethodChatSetModel, protocol.ChatSetModelRequest{SessionID: s.id, Model: pick.ID}, nil)
	waitFor(t, 15*time.Second, "「for this session only」输出", func() bool {
		for _, e := range s.entries()[m:] {
			if e["type"] == "user" && strings.Contains(text(e), "for this session only") {
				return true
			}
		}
		return false
	})
	m2 := s.mark()
	s.send("只回复 OK2")
	u := s.waitUser("只回复 OK2", m2, 15*time.Second)
	var now []string
	waitFor(t, 30*time.Second, "下一条消息之后的模型", func() bool {
		now = modelIDs(s.entries()[u:])
		return len(now) > 0
	})
	if now[len(now)-1] == old[len(old)-1] {
		t.Errorf("模型仍是 %s，选的是 %+v", now[len(now)-1], pick)
	}
}

// A stopped session is woken by chat.send through `claude attach` and
// keeps its ids, also when the claude command is a wrapper that adds a
// flag such as a default --effort: with `claude --bg --resume` that made
// Claude Code start a copy.
func TestWake(t *testing.T) {
	s := launch(t, "wake")
	s.x.must(t, protocol.MethodSessionStop, protocol.SessionStopRequest{SessionID: s.id}, nil)
	waitFor(t, 30*time.Second, "会话停止", func() bool { return s.state() == protocol.StateStopped })
	m := s.mark()
	if _, e := s.x.call(t, protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: s.id, Text: "只回复 WOKE"}); e != nil {
		t.Fatalf("chat.send: %s %s", e.Code, e.Message)
	}
	if st := s.state(); st == protocol.StateStopped {
		t.Fatalf("chat.send 之后会话仍是 %s", st)
	}
	// Only the wake is judged: whether the model answers depends on the
	// route the claude command gives the resumed session.
	r := s.reply(s.waitUser("只回复 WOKE", m, 15*time.Second), 120*time.Second)
	t.Logf("唤醒后的回复：%q", r)
	// The attach that woke it has ended by now.
	if st := s.state(); st == protocol.StateStopped {
		t.Errorf("回复之后会话又停了")
	}
	targets, _ := s.x.src.Targets(context.Background())
	copies := 0
	for _, tg := range targets {
		if tg.SessionID == s.sessionID {
			copies++
		} else if tg.Cwd == s.ws {
			t.Errorf("工作目录里多出了会话 %s", tg.ID)
		}
	}
	if copies != 1 {
		t.Errorf("同一 sessionId 的会话 %d 个，want 1", copies)
	}
}
