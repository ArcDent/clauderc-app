package transcript

import (
	"bytes"
	"errors"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"reflect"
	"slices"
	"sort"
	"strings"
	"sync"

	"clauderc/internal/protocol"
)

// Page returns up to n items with Seq below before, oldest first, and
// whether older items remain. before <= 0 asks for the latest page. Items
// a rewind took away are left out and do not count.
func (t *Transcript) Page(before int64, n int) ([]Item, bool) {
	end := len(t.items)
	if before > 0 {
		// Seqs are 1..len, so the items below before end at index before-1.
		end = min(int(before-1), end)
	}
	var page []Item
	i := end - 1
	for ; i >= 0 && len(page) < n; i-- {
		if t.items[i].Kind != protocol.ItemRemoved {
			page = append(page, t.items[i])
		}
	}
	slices.Reverse(page)
	for ; i >= 0; i-- {
		if t.items[i].Kind != protocol.ItemRemoved {
			return page, true
		}
	}
	return page, false
}

// tail reads a growing file a whole line at a time.
type tail struct {
	path    string
	off     int64  // file offset up to which bytes were consumed
	partial []byte // bytes after the last newline, not yet a whole line
	reads   int    // times the file was opened and read
}

// lines returns the whole lines appended since the last call; a trailing
// partial line waits for its newline. A file that did not grow is not
// opened.
func (t *tail) lines() ([][]byte, error) {
	fi, err := os.Stat(t.path)
	if err != nil {
		return nil, err
	}
	if fi.Size() == t.off {
		return nil, nil
	}
	t.reads++
	fh, err := os.Open(t.path)
	if err != nil {
		return nil, err
	}
	defer fh.Close()
	if _, err := fh.Seek(t.off, io.SeekStart); err != nil {
		return nil, err
	}
	data, err := io.ReadAll(fh)
	if err != nil {
		return nil, err
	}
	t.off += int64(len(data))
	data = append(t.partial, data...)
	last := bytes.LastIndexByte(data, '\n')
	if last < 0 {
		t.partial = data
		return nil, nil
	}
	t.partial = append([]byte(nil), data[last+1:]...)
	return bytes.SplitAfter(data[:last+1], []byte("\n")), nil
}

// Follower keeps a Transcript in step with a growing transcript file, and
// its Agent calls with the meta files of their subagents. Its methods are
// safe for concurrent use.
type Follower struct {
	mu   sync.Mutex
	t    *Transcript
	tail tail
	dir  string // the session's subagents directory
}

// Open parses the complete lines of the file at path; a trailing partial
// line waits for its newline.
func Open(path string) (*Follower, error) {
	f := &Follower{t: newTranscript(), tail: tail{path: path}, dir: subagentsDir(path)}
	if _, err := f.Poll(); err != nil {
		return nil, err
	}
	return f, nil
}

// Poll reads what was appended since the last call and returns the items
// it added or changed, in seq order. A transcript that moved to another
// project directory is followed there (see relocate).
func (f *Follower) Poll() ([]Item, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	items, err := f.poll()
	if errors.Is(err, fs.ErrNotExist) {
		return f.relocate(err)
	}
	return items, err
}

// relocate follows a transcript Claude Code moved to the project directory
// of a new working directory, as it does when the session enters a
// worktree (2.1.327): the file is looked up again by its session id and
// read from the start, and the items that are new or differ from those
// read before come back. gone is returned when no other file is found.
func (f *Follower) relocate(gone error) ([]Item, error) {
	sessionID := strings.TrimSuffix(filepath.Base(f.tail.path), ".jsonl")
	claudeDir := filepath.Dir(filepath.Dir(filepath.Dir(f.tail.path)))
	path, err := Find(claudeDir, sessionID)
	if err != nil || path == f.tail.path {
		return nil, gone
	}
	g := &Follower{t: newTranscript(), tail: tail{path: path}, dir: subagentsDir(path)}
	if _, err := g.poll(); err != nil {
		return nil, err
	}
	var items []Item
	for i, it := range g.t.items {
		if i >= len(f.t.items) || !reflect.DeepEqual(it, f.t.items[i]) {
			items = append(items, it)
		}
	}
	g.tail.reads += f.tail.reads
	g.t.agents.meta.reads += f.t.agents.meta.reads
	f.t, f.tail, f.dir = g.t, g.tail, g.dir
	return items, nil
}

// poll is Poll without the lock and the move.
func (f *Follower) poll() ([]Item, error) {
	lines, err := f.tail.lines()
	if err != nil {
		return nil, err
	}
	changed := map[int]bool{}
	for _, line := range lines {
		for _, i := range f.t.feed(line) {
			changed[i] = true
		}
	}
	for _, i := range f.t.syncAgents(f.t.agents.applyMeta(f.dir)) {
		changed[i] = true
	}
	idx := make([]int, 0, len(changed))
	for i := range changed {
		idx = append(idx, i)
	}
	sort.Ints(idx)
	items := make([]Item, 0, len(idx))
	for _, i := range idx {
		items = append(items, f.t.items[i])
	}
	return items, nil
}

// Page is Transcript.Page on the current state.
func (f *Follower) Page(before int64, n int) ([]Item, bool) {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.t.Page(before, n)
}

// Pending is Transcript.Pending on the current state.
func (f *Follower) Pending(blocked bool) *protocol.Pending {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.t.Pending(blocked)
}

// Queued returns the queued chat items, oldest first, even outside the latest page.
func (f *Follower) Queued() []Item {
	f.mu.Lock()
	defer f.mu.Unlock()
	items := make([]Item, 0, len(f.t.queued))
	for _, i := range f.t.queued {
		items = append(items, f.t.items[i])
	}
	return items
}

// QueuedCommands is Transcript.QueuedCommands on the current state.
func (f *Follower) QueuedCommands() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.t.QueuedCommands()
}

// UnknownCommands is Transcript.UnknownCommands on the current state.
func (f *Follower) UnknownCommands() []string {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.t.UnknownCommands()
}

// Reads counts the files Poll has read: the transcript each time it grew,
// a meta file each time it changed. Files that stay the same are not read
// again.
func (f *Follower) Reads() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.tail.reads + f.t.agents.meta.reads
}

// Info is Transcript.Info on the current state.
func (f *Follower) Info() Info {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.t.Info()
}

// Last is the uuid of the latest record of the conversation read so far,
// which Rewind leaves as it is.
func (f *Follower) Last() string {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.t.last
}

// Rewind is Transcript.Rewind on the current state; it returns the items
// it removed.
func (f *Follower) Rewind(uuid string) []Item {
	f.mu.Lock()
	defer f.mu.Unlock()
	var items []Item
	for _, i := range f.t.Rewind(uuid) {
		items = append(items, f.t.items[i])
	}
	return items
}
