<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/readme/zh-CN/hero-dark.svg">
    <img alt="clauderc：用手机远程查看和操作自己电脑上的 Claude Code 后台会话" src="design/readme/zh-CN/hero.svg" width="100%">
  </picture>
</p>

<p align="center">
  <a href="README.md">English</a> · <b>简体中文</b>
</p>

<p align="center">
  <a href="#功能一览">功能一览</a> ·
  <a href="#连接方式">连接方式</a> ·
  <a href="#快速开始">快速开始</a> ·
  <a href="#配置">配置</a> ·
  <a href="../../releases/latest">下载最新版</a>
</p>

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/screenshots/cover-dark.png">
    <img alt="clauderc 界面：会话列表、权限确认、子代理与任务清单、git 时间线" src="design/screenshots/cover.png" width="100%">
  </picture>
</p>

## 功能一览

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/readme/zh-CN/ask-dark.svg">
    <img alt="会话等你，马上回应" src="design/readme/zh-CN/ask.svg" width="100%">
  </picture>
</p>

- Claude 发起权限请求或提问时，可以在手机上直接批准、拒绝或回答，单题和多题提问都支持。
- 打开「等你时通知」后，锁屏时只要有会话在等你，手机就会弹出系统通知，点开直接进入那个会话。
- 别的会话也在等你确认时，可以直接跳过去，在另一台目标机上也行。目标机就是运行 Claude Code 的电脑。
- 账号达到限额时，APP 会显示重置倒计时，也可以设置到点后自动发一句话让会话继续。

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/readme/zh-CN/chat-dark.svg">
    <img alt="收发图文还能回溯" src="design/readme/zh-CN/chat.svg" width="100%">
  </picture>
</p>

- 实时看会话记录，发文字和图片。Claude 也能把图片发到手机上。
- 回复会渲染 Markdown、表格和公式，代码块点一下就能复制。
- Claude 正在工作时，新发的消息会排队，也可以立即发送。
- 左滑自己发过的消息可以回溯到那条消息之前，可选只回对话、只回代码或两者都回，效果和电脑上的 `/rewind` 一致。

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/readme/zh-CN/sessions-dark.svg">
    <img alt="多台电脑一起管" src="design/readme/zh-CN/sessions.svg" width="100%">
  </picture>
</p>

- 一个 APP 管多台目标机，会话先按启动档位、再按目录分组。启动档位就是启动时用的接口地址。
- 新建会话时可以选已有启动档位，用账户登录直接使用目标机上的官方账号，或手动填写接口地址和 API key。
- 可以停止或移出会话，从当前上下文 Fork 出新会话，或在新的 git worktree 独立目录里另开一个会话。

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/readme/zh-CN/usage-dark.svg">
    <img alt="看得见进度和用量" src="design/readme/zh-CN/usage.svg" width="100%">
  </picture>
</p>

- 可以查看 Claude 派出的每个子代理在做什么，以及任务清单做到第几条。
- 能切进实时终端视图直接按键。
- 查看账号 5 小时和每周用量，还有每个会话的上下文占用。
- 会话的提示缓存快过期时，目标机可以自动续期，避免缓存失效后重新写入整段上下文。

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/readme/zh-CN/git-dark.svg">
    <img alt="手机上就能用 git" src="design/readme/zh-CN/git.svg" width="100%">
  </picture>
</p>

- 查看多分支的提交时间线、提交详情和文件差异。
- 可以暂存、取消暂存，填好说明就能提交。
- 也能切换分支、拉取和推送。

## 连接方式

中转服务器部署在有公网地址的 Linux 服务器上，手机和目标机都主动连接中转服务器，所以目标机不需要对外开放端口。

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="design/readme/zh-CN/flow-dark.svg">
    <img alt="手机和目标机都主动连中转服务器。手机发出消息和按键，目标机上的 clauderc 把它们敲进 Claude Code 会话，再把会话记录和待确认传回手机" src="design/readme/zh-CN/flow.svg" width="100%">
  </picture>
</p>

| 程序 | 装在哪里 | 做什么 |
|---|---|---|
| 中转服务器 `relay` | 有公网地址的 Linux 服务器，要有 Docker 和 HTTPS 反向代理 | 认证手机和目标机，在两边之间转发数据 |
| 目标机程序 `clauderc` | 跑 Claude Code 的 macOS 或 Linux 电脑，要有 Node.js 18 或更新 | 发现后台会话，同步记录和用量，把手机上的操作换成按键敲进会话 |
| Android APP | Android 10 或更新的手机 | 扫码配对后查看和操作会话 |

## 快速开始

1. 在服务器上用 Docker 启动中转服务器，用反向代理转发 HTTPS 和 WebSocket。
2. 在目标机上运行 `npm i -g @arcdent/clauderc`，写好 `agent.toml`，再运行 `clauderc start`。
3. 在手机上安装 [Releases](../../releases/latest) 里的 APK，在目标机上运行 `clauderc pair`，用 APP 扫二维码完成配对。

每一步的命令和配置可以在下面展开查看。各平台的二进制文件和 `compose.yaml` 也在 Releases 里，中转服务器镜像是 `ghcr.io/arcdent/clauderc-relay`。

<details>
<summary><b>1. 部署中转服务器</b></summary>

服务器需要安装 Docker，支持 amd64 和 arm64 架构。把下面命令里的地址换成自己的，直接拉取镜像并启动：

```sh
docker run -d --name clauderc-relay --restart unless-stopped \
  -e PUBLIC_URL=wss://relay.example.com -e TRUSTED_PROXIES=172.17.0.1/32 \
  -p 127.0.0.1:8787:8787 -v clauderc-relay:/data \
  ghcr.io/arcdent/clauderc-relay:latest
```

如果想用 Docker Compose 管理，把 Releases 里的 `compose.yaml` 放进服务器上的一个目录，例如 `/opt/clauderc-relay`，并在同目录下写一个 `.env`：

```sh
PUBLIC_URL=wss://relay.example.com
```

然后在这个目录里运行 `docker compose up -d`，以后升级运行 `docker compose pull && docker compose up -d`。

如果本地有这个仓库，部署脚本可以经 ssh 自动完成上面的 Docker Compose 部署。服务器需要安装 Compose v2，且 ssh 登录用户要能直接执行 docker。脚本会在健康检查通过后打印后续步骤，以后升级时再运行一次即可：

```sh
scripts/deploy-relay.sh <ssh 主机> wss://relay.example.com
```

中转服务器容器首次启动时会自动生成注册密钥，目标机凭这个密钥接入中转服务器。注册密钥和配对数据一起保存在 Docker 卷里。

`.env` 和部署脚本可调的设置：

| 设置 | 默认 | 说明 |
|---|---|---|
| `.env` 的 `PUBLIC_URL` | 必填 | 手机和目标机使用的 `wss://` 地址 |
| `.env` 的 `RELAY_BIND` | `127.0.0.1:8787` | 中转服务器在宿主机上监听的地址 |
| `.env` 的 `RELAY_IMAGE` | `ghcr.io/arcdent/clauderc-relay:latest` | 要运行的镜像，可以换成镜像站的地址，或固定版本如 `ghcr.io/arcdent/clauderc-relay:1.2.3` |
| `.env` 的 `TRUSTED_PROXIES` | `172.30.87.1/32` | 允许采信 `X-Forwarded-For` 请求头的代理网段，多个网段用逗号或空格分隔，单个地址写成 `/32`。默认值是 Compose 网络网关，宿主机上的反向代理从这个地址连进容器。设为空则不信任任何代理 |
| 本地环境变量 `SSH` | `ssh` | 部署脚本用的 ssh 命令，可以带参数，如 `SSH="ssh -p 2222"` |
| 本地环境变量 `REMOTE_DIR` | `/opt/clauderc-relay` | 部署脚本在服务器上用的目录 |
| 本地环境变量 `RELAY_IMAGE` | 不设置 | 设置后部署脚本把它写进服务器的 `.env` |

反向代理需要把 `https://relay.example.com` 转发到 `127.0.0.1:8787`，并支持 WebSocket 升级。

Caddy 配置如下：

```
relay.example.com {
	reverse_proxy 127.0.0.1:8787
}
```

nginx 需要配置 WebSocket 升级头和 `X-Forwarded-For`：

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

反向代理至少要允许连接空闲 5 分钟，上面的 `proxy_read_timeout` 不要改短，因为手机开启「等你时通知」并退到后台后，中转服务器每 4 分钟才发一次心跳，让手机少唤醒几次。Caddy 默认不限制空闲时间。

中转服务器按 `X-Forwarded-For` 分别统计每台手机的配对失败次数，且只采信可信代理发来的请求头，Caddy 默认会带上它。上面 `docker run` 里的 `172.17.0.1` 是 Docker 默认网桥的网关，可以用 `docker network inspect bridge` 核对。

运行 `curl https://relay.example.com/healthz` 返回 200，说明中转服务器正常。

不用 Docker 时，也可以直接运行 Releases 里的 `relay-linux-<架构>`：

1. 用 `openssl rand -hex 32` 生成注册密钥，存成 600 权限的文件
2. 按[配置](#配置)一节写 `relay.toml`
3. 运行 `relay serve --config <relay.toml 的路径>`

</details>

<details>
<summary><b>2. 安装目标机程序</b></summary>

目标机需要 Node.js 18 或更新版本：

```sh
npm i -g @arcdent/clauderc
clauderc --version
```

npm 只会安装与目标机系统和架构对应的程序包，支持 macOS 和 Linux 的 x64、arm64。不用 npm 时，可以直接下载 Releases 里的 `agent-<系统>-<架构>`，把下面命令里的 `clauderc` 换成对应的文件名即可。

先把中转服务器上的注册密钥复制到目标机。下面这条命令适用于用 Docker Compose 部署在 `/opt/clauderc-relay` 的中转服务器。如果用 `docker run` 部署，把引号里的命令换成 `docker exec clauderc-relay cat /data/enroll.key`：

```sh
mkdir -p ~/.config/clauderc && (umask 077; ssh <ssh 主机> 'cd /opt/clauderc-relay && docker compose exec -T relay cat /data/enroll.key' > ~/.config/clauderc/enroll.key)
```

然后写 `~/.config/clauderc/agent.toml`：

```toml
relay_url = "wss://relay.example.com"
name = "书房的 Mac"
claude_path = "/Users/me/.nvm/versions/node/v22.23.2/bin/claude"
enroll_key_file = "/Users/me/.config/clauderc/enroll.key"
```

先在前台试运行，确认能连上中转服务器后，再放到后台运行：

```sh
clauderc run     # 前台运行，Ctrl+C 结束
clauderc start   # 在后台运行，关掉终端也不停
clauderc stop    # 结束后台运行
```

同一份配置只允许运行一个目标机程序。如果已经有一个在运行，再执行 `clauderc run` 会提示现有进程的进程号并退出。

后台运行的进程号和日志分别写在配置文件同目录的 `agent.pid` 和 `agent.log`。

想开机自动运行时，可以把目标机程序装成系统服务，但不要和 `clauderc start` 同时使用：

```sh
clauderc service install            # 写服务文件并打印启用命令
clauderc service install --dry-run  # 只打印，不写文件
```

执行安装后不会自动启用服务，按它输出的命令手动启用即可。服务文件和日志的位置：

| 系统 | 服务文件 | 日志 |
|---|---|---|
| macOS | `~/Library/LaunchAgents/clauderc.agent.plist` | `~/Library/Logs/clauderc-agent.log` |
| Linux | `~/.config/systemd/user/clauderc-agent.service` | |

在 Linux 上，如果希望系统用户未登录时服务也保持运行，再执行一次 `loginctl enable-linger $USER`。

以系统服务方式运行前，注意下面几条：

- 服务文件记录的是当前 Node.js 版本对应的 npm 全局安装路径。用 nvm 切换 Node.js 版本并在新版本下重装后，需要重新执行 `clauderc service install`，否则服务仍会运行旧目录下的程序。
- 服务的 PATH 里通常找不到 nvm 装的 claude，所以 `claude_path` 要写绝对路径。
- 服务运行环境里不需要配置 `ANTHROPIC_BASE_URL` 这类变量。新建会话的接口地址、API key 和模型都在 APP 里填写，唤醒已有会话时会沿用它自己记录的启动参数。

</details>

<details>
<summary><b>3. 安装 APP 并配对</b></summary>

把 Releases 里的 APK 装到手机上。然后在任意一台目标机上运行：

```sh
clauderc pair
```

终端会显示二维码和截止时间，用 APP 扫码完成配对。配对码 5 分钟内有效，只能用一次。

配对完成后，可以在目标机上查看或吊销已配对的手机：

```sh
clauderc devices         # 列出已配对的手机
clauderc revoke <id>     # 吊销一台手机，它的连接会立即断开
```

不再使用时，先停掉目标机上的服务，再停掉中转服务器容器。用 Docker Compose 部署的在部署目录里运行 `docker compose down`，用 `docker run` 部署的运行 `docker rm -f clauderc-relay`。

</details>

## 配置

<details>
<summary><b>中转服务器 <code>relay.toml</code></b>（只在不用 Docker 时手写）</summary>

用 Docker 部署时，容器按 `PUBLIC_URL` 和 `TRUSTED_PROXIES` 自动生成这个文件，不用手写。

| 键 | 必填 | 说明 |
|---|---|---|
| `listen` | 否 | 中转服务器本地监听的地址，默认 `127.0.0.1:8787`。对外由反向代理提供 HTTPS |
| `public_url` | 是 | 手机和目标机使用的 `wss://` 地址，会直接写进配对二维码 |
| `enroll_key_file` | 是 | 注册密钥文件，权限必须是 600 或更严 |
| `state_file` | 是 | 状态文件路径，存目标机列表和已配对手机的凭证摘要，权限 600 |
| `trusted_proxies` | 否 | 可信代理的网段列表，如 `["172.30.87.1/32"]`。只有直连来源在这些网段内时，中转服务器才按 `X-Forwarded-For` 识别手机的地址。回环地址始终受信任，反向代理和中转服务器直接运行在同一台机器上时不需要填写 |

</details>

<details>
<summary><b>目标机 <code>agent.toml</code></b>（默认 <code>~/.config/clauderc/agent.toml</code>）</summary>

每个命令都可以用 `--config <路径>` 指定其他配置文件。

| 键 | 必填 | 说明 |
|---|---|---|
| `relay_url` | 是 | 中转服务器地址，只接受 `https://` 或 `wss://` |
| `name` | 否 | 这台目标机在手机上显示的名字，默认是主机名 |
| `claude_path` | 否 | claude 可执行文件，默认按 PATH 查找 `claude`。不能是会补参数的包装脚本 |
| `enroll_key_file` | 二选一 | 注册密钥文件，权限必须是 600 或更严 |
| `claude_dir` | 否 | Claude Code 的数据目录，默认 `~/.claude` |

注册密钥也可以用环境变量 `CLAUDERC_ENROLL_KEY` 提供，设置后优先于 `enroll_key_file`。

目标机程序会在 `agent.toml` 所在目录生成下面这些文件，都不需要手动改：

- `machine-id` 是这台目标机的标识，首次运行时生成。把配置复制到别的目标机时不要带上这个文件，否则后启动的那台会被中转服务器拒绝
- `profiles.json` 记录发现过的启动档位和各档位最近一次的启动参数，权限 600。会话全部移出后分组仍会保留，手机按启动档位新建会话时也从这里读取接口地址和模型
- `forks.json` 记录账户登录会话 Fork 出的新会话分别来自哪条原会话，会话页靠它把新会话挂在原会话下面
- `launch/` 放新建会话用的文件
  - 存放账户登录用的设置副本，以及自定义接口的 API key，权限 600
  - `launch/user-skills/` 里只有一个指向 `~/.claude/skills` 的软链，账户登录的会话靠它用上个人技能
- `agent.pid` 和 `agent.log` 是 `clauderc start` 在后台运行时的进程号和日志
- `agent.lock` 保证同一份配置只运行一个目标机程序，里面写着正在运行的进程号

第一次用账户登录新建会话时，目标机程序会在 `launch/user-skills/` 里自动确认一次 Claude Code 的目录信任提示，之后的会话就能带上个人技能。这是因为账户登录新建的会话不读取 `~/.claude/settings.json`，需要通过这个目录加载个人技能，而 Claude Code 只接受已信任的目录。

如果自动信任失败，这次新建会报错。按提示在目标机上进入 `launch/user-skills/` 运行一次 `claude`，选择「Yes, I trust this folder」，再重新新建会话即可。

目标机程序使用 Claude Code 的登录凭证向 `api.anthropic.com` 查询 5 小时和每周用量。在 macOS 上，凭证从钥匙串里的 `Claude Code-credentials` 读取，其他情况则读取 `~/.claude/.credentials.json`。如果目标机上没有登录官方账号，APP 不会显示用量。

如果会话设置了 `CLAUDE_CODE_TASK_LIST_ID`、属于多代理团队或使用了 `TodoWrite`，APP 不会显示任务清单。

</details>

## 开发

构建、测试和开发规则见 [AGENTS.md](AGENTS.md)。

## 许可证

以 [AGPL-3.0](LICENSE) 许可证发布。
