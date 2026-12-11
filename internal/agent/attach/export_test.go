package attach

// PID is the attach process id, for tests that signal or watch the process.
func (c *Conn) PID() int { return c.cmd.Process.Pid }
