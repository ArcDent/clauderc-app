<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/readme/en/hero-dark.svg">
    <img alt="clauderc: View and control Claude Code background sessions on your computer from your phone" src="design/readme/en/hero.svg" width="100%">
  </picture>
</p>

<p align="center">
  <b>English</b> · <a href="README.zh-CN.md">简体中文</a>
</p>

<p align="center">
  <a href="#features">Features</a> ·
  <a href="#how-it-connects">How it connects</a> ·
  <a href="#quick-start">Quick start</a> ·
  <a href="#configuration">Configuration</a> ·
  <a href="../../releases/latest">Latest release</a>
</p>

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/screenshots/cover-dark.png">
    <img alt="clauderc app screens: session list, permission approval, subagents and task list, and git timeline" src="design/screenshots/cover.png" width="100%">
  </picture>
</p>

The app's interface is in Chinese. The illustrations below are translated for reference.

## Features

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/readme/en/ask-dark.svg">
    <img alt="Respond right away" src="design/readme/en/ask.svg" width="100%">
  </picture>
</p>

- Approve, deny, or answer permission requests and questions from your phone. Both single-question and multi-question prompts work.
- Turn on **Notify when waiting** (等你时通知) to get a system notification on your lock screen whenever a session needs you. Tap it to open that session directly.
- Jump straight to another waiting session, even one on a different host. A host is the computer running Claude Code.
- See the reset countdown when your account hits a usage limit, and schedule a message that resumes the session once it resets.

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/readme/en/chat-dark.svg">
    <img alt="Chat, images, rewind" src="design/readme/en/chat.svg" width="100%">
  </picture>
</p>

- Follow transcripts in real time and send text or images. Claude can also send images back to your phone.
- Read replies with rendered Markdown, tables, and math formulas, and copy any code block with a single tap.
- Queue new messages while Claude is working, or tap **Send now** (立即发送) to deliver them right away.
- Swipe left on any message you sent to rewind to the point before it. Choose conversation only, code only, or both. It works the same way as `/rewind` on your computer.

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/readme/en/sessions-dark.svg">
    <img alt="One app, many hosts" src="design/readme/en/sessions.svg" width="100%">
  </picture>
</p>

- Manage multiple hosts in one app. The app groups sessions first by launch profile, the API endpoint used to start a session, and then by directory.
- Start a new session from an existing launch profile, with account login (the official account signed in on the host), or with your own API endpoint and API key.
- Stop or remove sessions, fork a new session from the current context, or start one in a new git worktree with its own directory.

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/readme/en/usage-dark.svg">
    <img alt="Progress and usage" src="design/readme/en/usage.svg" width="100%">
  </picture>
</p>

- Inspect what each subagent spawned by Claude is doing, and see which item the task list is on.
- Switch to a live terminal view and press keys directly.
- Check your account's 5-hour and weekly usage, plus each session's context usage.
- Let the host run automatic cache renewal when a session's prompt cache is about to expire, so your next message does not have to write the whole context to the cache again.

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/readme/en/git-dark.svg">
    <img alt="Git on your phone" src="design/readme/en/git.svg" width="100%">
  </picture>
</p>

- Browse multi-branch commit timelines, commit details, and file diffs.
- Stage or unstage files, write a message, and commit.
- Switch branches, pull, and push.

## How it connects

You deploy the relay server on a Linux server with a public address. Both your phone and your host connect outbound to the relay server, so your host does not need any open inbound ports.

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/readme/en/flow-dark.svg">
    <img alt="Both your phone and your host connect outbound to the relay server. Your phone sends messages and keystrokes, and clauderc on the host types them into the Claude Code session, then sends transcripts and approval requests back to your phone." src="design/readme/en/flow.svg" width="100%">
  </picture>
</p>

| Program | Where it runs | What it does |
|---|---|---|
| Relay server `relay` | Linux server with a public address, Docker, and an HTTPS reverse proxy | Authenticates your phone and hosts, and forwards data between them |
| The `clauderc` host program | macOS or Linux computer running Claude Code, with Node.js 18 or newer | Discovers background sessions, syncs transcripts and usage, and turns actions from your phone into keystrokes in the session |
| Android app | Phone running Android 10 or newer | Pairs via QR code to view and control sessions |

## Quick start

1. Start the relay server on your server with Docker, and forward HTTPS and WebSocket traffic through a reverse proxy.
2. Run `npm i -g @arcdent/clauderc` on your host, create `agent.toml`, and run `clauderc start`.
3. Install the APK from [Releases](../../releases/latest) on your phone, run `clauderc pair` on your host, and scan the QR code in the app to pair.

Expand the sections below for the commands and configuration for each step. Prebuilt binaries for each platform and `compose.yaml` are also in Releases, and the relay server image is `ghcr.io/arcdent/clauderc-relay`.

<details>
<summary><b>1. Deploy the relay server</b></summary>

Your server needs Docker. The relay image supports both amd64 and arm64. Replace the URL below with your own, then pull and start the container:

```sh
docker run -d --name clauderc-relay --restart unless-stopped \
  -e PUBLIC_URL=wss://relay.example.com -e TRUSTED_PROXIES=172.17.0.1/32 \
  -p 127.0.0.1:8787:8787 -v clauderc-relay:/data \
  ghcr.io/arcdent/clauderc-relay:latest
```

If you prefer Docker Compose, place `compose.yaml` from Releases in a directory on your server, such as `/opt/clauderc-relay`, and create a `.env` file next to it:

```sh
PUBLIC_URL=wss://relay.example.com
```

Run `docker compose up -d` in that directory. To upgrade later, run `docker compose pull && docker compose up -d`.

If you have this repository locally, the deployment script can run the Docker Compose setup over ssh for you. Your server needs Compose v2, and the ssh user must be able to run `docker` directly. The script prints the next steps once the health check passes. Run the same command again to upgrade:

```sh
scripts/deploy-relay.sh <ssh-host> wss://relay.example.com
```

On first startup, the relay container generates an enrollment key that hosts use to join the relay. The Docker volume stores both the enrollment key and pairing data.

Available settings for `.env` and the deployment script:

| Setting | Default | Description |
|---|---|---|
| `PUBLIC_URL` in `.env` | Required | The `wss://` URL that phones and hosts connect to |
| `RELAY_BIND` in `.env` | `127.0.0.1:8787` | Address the relay binds to on the server |
| `RELAY_IMAGE` in `.env` | `ghcr.io/arcdent/clauderc-relay:latest` | Image to run. You can point it to a mirror or pin a version such as `ghcr.io/arcdent/clauderc-relay:1.2.3` |
| `TRUSTED_PROXIES` in `.env` | `172.30.87.1/32` | Proxy subnets trusted for `X-Forwarded-For`, separated by commas or spaces (write a single IP with `/32`). The default is the Compose network gateway, the address a reverse proxy on the server uses to connect to the container. Leave empty to trust no proxies |
| Local env var `SSH` | `ssh` | The ssh command the deployment script uses. You can include flags, such as `SSH="ssh -p 2222"` |
| Local env var `REMOTE_DIR` | `/opt/clauderc-relay` | Directory the deployment script uses on the server |
| Local env var `RELAY_IMAGE` | Unset | When set, the deployment script writes it into the server's `.env` |

Configure your reverse proxy to forward `https://relay.example.com` to `127.0.0.1:8787` with WebSocket upgrade support.

For Caddy:

```
relay.example.com {
	reverse_proxy 127.0.0.1:8787
}
```

For nginx, pass the WebSocket upgrade headers and `X-Forwarded-For`:

```nginx
location / {
	proxy_pass http://127.0.0.1:8787;
	proxy_http_version 1.1;
	proxy_set_header Upgrade $http_upgrade;
	proxy_set_header Connection "upgrade";
	proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
	proxy_read_timeout 600s;
}
```

Your reverse proxy must allow connections to stay idle for at least 5 minutes, so do not shorten `proxy_read_timeout` above. When you turn on **Notify when waiting** (等你时通知) and move the app to the background, the relay sends a heartbeat only every 4 minutes so your phone wakes less often. Caddy imposes no idle timeout by default.

The relay counts failed pairing attempts per phone using `X-Forwarded-For`, and it only trusts that header from configured trusted proxies. Caddy adds `X-Forwarded-For` automatically. In the `docker run` command above, `172.17.0.1` is Docker's default bridge gateway; you can check yours with `docker network inspect bridge`.

Verify the relay is healthy by running `curl https://relay.example.com/healthz`. A `200` response means it is working.

If you do not use Docker, you can run `relay-linux-<arch>` from Releases directly:

1. Generate an enrollment key with `openssl rand -hex 32` and save it to a file with `600` permissions.
2. Write `relay.toml` following the [Configuration](#configuration) section.
3. Run `relay serve --config <path-to-relay.toml>`.

</details>

<details>
<summary><b>2. Install the host program</b></summary>

Your host needs Node.js 18 or newer:

```sh
npm i -g @arcdent/clauderc
clauderc --version
```

npm installs only the package matching your host's OS and architecture. It supports macOS and Linux on x64 and arm64. If you prefer not to use npm, download `agent-<os>-<arch>` from Releases and substitute that binary name for `clauderc` in the commands below.

First, copy the enrollment key from your relay server to your host. The command below assumes a Docker Compose deployment in `/opt/clauderc-relay`. If you used `docker run`, replace the quoted command with `docker exec clauderc-relay cat /data/enroll.key`:

```sh
mkdir -p ~/.config/clauderc && (umask 077; ssh <ssh-host> 'cd /opt/clauderc-relay && docker compose exec -T relay cat /data/enroll.key' > ~/.config/clauderc/enroll.key)
```

Next, create `~/.config/clauderc/agent.toml`:

```toml
relay_url = "wss://relay.example.com"
name = "Study Mac"
claude_path = "/Users/me/.nvm/versions/node/v22.23.2/bin/claude"
enroll_key_file = "/Users/me/.config/clauderc/enroll.key"
```

Test it in the foreground first to confirm it connects to the relay, then run it in the background:

```sh
clauderc run     # Run in the foreground; press Ctrl+C to stop
clauderc start   # Run in the background; keeps running after you close the terminal
clauderc stop    # Stop the background process
```

Only one instance of the `clauderc` host program can run per configuration file. If one is already running, `clauderc run` prints its PID and exits.

Background runs write the PID and logs to `agent.pid` and `agent.log` in the same directory as the config file.

To start the host program automatically when the computer starts, install it as a system service. Do not run it alongside `clauderc start`:

```sh
clauderc service install            # Write the service file and print the enable command
clauderc service install --dry-run  # Print the output without writing any files
```

Installing does not enable the service automatically. Run the command it prints to enable it. Service file and log locations:

| OS | Service file | Log |
|---|---|---|
| macOS | `~/Library/LaunchAgents/clauderc.agent.plist` | `~/Library/Logs/clauderc-agent.log` |
| Linux | `~/.config/systemd/user/clauderc-agent.service` | |

On Linux, run `loginctl enable-linger $USER` if you want the service to stay running when you are not logged in.

Keep these points in mind before running as a system service:

- The service file points to the global npm install path for your current Node.js version. If you switch Node.js versions with nvm and reinstall there, run `clauderc service install` again, or the service will keep running the binary from the old directory.
- A service's `PATH` usually does not include a `claude` binary installed via nvm, so set `claude_path` to an absolute path.
- The service environment does not need variables such as `ANTHROPIC_BASE_URL`. You enter the API endpoint, API key, and model in the app when starting a new session, and waking an existing session reuses its own recorded launch arguments.

</details>

<details>
<summary><b>3. Install the app and pair</b></summary>

Install the APK from Releases on your phone. Then run this command on any host:

```sh
clauderc pair
```

Your terminal prints a QR code and its expiration time. Scan it with the app to pair. Each pairing code expires in 5 minutes and works once.

Once paired, you can list or revoke paired phones from any host:

```sh
clauderc devices         # List paired phones
clauderc revoke <id>     # Revoke a phone and disconnect it immediately
```

When you stop using clauderc, stop the service on each host first, then stop the relay container. For Docker Compose, run `docker compose down` in the deployment directory. For `docker run`, run `docker rm -f clauderc-relay`.

</details>

## Configuration

<details>
<summary><b>Relay server <code>relay.toml</code></b> (only needed without Docker)</summary>

When you deploy with Docker, the container generates this file from `PUBLIC_URL` and `TRUSTED_PROXIES` automatically, so you do not need to write it.

| Key | Required | Description |
|---|---|---|
| `listen` | No | Local address the relay listens on. Defaults to `127.0.0.1:8787`. Put a reverse proxy in front for HTTPS |
| `public_url` | Yes | The `wss://` URL that phones and hosts connect to. Embedded directly into pairing QR codes |
| `enroll_key_file` | Yes | Path to the enrollment key file. Permissions must be `600` or stricter |
| `state_file` | Yes | Path to the state file storing the host list and credential digests of paired phones, with `600` permissions |
| `trusted_proxies` | No | List of trusted proxy subnets, such as `["172.30.87.1/32"]`. The relay uses `X-Forwarded-For` to identify a phone's IP only when the direct connection comes from these subnets. Loopback addresses are always trusted, so you can omit this when the reverse proxy runs directly on the same server |

</details>

<details>
<summary><b>Host <code>agent.toml</code></b> (default <code>~/.config/clauderc/agent.toml</code>)</summary>

Every command accepts `--config <path>` to use a different config file.

| Key | Required | Description |
|---|---|---|
| `relay_url` | Yes | Relay server URL. Accepts `https://` or `wss://` only |
| `name` | No | Display name for this host in the app. Defaults to the hostname |
| `claude_path` | No | Path to the `claude` executable. Defaults to looking up `claude` on `PATH`. Must not be a wrapper script that adds arguments |
| `enroll_key_file` | Yes, unless set by env var | Path to the enrollment key file. Permissions must be `600` or stricter |
| `claude_dir` | No | Claude Code data directory. Defaults to `~/.claude` |

You can also pass the enrollment key in the `CLAUDERC_ENROLL_KEY` environment variable, which takes precedence over `enroll_key_file`.

The `clauderc` host program creates the following files in the same directory as `agent.toml`. You do not need to edit them:

- `machine-id` identifies this host. The host program generates it on first run. Do not copy it to another host, or the relay will reject the second host when it starts.
- `profiles.json` stores discovered launch profiles and the latest launch arguments for each profile, with `600` permissions. Profile groups stay visible even after you remove all sessions, and the app reads the API endpoint and model from this file when you start a session from a launch profile.
- `forks.json` tracks the parent of each session forked from an account login session, so the session list can nest forks under their original session.
- `launch/` holds files used when starting new sessions.
  - Settings copies for account login and API keys for custom endpoints (with `600` permissions).
  - `launch/user-skills/`, a directory containing only a symlink to `~/.claude/skills` so account login sessions can load your personal skills.
- `agent.pid` and `agent.log` store the PID and logs while `clauderc start` runs in the background.
- `agent.lock` ensures only one host program runs per configuration file and records the active PID.

The first time you start a session with account login, the host program automatically accepts Claude Code's folder trust prompt in `launch/user-skills/` so subsequent sessions include your personal skills. Account login sessions do not read `~/.claude/settings.json`, so they load personal skills through that directory, and Claude Code only loads skills from trusted directories.

If automatic trust fails, that launch returns an error. Follow the message: go to `launch/user-skills/` on the host, run `claude` once, select "Yes, I trust this folder", and start the session again.

The host program queries `api.anthropic.com` for 5-hour and weekly usage with your Claude Code login credentials. On macOS, it reads credentials from `Claude Code-credentials` in Keychain; on other systems, it reads `~/.claude/.credentials.json`. If you are not signed in to an official account on the host, the app does not show usage.

The app does not show a task list for sessions that set `CLAUDE_CODE_TASK_LIST_ID`, belong to a multi-agent team, or use `TodoWrite`.

</details>

## Development

See [AGENTS.md](AGENTS.md) for build, test, and development guidelines.

## License

Released under the [AGPL-3.0](LICENSE) license.
