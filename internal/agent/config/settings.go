package config

import (
	"bytes"
	"encoding/json"
	"errors"
	"log/slog"
	"os"
	"path/filepath"
)

// DisableIdleCompaction writes "idleCompaction": false into Claude Code's
// user settings, <claudeDir>/settings.json, unless the file already sets
// idleCompaction either way.
func DisableIdleCompaction(claudeDir string, log *slog.Logger) {
	disableIdleCompaction(claudeDir, log, readUserSettings)
}

func disableIdleCompaction(dir string, log *slog.Logger, read func(string) (settingsFile, error)) {
	changed, err := insertIdleSetting(dir, read)
	if errors.Is(err, errSettingsChanged) {
		changed, err = insertIdleSetting(dir, read)
	}
	switch {
	case errors.Is(err, errSettingsChanged):
		log.Warn("user settings changed while idle compaction was being turned off; left as is")
	case errors.Is(err, errInvalidSettings):
		log.Warn("user settings are not valid JSON; idle compaction left as is")
	case err != nil:
		log.Warn("could not turn off idle compaction", "err", err)
	case changed:
		log.Info("idle compaction turned off in user settings")
	}
}

var errInvalidSettings = errors.New("settings must be a JSON object")

var errSettingsChanged = errors.New("user settings changed")

type settingsFile struct {
	path string
	data []byte
	mode os.FileMode
}

func readUserSettings(dir string) (settingsFile, error) {
	path := filepath.Join(dir, "settings.json")
	for seen := map[string]bool{}; ; {
		fi, err := os.Lstat(path)
		if errors.Is(err, os.ErrNotExist) {
			return settingsFile{path: path, mode: 0600}, nil
		}
		if err != nil {
			return settingsFile{}, err
		}
		if fi.Mode()&os.ModeSymlink == 0 {
			b, err := os.ReadFile(path)
			return settingsFile{path: path, mode: fi.Mode().Perm(), data: b}, err
		}
		if seen[path] {
			return settingsFile{}, errors.New("settings symlink loop")
		}
		seen[path] = true
		target, err := os.Readlink(path)
		if err != nil {
			return settingsFile{}, err
		}
		// Resolve the directory before cleaning the path: ../ after a
		// symlink refers to its target's parent, not the link's parent.
		if !filepath.IsAbs(target) {
			target = filepath.Dir(path) + string(filepath.Separator) + target
		}
		parent, name := filepath.Split(target)
		parent, err = filepath.EvalSymlinks(parent)
		if err != nil {
			return settingsFile{}, err
		}
		path = filepath.Join(parent, name)
	}
}

func insertIdleSetting(dir string, read func(string) (settingsFile, error)) (bool, error) {
	if _, err := os.Stat(dir); errors.Is(err, os.ErrNotExist) {
		return false, nil
	} else if err != nil {
		return false, err
	}
	original, err := read(dir)
	if err != nil {
		return false, err
	}
	b := original.data
	if b == nil {
		b = []byte("{}\n")
	}
	var obj map[string]json.RawMessage
	if json.Unmarshal(b, &obj) != nil || obj == nil {
		return false, errInvalidSettings
	}
	if _, ok := obj["idleCompaction"]; ok {
		return false, nil
	}
	start := bytes.IndexByte(b, '{') + 1
	rest := b[start:]
	white := len(rest) - len(bytes.TrimLeft(rest, " \r\n\t"))
	insert := `"idleCompaction":false,`
	if len(obj) == 0 {
		insert = "\n  \"idleCompaction\": false\n"
		rest = rest[white:]
	} else if i := bytes.LastIndexByte(rest[:white], '\n'); i >= 0 {
		nl := "\n"
		if i > 0 && rest[i-1] == '\r' {
			nl = "\r\n"
		}
		insert = nl + string(rest[i+1:white]) + `"idleCompaction": false,`
	}
	tmp, err := os.CreateTemp(filepath.Dir(original.path), ".settings-*")
	if err != nil {
		return false, err
	}
	defer os.Remove(tmp.Name())
	if _, err = tmp.Write(bytes.Join([][]byte{b[:start], []byte(insert), rest}, nil)); err == nil {
		err = tmp.Chmod(original.mode)
	}
	if closeErr := tmp.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		return false, err
	}
	latest, err := read(dir)
	if err != nil {
		return false, err
	}
	if original.path != latest.path || original.mode != latest.mode || (original.data == nil) != (latest.data == nil) || !bytes.Equal(original.data, latest.data) {
		return false, errSettingsChanged
	}
	err = os.Rename(tmp.Name(), original.path)
	return err == nil, err
}

// GlobalConfig is Claude Code's global config file, which records the
// folders the user trusts: ~/.claude.json beside the default data
// directory, else inside the data directory, as with CLAUDE_CONFIG_DIR.
func GlobalConfig(claudeDir string) string {
	if home, err := os.UserHomeDir(); err == nil && claudeDir == filepath.Join(home, ".claude") {
		return filepath.Join(home, ".claude.json")
	}
	return filepath.Join(claudeDir, ".claude.json")
}
