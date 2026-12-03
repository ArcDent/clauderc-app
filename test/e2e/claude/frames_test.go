//go:build e2e

package claude

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"

	"clauderc/internal/agent/attach"
)

type frameLog struct {
	t      *testing.T
	file   *os.File
	recent []string
	err    error
}

func newFrameLog(t *testing.T, root, mode string) *frameLog {
	t.Helper()
	dir := filepath.Join(root, ".local", "e2e-logs")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatalf("无法创建回溯帧目录：%v", err)
	}
	name := "rewind-frames-" + mode + "-" + time.Now().UTC().Format("20060102T150405.000000000Z") + ".txt"
	file, err := os.OpenFile(filepath.Join(dir, name), os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		t.Fatalf("无法创建回溯帧文件：%v", err)
	}
	f := &frameLog{t: t, file: file}
	t.Logf("回溯帧文件：%s", file.Name())
	t.Cleanup(func() {
		if err := errors.Join(f.err, file.Close()); err != nil {
			t.Errorf("无法写完回溯帧文件 %s：%v", file.Name(), err)
		}
		f.summary()
	})
	return f
}

func (f *frameLog) watch(term *attach.Term, observer *attach.Conn) func() {
	views := []struct {
		source string
		view   func() attach.View
		last   attach.View
	}{{"操作端", term.View, attach.View{}}, {"聊天旁观端", observer.View, attach.View{}}}
	sample := func() {
		for i := range views {
			v := &views[i]
			next, last := v.view(), v.last
			if next.Row != last.Row || next.Col != last.Col || next.Cursor != last.Cursor || next.Unreliable != last.Unreliable ||
				next.Width != last.Width || next.Height != last.Height || !slices.Equal(next.Lines, last.Lines) {
				v.last = next
				f.note(v.source, next)
			}
		}
	}
	sample()
	stop, done := make(chan struct{}), make(chan struct{})
	go func() {
		defer close(done)
		tick := time.NewTicker(250 * time.Millisecond)
		defer tick.Stop()
		for {
			select {
			case <-tick.C:
				sample()
			case <-stop:
				return
			}
		}
	}()
	return func() { close(stop); <-done; sample() }
}

func (f *frameLog) note(source string, v attach.View) {
	screen := strings.Join(v.Lines, "\n")
	list, listOK := attach.ParseRewindList(screen)
	options, optionsOK := attach.ParseRewindOptions(screen)
	input := ""
	for i := len(v.Lines) - 2; i > 0; i-- {
		if strings.HasPrefix(v.Lines[i], "❯") && strings.HasPrefix(strings.TrimSpace(v.Lines[i-1]), "─") &&
			strings.HasPrefix(strings.TrimSpace(v.Lines[i+1]), "─") {
			input = v.Lines[i]
			break
		}
	}
	header := fmt.Sprintf("%s %s Cursor=%t Row=%d Col=%d Unreliable=%t ParseRewindList=%t/%+v ParseRewindOptions=%t/%+v RewindQuote=%q 输入框=%q",
		time.Now().UTC().Format(time.RFC3339Nano), source, v.Cursor, v.Row, v.Col, v.Unreliable,
		listOK, list, optionsOK, options, attach.RewindQuote(screen), input)
	f.recent = append(f.recent, header)
	if len(f.recent) > 30 {
		f.recent = f.recent[1:]
	}
	if f.err == nil {
		_, f.err = fmt.Fprintf(f.file, "%s 行数=%d\n%s\n\n", header, len(v.Lines), screen)
	}
}

func (f *frameLog) summary() {
	if f.t.Failed() {
		for _, header := range f.recent {
			f.t.Logf("回溯帧摘要：%s", header)
		}
	}
}
