package release

import (
	"crypto/sha512"
	"encoding/base64"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
)

const npmVersion = "1.4.0"

var npmNames = []string{"clauderc-darwin-arm64", "clauderc-darwin-x64", "clauderc-linux-arm64", "clauderc-linux-x64", "clauderc"}

func npmWrite(t *testing.T, dir, file, text string) {
	t.Helper()
	if err := os.WriteFile(filepath.Join(dir, file), []byte(text), 0o700); err != nil {
		t.Fatal(err)
	}
}

func npmRead(t *testing.T, dir, file string) string {
	t.Helper()
	b, err := os.ReadFile(filepath.Join(dir, file))
	if err != nil {
		t.Fatal(err)
	}
	return string(b)
}

func npmDir(t *testing.T, responses string) string {
	t.Helper()
	dir := t.TempDir()
	for _, name := range npmNames {
		npmWrite(t, dir, "arcdent-"+name+"-"+npmVersion+".tgz", name)
		sum := sha512.Sum512([]byte(name))
		npmWrite(t, dir, name+".integrity", "sha512-"+base64.StdEncoding.EncodeToString(sum[:]))
	}
	npmWrite(t, dir, "clock", "0")
	npmWrite(t, dir, "calls", "")
	npmWrite(t, dir, "writes", "")
	npmWrite(t, dir, "date", `#!/bin/bash
[[ $1 == +%s ]] && echo "$(<clock)"
`)
	npmWrite(t, dir, "sleep", `#!/bin/bash
echo $(( $(<clock) + $1 )) >clock
`)
	npmWrite(t, dir, "npm", `#!/bin/bash
set -eu
case "$*" in
  'publish --access public --tag candidate '*)
    file=${6##*/}
    name=${file#arcdent-}
    name=${name%-$VERSION.tgz}
    echo "publish $name" >>calls
    echo "$name" >>writes
    : >"$name.sent"
    ;;
  'dist-tag add '*)
    pkg=${3#@arcdent/}
    name=${pkg%@*}
    echo "$pkg $4" >>writes
    if [[ ! -f $name.error ]]; then echo "\"$4\":\"${pkg##*@}\"" >"$name.tag"; fi
    ;;
  *) echo "unexpected npm $*" >&2; exit 1 ;;
esac
if [[ -f $name.error ]]; then cat "$name.error" >&2; exit 1; fi
`)
	npmWrite(t, dir, "curl", `#!/bin/bash
set -eu
while [[ $1 != -o ]]; do shift; done
out=$2
url=${!#}
case "$url" in
  https://registry.npmjs.org/@arcdent%2f*/"$VERSION")
    name=${url##*%2f}
    name=${name%/*}
    kind=metadata ;;
  https://registry.npmjs.org/-/package/@arcdent%2f*/dist-tags)
    name=${url##*%2f}
    name=${name%/dist-tags}
    kind=tags ;;
  https://registry.npmjs.org/@arcdent%2f*)
    [[ $* == *'Accept: application/vnd.npm.install-v1+json'* ]]
    name=${url##*%2f}
    kind=list ;;
  https://files.test/*) name=${url##*/}; kind=tgz ;;
  *) exit 1 ;;
esac
now=$(<clock)
echo "$now $kind $name" >>calls
visible=false
if [[ -f $name.sent ]]; then visible=true; fi
tags='"candidate":"99.0.0"'
if [[ -f $name.tag ]]; then tags+=",$(<"$name.tag")"; fi
integrity=$(<"$name.integrity")
content=$name
listed=$visible
`+responses+`
case $kind in
  tgz) printf %s "$content" >"$out" ;;
  tags) echo "{$tags}" >"$out" ;;
  list)
    if $listed; then echo "{\"versions\":{\"$VERSION\":{}}}" >"$out"; else echo '{"versions":{}}' >"$out"; fi ;;
  metadata)
    if ! $visible; then echo 404; exit 0; fi
    echo "{\"dist\":{\"integrity\":\"$integrity\",\"tarball\":\"https://files.test/$name\"}}" >"$out" ;;
esac
echo 200
`)
	return dir
}

func runNpm(t *testing.T, dir, wantError string, args ...string) string {
	t.Helper()
	script, err := filepath.Abs("../../scripts/publish-npm.sh")
	if err != nil {
		t.Fatal(err)
	}
	cmd := exec.Command("bash", append([]string{script}, args...)...)
	cmd.Dir = dir
	cmd.Env = []string{"PATH=" + dir + ":" + os.Getenv("PATH"), "GITHUB_RUN_ID=123", "VERSION=" + args[1], "LC_ALL=C"}
	out, err := cmd.CombinedOutput()
	if (err != nil) != (wantError != "") || !strings.Contains(string(out), wantError) {
		t.Fatalf("%v: error = %v, want %q; output:\n%s", args, err, wantError, out)
	}
	return string(out)
}

func checkNpm(t *testing.T, dir, seconds string, writes []string) {
	t.Helper()
	if got := strings.TrimSpace(npmRead(t, dir, "clock")); got != seconds {
		t.Errorf("elapsed %s seconds, want %s", got, seconds)
	}
	if got, want := strings.TrimSpace(npmRead(t, dir, "writes")), strings.Join(writes, "\n"); got != want {
		t.Errorf("npm writes:\n%s\nwant:\n%s", got, want)
	}
}

func TestNpmWaitsForSlowestPlatform(t *testing.T) {
	dir := npmDir(t, `if [[ $name == clauderc-darwin-arm64 && $now -lt 308 ]]; then visible=false; fi`)
	out := runNpm(t, dir, "", "publish", npmVersion, ".")
	checkNpm(t, dir, "310", npmNames)
	calls := npmRead(t, dir, "calls")
	if !strings.Contains(calls, "publish "+strings.Join(npmNames, "\npublish ")+"\n0 metadata") ||
		strings.Count(calls, " metadata clauderc\n") != 2 || !strings.Contains(calls, "0 tgz clauderc\n") ||
		!strings.HasSuffix(calls, "310 tgz clauderc-darwin-arm64\n") || strings.Count(out, "可以安装了，内容和这次构建一致") != 5 {
		t.Errorf("calls:\n%s\noutput:\n%s", calls, out)
	}
}

// npm install skips an optional platform package its cached list does not show.
func TestNpmWaitsForInstallList(t *testing.T) {
	dir := npmDir(t, `if [[ $name == clauderc-linux-x64 && $now -lt 300 ]]; then listed=false; fi`)
	runNpm(t, dir, "", "publish", npmVersion, ".")
	checkNpm(t, dir, "300", npmNames)
}

func TestNpmTimeoutListsPendingPackages(t *testing.T) {
	dir := npmDir(t, `
if $visible; then
  if [[ $now == 10 ]]; then echo 3590 >clock; fi
  case "$name" in
    clauderc-linux-arm64) echo 429; exit 0 ;;
    clauderc) if (( now > 0 )); then echo 503; exit 0; fi; visible=false ;;
  esac
fi`)
	out := runNpm(t, dir, "gh run rerun 123 --failed", "publish", npmVersion, ".")
	checkNpm(t, dir, "3600", npmNames)
	if !strings.Contains(out, "等了 60 分钟仍没全部就绪：@arcdent/clauderc-linux-arm64 HTTP 429、@arcdent/clauderc HTTP 503。") {
		t.Error(out)
	}
}

func TestNpmMissingFileStopsAllUploads(t *testing.T) {
	dir := npmDir(t, "")
	if err := os.Remove(filepath.Join(dir, "arcdent-clauderc-"+npmVersion+".tgz")); err != nil {
		t.Fatal(err)
	}
	runNpm(t, dir, "读不到", "publish", npmVersion, ".")
	checkNpm(t, dir, "0", nil)
}

func TestNpmMismatch(t *testing.T) {
	for _, tc := range []struct {
		name, response string
		writes         []string
	}{
		{"before upload", `visible=true; integrity=wrong`, nil},
		{"after upload", `integrity=wrong`, npmNames},
		{"download", `content=wrong`, npmNames},
	} {
		t.Run(tc.name, func(t *testing.T) {
			dir := npmDir(t, `if [[ $name == clauderc ]]; then `+tc.response+`; fi`)
			runNpm(t, dir, "@arcdent/clauderc@1.4.0 在 registry 上的内容和这次构建的包不一致", "publish", npmVersion, ".")
			checkNpm(t, dir, "0", tc.writes)
		})
	}
}

func TestNpmRerunAndConflicts(t *testing.T) {
	dir := npmDir(t, `if [[ $name == clauderc && $now == 0 ]]; then visible=false; fi`)
	npmWrite(t, dir, npmNames[0]+".sent", "")
	npmWrite(t, dir, npmNames[1]+".error", "E403 previously published version")
	npmWrite(t, dir, "clauderc.error", "E409 previously staged version")
	runNpm(t, dir, "", "publish", npmVersion, ".")
	checkNpm(t, dir, "10", npmNames[1:])
	npmWrite(t, dir, "calls", "")
	runNpm(t, dir, "", "publish", npmVersion, ".")
	checkNpm(t, dir, "10", npmNames[1:])
	calls := npmRead(t, dir, "calls")
	for _, name := range npmNames {
		if strings.Count(calls, " tgz "+name+"\n") != 1 {
			t.Errorf("expected one download of %s on rerun:\n%s", name, calls)
		}
	}
}

func TestNpmForbidden(t *testing.T) {
	dir := npmDir(t, "")
	npmWrite(t, dir, npmNames[0]+".error", "E403 access denied")
	out := runNpm(t, dir, "@arcdent/clauderc-darwin-arm64@1.4.0", "publish", npmVersion, ".")
	if !strings.Contains(out, "E403 access denied") {
		t.Error(out)
	}
	checkNpm(t, dir, "0", npmNames[:1])
}

func TestNpmTransientErrors(t *testing.T) {
	dir := npmDir(t, `
if $visible && [[ $name == clauderc ]]; then
  case "$now/$kind" in
    0/metadata) echo 503; exit 0 ;;
    10/metadata) exit 28 ;;
    20/tgz) echo 404; exit 0 ;;
  esac
fi`)
	runNpm(t, dir, "", "publish", npmVersion, ".")
	checkNpm(t, dir, "30", npmNames)
}

func npmTags(version, tag string) []string {
	var tags []string
	for _, name := range npmNames {
		tags = append(tags, name+"@"+version+" "+tag)
	}
	return tags
}

func TestNpmPromoteResumesWithMainLast(t *testing.T) {
	dir := npmDir(t, `if [[ $name == clauderc && $now -lt 10 ]]; then tags='"latest":"1.3.0"'; fi`)
	npmWrite(t, dir, npmNames[2]+".error", "denied")
	tags := npmTags(npmVersion, "latest")
	runNpm(t, dir, "Allow npm dist-tag", "promote", npmVersion)
	checkNpm(t, dir, "0", tags[:3])
	if err := os.Remove(filepath.Join(dir, npmNames[2]+".error")); err != nil {
		t.Fatal(err)
	}
	npmWrite(t, dir, "writes", "")
	runNpm(t, dir, "", "promote", npmVersion)
	checkNpm(t, dir, "10", tags[2:])
}

func TestNpmHigherLatestDoesNotChangeTags(t *testing.T) {
	dir := npmDir(t, "")
	npmWrite(t, dir, "clauderc.tag", `"latest":"1.10.0"`)
	out := runNpm(t, dir, "", "promote", npmVersion)
	if !strings.Contains(out, "@arcdent/clauderc 的 latest 已经是更高的 1.10.0，这次不改") {
		t.Error(out)
	}
	checkNpm(t, dir, "0", nil)
}

func TestNpmPrereleaseOnlyChangesNext(t *testing.T) {
	const beta = "1.4.0-beta.2"
	dir := npmDir(t, "")
	npmWrite(t, dir, npmNames[0]+".tag", `"next":"1.4.0-beta.10"`)
	runNpm(t, dir, "", "promote", beta)
	checkNpm(t, dir, "0", npmTags(beta, "next")[1:])
}

func TestNpmTagReadFailure(t *testing.T) {
	dir := npmDir(t, `echo 503; exit 0`)
	runNpm(t, dir, "无法读取 @arcdent/clauderc 的 latest", "promote", npmVersion)
	checkNpm(t, dir, "0", nil)
}

func TestNpmTagReadbackNeverMatches(t *testing.T) {
	dir := npmDir(t, `tags='"latest":"1.3.0"'`)
	runNpm(t, dir, "Allow npm dist-tag", "promote", npmVersion)
	checkNpm(t, dir, "30", npmTags(npmVersion, "latest")[:1])
}
