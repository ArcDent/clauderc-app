package release

import (
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
)

// imageTags runs scripts/image-tags.sh against a ghcr.io that holds pages of
// tags, answering with status once they are read.
func imageTags(t *testing.T, version, status string, pages ...string) (string, error) {
	t.Helper()
	dir := t.TempDir()
	write := func(file, text string) {
		if err := os.WriteFile(filepath.Join(dir, file), []byte(text), 0o700); err != nil {
			t.Fatal(err)
		}
	}
	last := ""
	for _, page := range pages {
		write("page-"+last, page)
		names := strings.Fields(page)
		last = names[len(names)-1]
	}
	write("curl", `#!/bin/bash
while [[ $1 != http* ]]; do
  case $1 in
    -o) out=$2; shift 2 ;;
    -u) [[ $2 == me:secret ]] || exit 9; shift 2 ;;
    -H) [[ $2 == "Authorization: Bearer pull" ]] || exit 9; shift 2 ;;
    -w|--retry|--connect-timeout|--max-time) shift 2 ;;
    *) shift ;;
  esac
done
case $1 in
  'https://ghcr.io/token?service=ghcr.io&scope=repository:owner/clauderc-relay:pull') echo '{"token":"pull"}' >"$out"; printf 200 ;;
  'https://ghcr.io/v2/owner/clauderc-relay/tags/list?n=1000&last='*)
    page="$FAKE/page-${1##*last=}"
    if [[ -f $page ]]; then jq -Rn '{tags: [inputs | splits(" ")]}' <"$page" >"$out"; printf 200
    else echo '{"tags":[]}' >"$out"; printf "$STATUS"; fi ;;
  *) exit 9 ;;
esac
`)
	script, err := filepath.Abs("../../scripts/image-tags.sh")
	if err != nil {
		t.Fatal(err)
	}
	cmd := exec.Command("bash", script, "ghcr.io/owner/clauderc-relay", version)
	cmd.Env = []string{"PATH=" + dir + ":" + os.Getenv("PATH"), "FAKE=" + dir, "STATUS=" + status, "REGISTRY_USER=me", "REGISTRY_TOKEN=secret", "LC_ALL=C"}
	out, err := cmd.CombinedOutput()
	return string(out), err
}

// A tag run again after newer releases must not take their floating tags back.
func TestImageFloatingTagsNeverGoBack(t *testing.T) {
	for _, tc := range []struct {
		name, version, status string
		pages                 []string
		minor, latest         string
	}{
		{"highest so far", "1.5.0", "200", []string{"1.3.10 1.4.9 1.4 1.5.0-rc.1 latest"}, "true", "true"},
		{"run again", "1.5.0", "200", []string{"1.5 1.5.0 latest"}, "true", "true"},
		{"higher patch", "1.4.9", "200", []string{"1.4 1.4.9 1.4.10 latest"}, "false", "false"},
		{"higher minor only", "1.4.9", "200", []string{"1.4 1.4.9 1.10.0 1.40.1 latest"}, "true", "false"},
		{"higher one on a later page", "1.4.9", "200", []string{"1.4 1.4.9", "latest 2.0.0"}, "true", "false"},
		{"higher prerelease only", "1.4.9", "200", []string{"1.5.0-beta.1"}, "true", "true"},
		{"prerelease", "1.6.0-beta.1", "200", []string{"1.5.0"}, "false", "false"},
		{"first image", "1.0.0", "404", nil, "true", "true"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			out, err := imageTags(t, tc.version, tc.status, tc.pages...)
			if want := "minor=" + tc.minor + "\nlatest=" + tc.latest + "\n"; err != nil || out != want {
				t.Fatalf("got %q (%v), want %q", out, err, want)
			}
		})
	}
	if out, err := imageTags(t, "1.4.9", "500"); err == nil || !strings.Contains(out, "无法读取 owner/clauderc-relay 已有的标签：HTTP 500") {
		t.Fatalf("an unreadable registry: %q (%v)", out, err)
	}
}
