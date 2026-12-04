package release

import (
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

const (
	tag       = "v1.4.0"
	releases  = "repos/owner/repo/releases"
	assetsURL = releases + "/42/assets"
	agent     = "agent-linux-amd64"
	relay     = "relay-linux-amd64"
	digest    = "sha256:e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
	draft     = `{"databaseId":42,"isDraft":true}`
	published = `{"databaseId":42,"isDraft":false}`
)

type ghCall struct {
	Args      []string
	Output    string
	Error     string
	Interrupt bool
}

func call(args ...string) ghCall {
	return ghCall{Args: args}
}

func view(tag, output string) ghCall {
	return ghCall{Args: []string{"release", "view", tag, "--json", "databaseId,isDraft"}, Output: output}
}

func draftStatus(output string) ghCall {
	return ghCall{Args: []string{"api", releases + "/42"}, Output: output}
}

func stillDraft(tag string) ghCall {
	return draftStatus(fmt.Sprintf(`{"id":42,"draft":true,"tag_name":%q}`, tag))
}

func notFound(tag string) ghCall {
	c := view(tag, "")
	c.Error = "release not found"
	return c
}

func list(output string) ghCall {
	return ghCall{Args: []string{"api", releases, "--paginate", "--slurp"}, Output: output}
}

func assets(output string) ghCall {
	return ghCall{Args: []string{"api", assetsURL, "--paginate", "--slurp"}, Output: output}
}

func assetList(names ...string) string {
	var entries []string
	for _, name := range names {
		entries = append(entries, fmt.Sprintf(`{"name":%q,"digest":%q,"state":"uploaded"}`, name, digest))
	}
	return "[[" + strings.Join(entries, ",") + "]]"
}

func TestFirstRelease(t *testing.T) {
	work := attachmentDir(t, agent, relay, "clauderc.apk", "compose.yaml", "SHA256SUMS")
	if err := os.Mkdir(filepath.Join(work, "npm"), 0o700); err != nil {
		t.Fatal(err)
	}
	runPublish(t, work, tag, "false", "",
		notFound(tag), list("[[]]"),
		call("release", "create", tag, "--verify-tag", "--generate-notes", "--title", tag, "--draft"),
		view(tag, draft),
		stillDraft(tag), call("release", "upload", tag, "--clobber", "./SHA256SUMS"),
		stillDraft(tag), call("release", "upload", tag, "--clobber", "./"+agent),
		stillDraft(tag), call("release", "upload", tag, "--clobber", "./clauderc.apk"),
		stillDraft(tag), call("release", "upload", tag, "--clobber", "./compose.yaml"),
		stillDraft(tag), call("release", "upload", tag, "--clobber", "./"+relay),
		assets(assetList(agent, relay, "clauderc.apk", "compose.yaml", "SHA256SUMS")),
		call("release", "edit", tag, "--draft=false", "--prerelease=false"),
	)
}

func TestInterruptedUploadResumesDraft(t *testing.T) {
	work := attachmentDir(t, agent, relay)
	interrupted := call("release", "upload", tag, "--clobber", "./"+relay)
	interrupted.Interrupt = true
	runPublish(t, work, tag, "false", "signal: killed",
		notFound(tag), list("[[]]"),
		call("release", "create", tag, "--verify-tag", "--generate-notes", "--title", tag, "--draft"),
		view(tag, draft), stillDraft(tag), call("release", "upload", tag, "--clobber", "./"+agent), stillDraft(tag), interrupted,
	)
	// The first upload succeeded before the interruption, leaving a partial draft.
	runPublish(t, work, tag, "false", "",
		view(tag, draft),
		stillDraft(tag), call("release", "upload", tag, "--clobber", "./"+agent),
		stillDraft(tag), call("release", "upload", tag, "--clobber", "./"+relay),
		assets(assetList(agent, relay)),
		call("release", "edit", tag, "--draft=false", "--prerelease=false"),
	)
}

func TestDraftUploadStopsWhenReleaseIsNoLongerConfirmedDraft(t *testing.T) {
	missing := draftStatus("")
	missing.Error = "HTTP 404"
	for _, tc := range []struct {
		name, errorText string
		status          ghCall
	}{
		{"published", "Release " + tag + " 已公开，停止覆盖附件，请重跑", draftStatus(`{"id":42,"draft":false}`)},
		{"not found", "无法确认 Release " + tag + " 仍是草稿", missing},
		{"retagged", "Release " + tag + " 的草稿已改了标签，停止上传", stillDraft("v1.4.1")},
	} {
		t.Run(tc.name, func(t *testing.T) {
			runPublish(t, attachmentDir(t, agent, relay), tag, "false", tc.errorText,
				view(tag, draft), stillDraft(tag),
				call("release", "upload", tag, "--clobber", "./"+agent), tc.status,
			)
		})
	}
}

func TestWebDraftKeepsNotes(t *testing.T) {
	work := attachmentDir(t, agent)
	runPublish(t, work, tag, "false", "",
		notFound(tag),
		list(`[[{"id":99,"tag_name":"v1.3.8","draft":false}],[{"id":42,"tag_name":"v1.4.0","draft":true,"name":"自写标题","body":"自写说明"}]]`),
		stillDraft(tag), call("release", "upload", tag, "--clobber", "./"+agent),
		assets(`[[{"name":"custom.txt"}],[{"name":"agent-linux-amd64","digest":"`+digest+`"}]]`),
		call("release", "edit", tag, "--draft=false", "--prerelease=false"),
	)
}

func TestWebDraftBecomesPrerelease(t *testing.T) {
	const beta = "v1.4.0-beta.1"
	runPublish(t, attachmentDir(t, agent), beta, "true", "",
		notFound(beta),
		list(`[[{"id":42,"tag_name":"v1.4.0-beta.1","draft":true,"prerelease":false,"body":"自写说明"}]]`),
		stillDraft(beta), call("release", "upload", beta, "--clobber", "./"+agent),
		assets(assetList(agent)),
		call("release", "edit", beta, "--draft=false", "--prerelease=true"),
	)
}

func TestDraftVerificationFailureDoesNotPublish(t *testing.T) {
	for _, tc := range []struct{ name, response string }{
		{"missing", assetList()},
		{"wrong digest", strings.Replace(assetList(agent), digest, "sha256:wrong", 1)},
	} {
		t.Run(tc.name, func(t *testing.T) {
			runPublish(t, attachmentDir(t, agent), tag, "false", "草稿附件缺失或摘要不一致："+agent,
				view(tag, draft), stillDraft(tag), call("release", "upload", tag, "--clobber", "./"+agent), assets(tc.response),
			)
		})
	}
}

func TestPublishedAssetsAlreadyComplete(t *testing.T) {
	work := attachmentDir(t, agent, relay)
	if err := os.WriteFile(filepath.Join(work, relay), []byte("abc"), 0o600); err != nil {
		t.Fatal(err)
	}
	download := call("api", releases+"/assets/7", "-H", "Accept: application/octet-stream")
	download.Output = "abc"
	runPublish(t, work, tag, "false", "",
		view(tag, published),
		assets(`[[{"name":"agent-linux-amd64","digest":"`+digest+`","state":"uploaded"},{"id":7,"name":"relay-linux-amd64","digest":null,"state":"uploaded"}]]`),
		download,
	)
}

func TestPublishedIncompleteAssetRequiresManualDeletion(t *testing.T) {
	runPublish(t, attachmentDir(t, agent, relay), tag, "false", "附件没有传完："+relay+"，请到 Release 网页删掉它再重跑",
		view(tag, published), assets(`[[{"id":7,"name":"relay-linux-amd64","state":"starter"}]]`),
	)
}

func TestPublishedIncompleteExtraAssetStopsBeforeVerifyingLocalAssets(t *testing.T) {
	runPublish(t, attachmentDir(t, agent, relay), tag, "false", "附件没有传完：extra.zip，请到 Release 网页删掉它再重跑",
		view(tag, published), assets(`[[{"id":7,"name":"agent-linux-amd64","state":"uploaded"}],[{"id":8,"name":"extra.zip","state":"starter"}]]`),
	)
}

func TestPublishedAssetDownloadFailureDoesNotSuggestDeletion(t *testing.T) {
	download := call("api", releases+"/assets/7", "-H", "Accept: application/octet-stream")
	download.Error = "HTTP 503"
	out := runPublish(t, attachmentDir(t, relay), tag, "false", "无法下载附件并计算摘要："+relay,
		view(tag, published), assets(`[[{"id":7,"name":"relay-linux-amd64","state":"uploaded"}]]`), download,
	)
	if strings.Contains(out, "删") {
		t.Errorf("temporary download failure suggested deletion:\n%s", out)
	}
}

func TestPublishedMissingAssetIsAdded(t *testing.T) {
	runPublish(t, attachmentDir(t, agent, relay), tag, "false", "",
		view(tag, published), assets(assetList(relay)),
		call("release", "upload", tag, "./"+agent),
	)
}

func TestPublishedMismatchDoesNotChangeAssets(t *testing.T) {
	work := attachmentDir(t, agent, relay)
	// A missing earlier file must not be uploaded before checking the later one.
	runPublish(t, work, tag, "false", "已公开的附件内容不一致："+relay,
		view(tag, published), assets(strings.Replace(assetList(relay), digest, "sha256:wrong", 1)),
	)
}

func TestUploadFailureDoesNotPublish(t *testing.T) {
	failed := call("release", "upload", tag, "--clobber", "./"+relay)
	failed.Error = "upload failed"
	runPublish(t, attachmentDir(t, agent, relay), tag, "false", "无法上传附件："+relay,
		view(tag, draft), stillDraft(tag), call("release", "upload", tag, "--clobber", "./"+agent), stillDraft(tag), failed,
	)
}

func TestReleaseLookupFailureDoesNotCreate(t *testing.T) {
	t.Run("view fails", func(t *testing.T) {
		failed := view(tag, "")
		failed.Error = "HTTP 503"
		runPublish(t, attachmentDir(t, agent), tag, "false", "查询 Release "+tag+" 失败", failed)
	})
	t.Run("list fails", func(t *testing.T) {
		failed := list("")
		failed.Error = "HTTP 403"
		runPublish(t, attachmentDir(t, agent), tag, "false", "无法列出 owner/repo 的 Release", notFound(tag), failed)
	})
	t.Run("list has no response", func(t *testing.T) {
		runPublish(t, attachmentDir(t, agent), tag, "false", "无法列出 owner/repo 的 Release", notFound(tag), list(""))
	})
}

func attachmentDir(t *testing.T, names ...string) string {
	t.Helper()
	dir := t.TempDir()
	for _, name := range names {
		if err := os.WriteFile(filepath.Join(dir, name), nil, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	return dir
}

func runPublish(t *testing.T, work, tag, prerelease, wantError string, calls ...ghCall) string {
	t.Helper()
	dir := t.TempDir()
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(exe, filepath.Join(dir, "gh")); err != nil {
		t.Fatal(err)
	}
	script, err := filepath.Abs("../../scripts/publish-release.sh")
	if err != nil {
		t.Fatal(err)
	}
	replies, err := json.Marshal(calls)
	if err != nil {
		t.Fatal(err)
	}
	logFile := filepath.Join(dir, "commands")
	cmd := exec.Command("/bin/bash", script, tag)
	cmd.Dir = work
	cmd.Env = append(cmd.Environ(), "PATH="+dir+":"+os.Getenv("PATH"), "LC_ALL=C",
		"GH_REPO=owner/repo", "PRERELEASE="+prerelease, "FAKE_GH_LOG="+logFile, "FAKE_GH_REPLIES="+string(replies))
	out, err := cmd.CombinedOutput()
	if wantError == "" && err != nil || wantError != "" && (err == nil || !strings.Contains(fmt.Sprintf("%v\n%s", err, out), wantError)) {
		t.Errorf("publish error = %v, want error text %q; output:\n%s", err, wantError, out)
	}
	log, err := os.ReadFile(logFile)
	if err != nil {
		t.Fatal(err)
	}
	var want strings.Builder
	for _, c := range calls {
		if err := json.NewEncoder(&want).Encode(c.Args); err != nil {
			t.Fatal(err)
		}
	}
	if string(log) != want.String() {
		t.Errorf("gh received:\n%s\nwant:\n%s", log, want.String())
	}
	return string(out)
}

func TestMain(m *testing.M) {
	if filepath.Base(os.Args[0]) == "gh" {
		if err := fakeGH(os.Args[1:]); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		os.Exit(0)
	}
	os.Exit(m.Run())
}

func fakeGH(args []string) error {
	path := os.Getenv("FAKE_GH_LOG")
	log, err := os.ReadFile(path)
	if err != nil && !os.IsNotExist(err) {
		return err
	}
	file, err := os.OpenFile(path, os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0o600)
	if err != nil {
		return err
	}
	defer file.Close()
	if err := json.NewEncoder(file).Encode(args); err != nil {
		return err
	}
	var replies []ghCall
	if err := json.Unmarshal([]byte(os.Getenv("FAKE_GH_REPLIES")), &replies); err != nil {
		return err
	}
	i := strings.Count(string(log), "\n")
	if i >= len(replies) || !slices.Equal(args, replies[i].Args) {
		return fmt.Errorf("unexpected gh command %q", args)
	}
	reply := replies[i]
	if reply.Interrupt {
		// The publisher is waiting for this upload in its own Bash process.
		publisher, err := os.FindProcess(os.Getppid())
		if err != nil {
			return err
		}
		return publisher.Kill()
	}
	if reply.Error != "" {
		return fmt.Errorf("%s", reply.Error)
	}
	_, err = fmt.Fprint(os.Stdout, reply.Output)
	return err
}
