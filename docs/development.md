# Development

JDK 25 (Amazon Corretto is the pinned toolchain, Gradle downloads it if missing). Always use the Gradle wrapper.

## Build and test

```bash
./gradlew build
```

Compiles, runs all tests and builds `build/libs/dirl.jar` (`./gradlew shadowJar` alone skips the tests). CI runs the
same on every push, with the SSH integration tests. The tests of the placeholder code in `terminal.js` need `node`.

```bash
docker build --tag dirl:test .
DIRL_DOCKER_IMAGE=dirl:test ./gradlew dockerImageTest
```

The [Dockerfile](../Dockerfile) packs the finished JAR, so `build` comes first.
[DockerImageTest.kt](../src/test/kotlin/bayern/kickner/dirl/DockerImageTest.kt) starts the image with the restrictions
of [deploy/docker-compose.yml](../deploy/docker-compose.yml) and goes through a whole first start against the mock
provider and a local sshd. A second test does the first start with the published `ghcr.io/nexus421/dirl:latest`, then
replaces the container by the new image and uses vault, key and host again, like an update. CI runs both after the
build and before every release.

## SSH integration tests

[SshIntegrationTest.kt](../src/test/kotlin/bayern/kickner/dirl/ssh/SshIntegrationTest.kt) starts real OpenSSH
servers as the current user on loopback. It uses `/usr/sbin/sshd` or an unpacked package from `DIRL_SSHD_ROOT` and is
skipped without one. Without root:

```bash
apt-get download openssh-server openssh-sftp-server
```

```bash
for f in openssh-*.deb; do dpkg-deb -x "$f" "$HOME/sshd-root"; done
```

```bash
DIRL_SSHD_ROOT="$HOME/sshd-root" ./gradlew test
```

## Run locally

```bash
./gradlew devRun
```

Dirl on `http://localhost:18080` with a mock OIDC provider on port 18081 and two test users, data in `build/dev`.
`DEV_PASSPHRASE` in [DevServer.kt](../src/test/kotlin/bayern/kickner/dirl/dev/DevServer.kt) suggests a passphrase.

```bash
./gradlew demoRun
```

Dirl on `http://localhost:18090` with demo data: "Sign in" logs in right away, the vault unlocks with a key file, the
hosts are real OpenSSH servers on loopback (a jump host, a slow host, warnings, an offline host, an unconfirmed host
key). Needs an sshd like the integration tests, or an unpacked `openssh-server` in `build/sshd-root`. Every start
begins from scratch in `build/demo`.

Both live in the test sources and never end up in the JAR. Not on shared machines: they listen on loopback only, but
there anyone on the machine is logged in without a password.

## Release

1. Set `version` in `build.gradle.kts`, commit and push.
2. Publish a release on GitHub with the tag `v<version>`.

[release.yml](../.github/workflows/release.yml) checks that tag and version match, runs all tests, attaches `dirl.jar`
and `dirl.jar.sha256` to the release and pushes the image for amd64 and arm64 to `ghcr.io/nexus421/dirl` as
`<version>` and, unless it is a pre-release, `latest`. Should the package show up as private after the first release,
set it to public once in its settings on GitHub.

[rebuild-image.yml](../.github/workflows/rebuild-image.yml) renews the image of the latest release without a new
release: daily (and by hand, `force` rebuilds without a change) it compares the digest of
`amazoncorretto:25-al2023-headless` with the label `org.opencontainers.image.base.digest` of the published image.
On a difference it checks out the tag of the latest release, downloads its `dirl.jar` (checked against the sum),
builds the image on exactly that digest, logs `java -version`, runs `dockerImageTest` and pushes `<version>-r<n>`,
`<version>` and `latest`. GitHub turns schedules off after 60 days without repository activity, watch for its mail
and enable the workflow again.

The actions are pinned to commit hashes. Once a week [Dependabot](../.github/dependabot.yml) opens one pull request
against `develop` with all new versions, hash and version comment. Actions pinned to a hash get no Dependabot alerts,
these pull requests are the only way their fixes arrive. `gradle/actions/setup-gradle` caches through a closed-source component under
the [Gradle Terms of Use](https://gradle.com/legal/terms-of-use/), `cache-provider: basic` would avoid that.

## Updating dependencies

- Every version, transitive ones included, is locked in [gradle.lockfile](../gradle.lockfile).
- The SHA-256 sum of every file Gradle downloads is in
  [gradle/verification-metadata.xml](../gradle/verification-metadata.xml). A missing or different sum stops the build
  with "Dependency verification failed". This also covers Klogger from the own repository, where a version could be
  replaced, unlike on Maven Central.

After changing a version in `build.gradle.kts` (dependency, plugin or the BouncyCastle BOM), one command writes both
files:

```bash
./gradlew --refresh-dependencies --write-verification-metadata sha256 --write-locks dependencies
```

- `--refresh-dependencies` is needed. With a warm cache Gradle leaves out BOM and parent POM files, the build passes
  locally and fails in CI.
- Review the lockfile diff. Worth watching: sshj, Ktor, BouncyCastle, xterm.js. Then run the build and commit both
  files.
- Sums of old versions stay and do no harm. To clear them, delete the `<components>` entries and run the command
  again.

"Dependency verification failed" without a version change:

- A **different** sum: do not regenerate. Compare with the checksum file next to it in the repository (`.sha256`, at
  least `.sha1`) and find out why it changed.
- **No** sum yet (usually a BOM or parent POM a warm cache skipped): run the command above, then compare each new sum
  with the file downloaded directly from Maven Central before committing.
- **Only in the IntelliJ sync:** IntelliJ also loads the sources of the Kotlin that Gradle itself embeds (see
  `./gradlew --version`), and with them POM files the command above never resolves, such as `kotlin-reflect`. Add
  their sums by hand after comparing with Maven Central. Expect this after every Gradle update.

Trusted without a sum (`<trusted-artifacts>`):

- `-sources.jar` and `-javadoc.jar`, only the IDE downloads them. Without this exception the IntelliJ sync fails.
- `gradle-<version>-src.zip`, the sources of Gradle itself, which the IntelliJ sync downloads for the build script.
- `org.gradle:github-dependency-graph-gradle-plugin`, loaded by `setup-gradle` for the dependency graph. A sum would
  break that job on every update of the action.

Pushes to `master` submit the dependency graph to GitHub for Dependabot alerts.

The wrapper checks the downloaded Gradle against `distributionSha256Sum`. A Gradle update needs the checksum from
`https://services.gradle.org/distributions/gradle-<version>-bin.zip.sha256`, run this twice:

```bash
./gradlew wrapper --gradle-version <version> --gradle-distribution-sha256-sum <checksum>
```

After a change of dependencies or of the Shadow config, check the merged SLF4J service file (CI does as well):

```bash
unzip -p build/libs/dirl.jar META-INF/services/org.slf4j.spi.SLF4JServiceProvider
```

It must print `bayern.kickner.klogger.slf4j.KloggerServiceProvider`.

xterm.js 6.0.0 and addon-fit 0.11.0 are vendored from the npm tarballs, checked against the registry's integrity
values, with their SHA-256 sums in [SHA256SUMS](../src/main/resources/static/vendor/xterm/SHA256SUMS).

## Project layout

| Package / file     | Content                                                                         |
|--------------------|---------------------------------------------------------------------------------|
| `Main.kt`          | Arguments, config, logging, wiring, server start                                |
| `UpdateCheck.kt`   | Asks GitHub for the newest release                                              |
| `config`           | Config model and strict loader                                                  |
| `crypto`           | Argon2id key derivation, AES-GCM with a random nonce per encryption             |
| `vault`            | Vault model, crash-safe store, setup, unlock, lockout, passphrase change, backup |
| `audit`            | Append-only audit log                                                           |
| `auth`             | OIDC client, ID token checks, sessions, access control                          |
| `ssh`              | Keys, jump host routes, connection manager, metrics                             |
| `web`              | Guards, layout, error pages, the routes of every page, terminal, presence, SFTP |
| `resources/static` | `app.css`, `app.js`, `terminal.js`, manifest, logo and icons, vendored xterm.js |
| test `dev`         | Mock OIDC provider, `devRun` and `demoRun`                                      |

The logo exists twice: `favicon.svg` is still (browser tab, app bar), `logo.svg` lights up once when the page loads
(login, unlock, setup, README). A change to the drawing goes into both and into the PNG files under `icons`, which are
rendered from `favicon.svg`. `app-180.png` and `app-maskable-512.png` fill the whole square with a smaller drawing,
because the phone cuts the corners.

Conventions follow [DemoAiProject](https://github.com/nexus421/DemoAiProject). Deliberate deviations: Shadow instead
of the Ktor plugin, Klogger's SLF4J provider instead of `slf4j-simple`, server-rendered kotlinx.html instead of
Compose, because xterm.js lives in the DOM.

## Endpoints

Everything except `/login`, `/auth/start`, `/auth/callback`, `/healthz` and `/static/*` needs a session of an allowed
user. While the vault is sealed only `/unlock`, `/setup`, `/setup/restore` and `/logout` work.

| Method | Path                                                         | Purpose                                         |
|--------|--------------------------------------------------------------|-------------------------------------------------|
| GET    | `/healthz`                                                   | Liveness, returns `ok`                          |
| GET    | `/login`, `/auth/start`, `/auth/callback`                    | Login                                           |
| POST   | `/logout`                                                    | End the session                                 |
| GET    | `/unlock`                                                    | Setup or unlock form                            |
| POST   | `/setup`, `/setup/restore`, `/unlock`                        | Create, restore or unlock the vault             |
| GET    | `/`                                                          | Host overview, `?tag=` filters                  |
| GET    | `/hosts/new`, `/hosts/{id}`, `/hosts/{id}/edit`, `/hosts/arrange` | Host pages, order of the overview          |
| POST   | `/hosts`, `/hosts/{id}`, `/hosts/arrange`                    | Add, save, save the order                       |
| POST   | `/hosts/{id}/delete`, `/connect`, `/pin`, `/forget-key`, `/pinned` | Host actions                              |
| GET    | `/hosts/{id}/terminal`                                       | Terminal page                                   |
| WS     | `/ws/terminal/{id}?cols=&rows=`                              | Terminal stream                                 |
| WS     | `/ws/presence`                                               | Open while a Dirl page is open, no data         |
| GET    | `/hosts/{id}/files?path=`, `/files/download`, `/files/rename` | File manager                                   |
| POST   | `/hosts/{id}/files/upload`, `/mkdir`, `/delete`, `/rename`   | File operations                                 |
| GET    | `/keys`, `/keys/{id}/export`                                 | Keys                                            |
| POST   | `/keys/generate`, `/keys/import`, `/keys/{id}/rename`, `/keys/{id}/export`, `/keys/{id}/delete` | Key actions  |
| GET    | `/snippets`, `/snippets/{id}/edit`, `/snippets/export`, `/snippets/tmux` | Snippets, export, tmux preview  |
| POST   | `/snippets`, `/snippets/{id}`, `/snippets/{id}/delete`, `/snippets/import`, `/snippets/import/apply` | Snippet actions |
| GET    | `/audit?q=`                                                  | Audit log                                       |
| GET    | `/settings`, `/settings/backup`                              | Settings, encrypted vault download              |
| POST   | `/settings/users/allow`, `/settings/users/revoke`, `/settings/requests/dismiss`, `/settings/sessions/revoke`, `/settings/ssh`, `/settings/updates`, `/settings/terminal`, `/settings/passphrase`, `/vault/seal` | Settings actions |

The terminal WebSocket carries terminal bytes as binary frames, text frames are JSON control messages:
`{"type":"resize","cols":120,"rows":40}` from the browser, `{"type":"error","message":"..."}` from the server.

## Verification status

Verified:

- 271 tests, 36 of them against real sshd. They cover every route against the guards, the vault and its key file, a
  vault written by 1.2.0, the encryption and key derivation on their own, session lifetimes, OIDC including a flood of
  logins, a slow provider and a provider session used again despite `forceReauth`, access control including revokes
  during a request, the key export and the host key pin through their routes, passphrase change, backup and sealing
  from the settings, uploads (broken transfers, planted temporary files, kept modes), a hostile SFTP server, the
  `authorized_keys` lines and the command that installs them in real shells, `from=` lists against OpenSSH, snippets
  and their import, metrics, the update check and the log format.
- Every page in a browser at desktop and phone width, light and dark.
- `authorized_keys` lines and the `Match` block against OpenSSH 9.2 and 10.2.
- The fat JAR negotiates `mlkem768x25519-sha256` with OpenSSH 10.2 on Java 21 and 25, ML-KEM from BouncyCastle. The
  integration tests check it for a direct host and through a jump host (with an OpenSSH older than 9.9 they expect
  the curve25519 fallback).
- Resetting a host behind a jump host while it streams output keeps the jump host and the other hosts behind it
  connected and leaves no sshj threads behind, in the integration test and in the demo with `top` running.
- The whole suite on Java 21 (Debian 13's default) as well as on Java 25 (the Docker image).
- Login against real Pocket ID and Kodic instances, with Kodic in production and `forceReauth` on.
- In production in an Incus LXC behind Zoraxy, with `DynamicUser=yes`: idle terminals stay usable, the sandboxing
  works, `memory.swap.max` is `0`.
- The fat JAR with `-Xmx256m` through a whole session against the mock provider and two OpenSSH servers.
- The systemd unit in a fresh unprivileged Incus container without nesting, in key file mode: config and key file
  copied to `/run/dirl` and readable only by Dirl's dynamic user, unlock with the key file at start and after
  `kill -9`, `/run/dirl` gone after stop, `memory.swap.max` is `0` with swap on the host. `LoadCredential` fails in
  the same container.
- The round trip right after connecting against real servers.
- Argon2id with 64 MiB and 3 passes takes 100 to 200 ms on a fast desktop. The concept aims for 0.5 to 1 s, raise
  `iterations` in [crypto/Argon2Kdf.kt](../src/main/kotlin/bayern/kickner/dirl/crypto/Argon2Kdf.kt) on fast targets.

Still open:

- LXCFS values in `/proc/meminfo` of a monitored Incus container.
- The Docker image only in CI, not yet on a real host with a real provider.

[Back to the README](../README.md)
