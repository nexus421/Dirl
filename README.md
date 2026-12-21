<p align="center">
  <img src="src/main/resources/static/favicon.svg" width="96" alt="Dirl logo">
</p>

<h1 align="center">Dirl</h1>

<p align="center">
  <b>A lean, self-hosted web SSH client.</b><br>
  Terminal, SFTP, jump hosts and server status in your browser. One JAR, login through OpenID Connect, an encrypted
  vault for hosts and keys, managed entirely in the UI.
</p>

<p align="center">
  <a href="https://github.com/nexus421/Dirl/actions/workflows/build.yml"><img src="https://github.com/nexus421/Dirl/actions/workflows/build.yml/badge.svg" alt="Build"></a>
  <a href="https://github.com/nexus421/Dirl/releases/latest"><img src="https://img.shields.io/github/v/release/nexus421/Dirl?label=release" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Kotlin-2.5-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin 2.5">
  <img src="https://img.shields.io/badge/Java-21%2B-ED8B00?logo=openjdk&logoColor=white" alt="Java 21 or newer">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue" alt="License MIT"></a>
</p>

<p align="center">
  <img src="docs/images/overview.png" width="900" alt="Host overview: hosts with status, CPU, RAM and disk bars, tags and Terminal and Files buttons">
  <br>
  <a href="docs/screenshots.md">More screenshots</a>
</p>

## Features

- Browser terminal (xterm.js) with resize and snippets: folders, variables like `{{Container}}` asked for before
  sending, import and export as JSON
- Actions mode for phones: snippets, Enter and Cancel instead of the keyboard, tmux snippets for long jobs
- Installable as an app, without a service worker or any cache
- SFTP file manager with upload, rename and download
- Up to two jump hosts, with restricted `authorized_keys` lines generated for every host
- Host key pinning (trust on first use), hard block on changes
- Status per host: reachability, SSH round trip, CPU, RAM, swap, disks, load, uptime, failed services, reboot
  needed, zram, system, each host chooses what its overview row shows
- Hosts pinned to the top and in your own order
- A note in the footer when a newer release is out, can be turned off
- SSH connections only while Dirl is open in a browser, nothing runs in the background
- Encrypted vault (AES-256-GCM, Argon2id), audit log, OIDC login with PKCE
- Users, sessions, keys and settings managed in the browser

## Scope

Dirl is feature complete for what it is meant to do and follows KISS. It should stay simple, in the code and in
daily use: as little configuration as possible, as much as needed. Every feature brings new settings, new pages and
new things that can break. So new features are not ruled out, but most requests will be declined, good ideas
included. Dirl is maintained: security fixes, bug fixes and dependency updates keep coming.

Dirl will not get:

- Roles, sharing or separate accounts per user
- RDP, VNC, port tunnels or Docker management
- Automations, alerts or metric history
- Plugins or an extension API
- AI features
- Desktop or mobile apps (the web app can be installed)
- A file editor in the browser, use `nano` or `vim` in the terminal
- Logins other than OpenID Connect, passkeys and TOTP belong to your identity provider

If you need these, a larger tool like Termix is a better fit. Bug reports are always welcome. Report
security issues privately, see [SECURITY.md](SECURITY.md).
Please open an issue before you send a pull request for a new feature.

## Quick start

Needs Java 21. Take `dirl.jar` from the [latest release](https://github.com/nexus421/Dirl/releases/latest) or build it with
`./gradlew build` (JDK 25). Register Dirl as a client at your OIDC provider with the callback URL
`<publicUrl>/auth/callback`, write a [minimal config](docs/configuration.md#minimal-config), then:

```bash
java -jar dirl.jar config=config.json
```

Open `publicUrl`, sign in and create the vault passphrase. The first user becomes the first allowed user, so do this
right away or limit it with `oidc.allowedSubjects`. Then generate a key, add a host, put the shown `authorized_keys`
line on the server and confirm its host key.

As a service with systemd or Docker see [Deployment](docs/deployment.md). Without an identity provider, to try it:

```bash
./gradlew devRun
```

## Documentation

- [Screenshots](docs/screenshots.md): terminal, actions mode, snippet variables, host details
- [Usage](docs/usage.md): the pages, snippets, tmux
- [Configuration](docs/configuration.md): config file, OIDC provider, unlock modes
- [Deployment](docs/deployment.md): systemd, Docker, reverse proxy, backups
- [Security](docs/security.md): what Dirl protects and what you should do
- [Development](docs/development.md): build, tests, release, endpoints
- [Concept](docs/termix-eigenbau-konzept.md) (German, historical): the original plan and its reasoning

## Why Dirl

Dirl does one thing: SSH access to your servers from the browser, for one person or a small team. It is reduced to
what that needs and aims to be simple, stable, secure and reliable. A feature has to earn its place, because every
feature is one more thing to configure and maintain. The name is Bavarian for door.

It replaced Termix, which grew too fast for my taste. Many features, many small bugs, a lot to trust.
Dirl follows KISS instead.

Dirl is written with AI. Code, tests and documentation were created with Claude by Anthropic, directed, tested and
reviewed by me.

## License

[MIT](LICENSE), Copyright (c) 2026 Marvin Kickner. The vendored xterm.js under
`src/main/resources/static/vendor/xterm` keeps its own MIT license.
