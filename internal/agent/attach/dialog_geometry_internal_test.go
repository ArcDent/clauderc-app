package attach

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"testing"
)

func TestShortAlternateDialogKeepsViewportHeight(t *testing.T) {
	for _, height := range []int{20, Rows, 50} {
		t.Run(fmt.Sprint(height), func(t *testing.T) {
			s := NewScreen(Rows, Cols)
			s.Write(fmt.Appendf(nil, "\x1b[?47h%s\x1b[%d;1H\x1b[?25h", strings.Repeat("─", 200), height))
			s.Write(fmt.Appendf(nil, "\x1b[?25l\x1b[2J\x1b[H%s\x1b[12;1HEnter to confirm\x1b[?25h", strings.Repeat("─", 200)))
			if v := s.View(); v.Unreliable || v.Width != 200 || v.Height != height || v.Lines[11] != "Enter to confirm" {
				t.Fatalf("short dialog changed viewport: %d×%d, unreliable=%v", v.Width, v.Height, v.Unreliable)
			}
			if height < MinRows {
				term := Term{c: &Conn{screen: s, writeSem: make(chan struct{}, 1)}, ctx: context.Background()}
				if err := term.Send(AllowKeys()); !errors.Is(err, ErrScreenTooSmall) {
					t.Errorf("short dialog in small viewport: %v, want ErrScreenTooSmall", err)
				}
			}
		})
	}
}

func TestShortDialogStillAcceptsSmallerViewport(t *testing.T) {
	s := NewScreen(Rows, Cols)
	s.Write(fmt.Appendf(nil, "\x1b[?47h%s\x1b[50;1H\x1b[?25h", strings.Repeat("─", 200)))
	s.Write(fmt.Appendf(nil, "\x1b[?25l\x1b[2J\x1b[H%s\x1b[12;1HEnter to confirm\x1b[?25h", strings.Repeat("─", 200)))
	s.Write(fmt.Appendf(nil, "\x1b[?25l\x1b[2J\x1b[H%s\x1b[20;1H\x1b[?25h", strings.Repeat("─", 100)))
	if v := s.View(); v.Unreliable || v.Width != 100 || v.Height != 20 {
		t.Fatalf("smaller viewport after dialog: %d×%d, unreliable=%v", v.Width, v.Height, v.Unreliable)
	}
	term := Term{c: &Conn{screen: s, writeSem: make(chan struct{}, 1)}, ctx: context.Background()}
	if err := term.Send(AllowKeys()); !errors.Is(err, ErrScreenTooSmall) {
		t.Errorf("smaller viewport after dialog: %v, want ErrScreenTooSmall", err)
	}
}

func TestInitialShortAlternateDialogKeepsPTYHeight(t *testing.T) {
	s := NewScreen(Rows, Cols)
	s.Write(fmt.Appendf(nil, "\x1b[?47h%s\x1b[12;1HEnter to confirm\x1b[?25h", strings.Repeat("─", 200)))
	if v := s.View(); v.Unreliable || v.Width != 200 || v.Height != Rows {
		t.Fatalf("initial dialog viewport: %d×%d, unreliable=%v", v.Width, v.Height, v.Unreliable)
	}
}
