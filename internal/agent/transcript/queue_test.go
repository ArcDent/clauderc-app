package transcript_test

import (
	"os"
	"path/filepath"
	"testing"

	"clauderc/internal/agent/transcript"
	"clauderc/internal/protocol"
)

const (
	queueA      = `{"type":"queue-operation","operation":"enqueue","content":"A"}` + "\n"
	queueB      = `{"type":"queue-operation","operation":"enqueue","content":"B"}` + "\n"
	queueSlash  = `{"type":"queue-operation","operation":"enqueue"}` + "\n"
	dequeue     = `{"type":"queue-operation","operation":"dequeue"}` + "\n"
	slashRecord = `{"type":"system","subtype":"local_command","content":"<command-name>/context</command-name>"}` + "\n"
)

func TestQueueDelivery(t *testing.T) {
	path := filepath.Join(t.TempDir(), "s.jsonl")
	if err := os.WriteFile(path, []byte(queueA+queueB), 0600); err != nil {
		t.Fatal(err)
	}
	f, err := transcript.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	appendTo(t, path, dequeue+dequeue+assistantLine("半截回复"))
	if items, err := f.Poll(); err != nil || len(items) != 1 || items[0].Seq != 3 {
		t.Fatalf("dequeue changed items: %+v, %v", items, err)
	}
	if items, _ := f.Page(0, 3); len(items) != 3 || !items[0].Queued || !items[1].Queued {
		t.Fatalf("before user records: %+v", items)
	}
	const withImage = `{"type":"user","uuid":"u1","message":{"content":[{"type":"text","text":"A"},{"type":"image","source":{"type":"base64","media_type":"image/png","data":"` + samplePNG + `"}}]}}` + "\n"
	appendTo(t, path, withImage+userLine("B"))
	items, err := f.Poll()
	if err != nil || len(items) != 4 || items[0].Kind != protocol.ItemRemoved || items[1].Kind != protocol.ItemRemoved ||
		items[2].Seq != 4 || items[2].Text != "A" || items[2].Queued || items[2].UUID != "u1" ||
		len(items[2].Images) != 1 || items[2].Images[0].ID != "usr-u1.0" || items[3].Seq != 5 || items[3].Text != "B" || items[3].Queued {
		t.Fatalf("delivery: %+v, %v", items, err)
	}
}

func TestQueueSlashCommand(t *testing.T) {
	mixed := queueA + queueSlash + queueB + dequeue + assistantLine("半截回复") + userLine("A")
	items := allItems(parseLines(t, mixed))
	if len(items) != 4 || items[0].Seq != 2 || !items[0].Queued || items[0].Kind != protocol.ItemUser || items[0].Text != "" || len(items[0].Images) != 0 ||
		!items[1].Queued || items[1].Text != "B" || items[2].Text != "半截回复" || items[3].Text != "A" {
		t.Fatalf("before command: %+v", items)
	}
	mixed += assistantLine("回复 A") + dequeue
	if got := allItems(parseLines(t, mixed)); len(got) != 4 || got[0].Text != "B" || !got[0].Queued {
		t.Fatalf("command still queued: %+v", got)
	}
	tr := parseLines(t, mixed+slashRecord+dequeue+userLine("B"))
	if got := allItems(tr); tr.QueuedCommands() != 1 || len(got) != 5 || got[3].Command == nil || got[3].Command.Name != "/context" || got[4].Text != "B" || got[4].Queued {
		t.Fatalf("after command: %+v", got)
	}
}

func TestQueueAmbiguousDequeue(t *testing.T) {
	const notice = `{"type":"queue-operation","operation":"enqueue","content":"<task-notification>done</task-notification>"}` + "\n"
	const delivered = `{"type":"user","origin":{"kind":"task-notification"},"message":{"content":"<task-notification>done</task-notification>"}}` + "\n"
	const pop = `{"type":"queue-operation","operation":"popAll"}` + "\n"
	for _, c := range []struct {
		name, records string
		want          int
	}{
		{"notification may go first", queueSlash + notice + dequeue, 1},
		{"one notification left", notice + queueSlash + notice + dequeue + delivered + dequeue, 1},
		{"notification went first", queueSlash + notice + dequeue + delivered + dequeue, 0},
		{"command went first", notice + queueSlash + dequeue + slashRecord, 0},
		{"two commands", queueSlash + queueSlash + dequeue + slashRecord, 1},
		{"pop all", queueSlash + queueB + notice + pop + queueSlash + dequeue, 0},
	} {
		t.Run(c.name, func(t *testing.T) {
			if got := userTexts(parseLines(t, c.records)); len(got) != c.want {
				t.Fatalf("user items = %q, want %d", got, c.want)
			}
		})
	}
}

// A command that starts to run and one that is taken back both leave the
// queue before anything else tells which.
func TestQueueCommandTakenBack(t *testing.T) {
	for _, c := range []struct {
		name, left string
		returned   bool
	}{
		{"runs", dequeue, false},
		{"all taken back", `{"type":"queue-operation","operation":"popAll"}` + "\n", true},
		{"dropped", `{"type":"queue-operation","operation":"remove","content":"/context"}` + "\n", true},
	} {
		t.Run(c.name, func(t *testing.T) {
			path := filepath.Join(t.TempDir(), "s.jsonl")
			if err := os.WriteFile(path, []byte(queueSlash), 0600); err != nil {
				t.Fatal(err)
			}
			f, err := transcript.Open(path)
			if err != nil {
				t.Fatal(err)
			}
			appendTo(t, path, c.left)
			items, err := f.Poll()
			if err != nil || len(items) != 1 || items[0].Kind != protocol.ItemRemoved || items[0].Returned != c.returned {
				t.Fatalf("items = %+v, %v", items, err)
			}
		})
	}
}

// A message from another session is queued without its text, like a slash
// command, and must not stay in the queue once it was taken in.
func TestQueueBlankFromAnotherSession(t *testing.T) {
	const notice = `{"type":"queue-operation","operation":"enqueue","content":"<task-notification>done</task-notification>"}` + "\n"
	const peer = `{"type":"user","isMeta":true,"origin":{"kind":"peer","name":"other"},"message":{"content":"你好"}}` + "\n"
	absorbed := func(content string) string {
		return `{"type":"queue-operation","operation":"remove","reason":"absorbed_mid_turn","content":"` + content + `"}` + "\n"
	}
	for _, c := range []struct{ name, records string }{
		{"taken in by the turn", queueSlash + absorbed(`<cross-session-message from=\"1\">你好</cross-session-message>`)},
		{"subagent report", queueSlash + absorbed(`<agent-message from=\"a\">done</agent-message>`)},
		{"after the turn", queueSlash + notice + dequeue + peer},
		{"its text unknown until delivered", queueSlash + notice + dequeue + userLine("C")},
	} {
		t.Run(c.name, func(t *testing.T) {
			for _, it := range allItems(parseLines(t, c.records)) {
				if it.Queued {
					t.Fatalf("still queued: %+v", it)
				}
			}
			items := allItems(parseLines(t, queueA+c.records))
			if len(items) == 0 || items[0].Text != "A" || !items[0].Queued {
				t.Fatalf("the queued message went with it: %+v", items)
			}
		})
	}
}
