# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project state

Dirl, a self-hosted web SSH client (Kotlin, Ktor CIO, sshj, xterm.js) that replaces Termix. Everything is managed in
the browser, the config file only holds what is needed before login. The German concept
[docs/termix-eigenbau-konzept.md](docs/termix-eigenbau-konzept.md) is the source of the design decisions.
[README.md](README.md) is the short project page (screenshots, features, quick start), the details live in
[docs/](docs): usage, configuration, deployment, security and development (tests, dependencies, project layout,
endpoints, verification status). Read the concept and [docs/security.md](docs/security.md) before changing
security-relevant code (vault, auth, access control, web guards, host key handling).

## Commands

Use the Gradle wrapper.

```bash
./gradlew build shadowJar
```

```bash
./gradlew devRun
```

`devRun` starts Dirl on `http://localhost:18080` with the mock OIDC provider from the test sources (port 18081),
data in `build/dev`. `demoRun` starts it on port 18090 with demo hosts on local sshd instances, see
docs/development.md. The local `.claude/launch.json` (ignored by git) has them as `dirl-dev` and `dirl-demo` for the
browser preview.

```bash
DIRL_SSHD_ROOT=/path/to/unpacked/openssh-server ./gradlew test
```

The SSH integration tests need an `sshd` binary (system `/usr/sbin/sshd` or `DIRL_SSHD_ROOT`) and are skipped without
one, see docs/development.md. JUnit silently skips test methods that do not return `Unit`, so write
`fun x(): Unit = runBlocking { ... }` and `fun x(): Unit = testApplication { ... }`.

Dependencies are locked (`gradle.lockfile`) and verified by SHA-256 (`gradle/verification-metadata.xml`). After a
version change run `./gradlew --refresh-dependencies --write-verification-metadata sha256 --write-locks dependencies`
(without the refresh a warm cache leaves out BOM files and CI fails). A verification failure without a version
change: a different sum is never regenerated, a missing one is checked against Maven Central first, see
docs/development.md "Updating dependencies".

`./gradlew dockerImageTest` with `DIRL_DOCKER_IMAGE` tests the Docker image (`Dockerfile`, `deploy/docker-compose.yml`),
it needs docker and runs in CI, see docs/development.md.

The fat JAR is `build/libs/dirl.jar`. After changing dependencies or the Shadow config, check that
`unzip -p build/libs/dirl.jar META-INF/services/org.slf4j.spi.SLF4JServiceProvider` prints
`bayern.kickner.klogger.slf4j.KloggerServiceProvider`.

## Toolchain

- Kotlin 2.5.0, Gradle 9.9.4, Shadow 9.6.1. Toolchain Amazon Corretto 25, bytecode and API level 21
  (`-Xjdk-release=21`) because the target runs Debian 13's OpenJDK 21.
- Klogger 0.5.0 (with SLF4J provider) from `https://maven.kickner.bayern/releases`.
- BouncyCastle is pinned to 1.87 through its BOM. Dirl uses it directly (Argon2, Ed25519), sshj only as optional
  feature (ML-KEM).
- `BuildConfig` (`VERSION`, `BUILD_TIME`) is generated into `build/` on every build, never commit it.
- xterm.js and addon-fit are vendored under `src/main/resources/static/vendor/xterm` with `SHA256SUMS`. Update them
  from the npm tarballs and verify the registry integrity value.

## Scope

Dirl follows KISS, see the README section "Scope" with its list of non-goals. Keep it simple in the code and in use:
as little configuration as possible, as much as needed. Prefer a fixed, sensible default over a new setting, because
every setting is one more thing users have to understand. Add features, options or settings only when the user asks
for them explicitly, and check the non-goals first.

## Architecture

`Main.kt` wires everything into one `web.Dirl` object that all routes receive (`createDirl` takes a `clock` for
tests). Packages: `config`, `crypto`, `vault`, `audit`, `auth`, `ssh`, `web`, see docs/development.md "Project layout".

Security invariants, keep them when adding code:

- New routes are protected by default. `web/Security.kt` (`installGuards`) requires a session of an allowed user for
  everything outside `/login`, `/auth/start`, `/auth/callback`, `/healthz` (matched exactly) and `/static/`, an
  unlocked vault for everything outside `/unlock`, `/setup`, `/setup/restore`, `/logout`, and a matching `Origin` for
  every non-GET request and every WebSocket upgrade. Keep `Referrer-Policy: same-origin`, `no-referrer` makes browsers send `Origin: null` on form posts.
- Never `unsafe {}` or raw HTML in kotlinx.html, never `innerHTML` in JavaScript, no inline scripts (CSP). Success
  messages after a redirect go through the fixed `?done=` keys in `web/Layout.kt`, never through text in the URL.
- Encryption goes through `crypto.Aead`, `seal` creates a new random nonce for every encryption. The vault format is
  fixed since 1.0.0, `VaultFixtureTest` opens a vault written by 1.2.0 and must stay green.
- Never log terminal data, passphrases, keys or tokens. Audit actions go through `AuditLog.record`.
- Host keys are pinned per host ID and a mismatch is never accepted automatically.
- Connection attempts go through `ConnectionManager.connection`, which enforces backoff and the stop after three
  authentication failures.
- Users, hosts, keys, snippets and settings live in the vault (`VaultContent`), not in the config file. Anything new
  that users configure belongs there and gets a UI.

## Code style

Same conventions as [DemoAiProject](https://github.com/nexus421/DemoAiProject): `.not()` instead of `!`, small `if`s
without braces, `runCatching` by default, expected outcomes as `ResultOf2` and sealed types instead of exceptions,
injectable `clock`, `staticLog` with `private const val TAG` in top-level code and receiver helpers in classes,
timestamps through `timestampFormat` in `Common.kt`, KDoc on every public declaration. No em dashes, no en dashes and
no semicolons in prose (README, KDoc, comments, UI strings). Code, KDoc, comments and README are English, the concept
stays German.

UI: page building blocks (`page`, `pageHeader`, `card`, `postButton`, `copyBlock`, form fields) are in
`web/Layout.kt`, styles in `static/app.css` (light and dark through CSS variables, tables stack on phones). Check new
pages in the browser at desktop and phone width. Every page has a faint static glow in blue, cyan and violet, motion
(the login scan, the logo lighting up, stars, light edges) only on the pages before the work and always off with
`prefers-reduced-motion`. Green, yellow and red are kept for status.

Deliberate deviations from DemoAiProject, decided in the concept: Shadow instead of the Ktor Gradle plugin for the
fat JAR, Klogger's SLF4J provider instead of `slf4j-simple`, server-rendered kotlinx.html instead of Compose.

Keep the README short: no implementation details there, they belong into docs/. Update docs/ and KDoc in the same
change as the code. Screenshots in docs/images come from the demo instance (`./gradlew demoRun`) at 1280x800, scale 2,
dark.
