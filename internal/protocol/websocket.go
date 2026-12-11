package protocol

import (
	"context"

	"github.com/coder/websocket"
)

// WSWriteChunk is the max payload per WebSocket fragment when streaming a large
// message, so control frames (Ping/Pong) can interleave cleanly between frames.
const WSWriteChunk = 64 << 10

// WriteMessage writes data as a text WebSocket message, fragmenting large
// payloads through Writer so control frames can be sent between chunks.
func WriteMessage(ctx context.Context, conn *websocket.Conn, data []byte) error {
	if len(data) <= WSWriteChunk {
		return conn.Write(ctx, websocket.MessageText, data)
	}
	w, err := conn.Writer(ctx, websocket.MessageText)
	if err != nil {
		return err
	}
	for off := 0; off < len(data); off += WSWriteChunk {
		if _, err := w.Write(data[off:min(off+WSWriteChunk, len(data))]); err != nil {
			return err
		}
	}
	return w.Close()
}
