package attach

import (
	"errors"
	"fmt"
	"os"
	"strings"
	"testing"

	"github.com/creack/pty"
)

func sessionTTY(t *testing.T) *os.File {
	t.Helper()
	master, tty, err := pty.Open()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { tty.Close(); master.Close() })
	return tty
}

func TestAttachTerminalSize(t *testing.T) {
	tty := sessionTTY(t)
	for _, tc := range []struct{ cols, rows, wantCols, wantRows int }{
		{136, 37, 136, 37}, {200, 50, 120, 40}, {60, 20, 60, 20},
		{0, 37, 120, 40}, {136, 0, 120, 40}, {513, 40, 120, 40}, {120, 201, 120, 40},
		{0, 0, 120, 40},
	} {
		t.Run(fmt.Sprintf("%dx%d", tc.cols, tc.rows), func(t *testing.T) {
			path := tty.Name()
			if tc.cols == 0 && tc.rows == 0 {
				path = ""
			} else if err := pty.Setsize(tty, &pty.Winsize{Cols: uint16(tc.cols), Rows: uint16(tc.rows)}); err != nil {
				t.Fatal(err)
			}
			c, err := open(Options{
				Command:  func(string) []string { return []string{"/bin/cat"} },
				Terminal: func(string) string { return path },
			}, "abc12345")
			if err != nil {
				t.Fatal(err)
			}
			defer c.Close()
			rows, cols, err := pty.Getsize(c.ptmx)
			v := c.View()
			if err != nil || cols != tc.wantCols || rows != tc.wantRows || v.Width != cols || v.Height != rows {
				t.Fatalf("pty %dx%d (%v), screen %dx%d, want %dx%d", cols, rows, err, v.Width, v.Height, tc.wantCols, tc.wantRows)
			}
			if tc.cols == 60 {
				err := c.Do(t.Context(), func(term *Term) error { return term.Send(AllowKeys()) })
				if !errors.Is(err, ErrScreenTooSmall) {
					t.Fatalf("Send: %v, want ErrScreenTooSmall", err)
				}
			}
		})
	}
}

func TestAlternateTerminalResize(t *testing.T) {
	tty := sessionTTY(t)
	c := &Conn{screen: NewScreen(Rows, Cols), terminal: tty.Name()}
	render := func(cols, rows int) []byte {
		frame := []byte("\x1b[2J")
		for row := 1; row <= rows; row++ {
			frame = fmt.Appendf(frame, "\x1b[%d;1H%s", row, strings.Repeat("x", cols))
		}
		return append(frame, []byte("\x1b[?25h")...)
	}
	c.screen.Write([]byte("\x1b[?47h"))
	c.screen.Write(render(200, 50))
	for _, size := range [][2]int{{120, 40}, {127, 43}, {160, 60}, {100, 30}, {100, 20}} {
		cols, rows := size[0], size[1]
		if err := pty.Setsize(tty, &pty.Winsize{Cols: uint16(cols), Rows: uint16(rows)}); err != nil {
			t.Fatal(err)
		}
		if cols == 120 {
			if v := c.View(); v.Height != 50 || v.Lines[49] != strings.Repeat("x", 200) || v.Width != 200 {
				t.Fatal("resize clipped the old frame before repaint")
			}
		}
		c.screen.Write(render(cols, rows))
		if v := c.View(); v.Width != cols || v.Height != rows || len(v.Lines) != rows {
			t.Fatalf("after repaint: %dx%d, want %dx%d", v.Width, v.Height, cols, rows)
		}
	}
	if _, err := c.canWrite(nil); !errors.Is(err, ErrScreenTooSmall) {
		t.Errorf("canWrite: %v, want ErrScreenTooSmall", err)
	}
}

// A session stopped and woken while its attach is held runs in a new terminal.
func TestAcquireFollowsTheSessionToANewTerminal(t *testing.T) {
	before, after := sessionTTY(t), sessionTTY(t)
	for tty, rows := range map[*os.File]uint16{before: 37, after: 45} {
		if err := pty.Setsize(tty, &pty.Winsize{Cols: 136, Rows: rows}); err != nil {
			t.Fatal(err)
		}
	}
	current := before.Name()
	p := NewPool(Options{
		Command:  func(string) []string { return []string{"/bin/sh", "-c", `printf '\033[?1049h'; cat`} },
		Terminal: func(string) string { return current },
	})
	defer p.Close()
	for _, want := range []int{37, 45} {
		c, err := p.Acquire(t.Context(), "abc12345")
		if err != nil {
			t.Fatal(err)
		}
		defer p.Release("abc12345")
		if v := c.View(); v.Height != want {
			t.Errorf("height %d, want %d", v.Height, want)
		}
		current = after.Name()
	}
}
