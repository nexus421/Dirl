# Review Decisions

Record of decisions made while working through reviews and analyses.
Check here before raising a point again.

## 2026-12-21: Website names a fixed upload issue as a deliberate rejection
- Source: "Correction list: toolbox repos and website" (claude.ai doc, 2026-12-20), section "Website kickner.bayern"
- Location: kickner.bayern/ssh-dirl and /ssh-dirl-en, paragraph with the SFTP upload example
- Decision: implemented (website text, nothing in this repo)
- Reason: the fixed temporary name without O_EXCL was fixed in d8b0368 (since 1.1.0). The example now is the
  followed symlink as upload target, still accepted in docs/security.md, plus one sentence that the rest was fixed.

## 2026-12-21: Private vulnerability reporting off in four repos
- Source: "Correction list: toolbox repos and website", D13
- Location: GitHub settings of Kovexy, Argos, KNot, Noggerl, SECURITY.md of KNot and Noggerl
- Decision: implemented
- Reason: Kovexy and Argos linked "Report a vulnerability" while the setting was off. Enabled in all six repos,
  KNot and Noggerl got the same SECURITY.md. Noggerl's has no link to docs/security.md, it does not exist yet.

## 2026-12-21: Exit code for a port that cannot be bound
- Source: "Correction list: toolbox repos and website", D8 and D9
- Location: Kovexy Main.kt, docs/configuration.md, docs/deployment.md, deploy/kovexy.service. Dirl Main.kt:94
- Decision: implemented in Kovexy and Dirl
- Reason: Kodic, Argos, Noggerl and KNot end with 1 when the port is taken, Kovexy and Dirl now too. Units and
  Docker work unchanged, no migration. Kovexy restarts on every end anyway. Dirl's unit now tries a taken port
  again, systemd gives up after 5 starts in 10 seconds (one start takes about 0.7 s). Accepted: on a host where
  one start takes over 2 s the limit never hits, and in key file mode every start adds an unlock to the audit
  log. Adding 64 to Dirl's RestartPreventExitStatus is not needed, Dirl never ends with 64.

## 2026-12-21: Config handover in the systemd unit
- Source: "Correction list: toolbox repos and website", D10
- Location: deploy/dirl.service
- Decision: rejected
- Reason: StandardInput=file: hands over one file, Dirl needs two in key file mode (config and kek). Copying both
  into /run/dirl (54b9720) also works in an unprivileged container. The family rule: StandardInput=file: for one
  file, the /run copy for two, Kovexy keeps its config in /var/lib/kovexy because the UI writes it.

## 2026-12-21: Kodic as tested provider
- Source: "Correction list: toolbox repos and website", D18 and section "Website kickner.bayern"
- Location: docs/configuration.md, docs/security.md, docs/development.md, Kovexy docs/deployment.md, website
- Decision: implemented
- Reason: Dirl and Kovexy named only Pocket ID, which is switched off at home. Both run against Kodic in production,
  Dirl with forceReauth on. Pocket ID stays named, it was tested.

## 2026-12-21: Concept reads like the current state
- Source: "Correction list: toolbox repos and website", fixes for Dirl
- Location: docs/termix-eigenbau-konzept.md, README.md
- Decision: implemented
- Reason: the concept still said "noch nichts gebaut", used termix paths and said sshj has no ML-KEM, against
  docs/security.md. Marked as historical at the top and in the README link, the content stays as planned.

## 2026-12-21: One wording for Docker
- Source: "Correction list: toolbox repos and website", D3
- Location: docs/deployment.md, Kovexy docs/deployment.md and README.md
- Decision: implemented
- Reason: Dirl put Docker next to systemd as equal, Kovexy argued against images. Now both say the fat JAR is the
  recommended way, Dirl's image is an offer for Docker hosts, Kovexy has none yet and asks for an issue.

## 2026-12-21: Name and predecessor in the README
- Source: "Correction list: toolbox repos and website", D6, D7, D18
- Location: README.md "Why Dirl"
- Decision: implemented in part, the toolbox line is deferred
- Reason: the README now explains the name and says that Dirl replaced Termix. The "Part of the toolbox" line with
  the article link waits for the family name and the published article.

## 2026-12-21: Same default port in Dirl, KNot and Noggerl
- Source: "Correction list: toolbox repos and website", D12
- Location: AppConfig.kt port 8080 in Dirl, KNot listenPort, Noggerl, Argos config.example.json webhook
- Decision: rejected
- Reason: every service runs in its own container, so the ports do not collide. Moving KNot would break
  installations without listenPort, Dirl's config is stable since 1.0. Every example config sets the port.

## 2026-12-21: Minimum docs set across the repos
- Source: "Correction list: toolbox repos and website", D14
- Location: docs/ of all six repos
- Decision: implemented as a rule, no file changed
- Reason: the minimum is README, SECURITY.md, docs/configuration.md, deployment.md, security.md, development.md.
  decisions.md stays optional, Dirl gets none (its decisions are in the historical concept, docs/security.md and
  this log). Concepts stay where they are, Kovexy's outside the public repo on purpose.

## 2026-12-21: Copyright holder in KNot
- Source: "Correction list: toolbox repos and website", D2
- Location: KNot LICENSE and README.md
- Decision: implemented
- Reason: KNot named the GitHub account nexus421, every other repo names Marvin Kickner.

## 2026-12-21: One license for the family
- Source: "Correction list: toolbox repos and website", D1
- Location: LICENSE of all six repos
- Decision: rejected
- Reason: MIT for Dirl, Argos, KNot and Noggerl, Apache 2.0 with NOTICE for Kovexy and Kodic (reason in Kodic
  docs/decisions.md). Both Apache READMEs already explain it, relicensing brings little.

## 2026-12-21: AI disclosure worded differently per repo
- Source: "Correction list: toolbox repos and website", D4
- Location: README.md of Kovexy, KNot, Noggerl
- Decision: rejected
- Reason: every sentence is true for its repo, the differences are wording only. "reviewed" is added to Kovexy and
  Noggerl once the review is done.

## 2026-12-21: Supply chain standard across the repos
- Source: "Correction list: toolbox repos and website", D16
- Location: .github/dependabot.yml and workflows of all six repos
- Decision: implemented for Kodic, deferred for the rest
- Reason: Kodic pinned its actions to hashes without Dependabot, so they never got updates. It now has the same
  weekly pull request as Dirl and Argos. Dirl and Kodic matter most. Dependabot for Kovexy and Noggerl, hash pinning
  for KNot and verification-metadata.xml outside Dirl and Kovexy wait.

## 2026-12-21: Toolchain across the repos
- Source: "Correction list: toolbox repos and website", D17
- Location: build.gradle.kts of Kovexy and KNot, README badges of KNot and Noggerl
- Decision: deferred
- Reason: Dirl and Kodic already use Kotlin 2.5.0 and Shadow and state Java in badge and quick start. Kotlin 2.5.0
  for Kovexy and KNot, Shadow for KNot and badges for KNot and Noggerl wait.

## 2026-12-21: Kodic called itself a proof of concept
- Source: "Correction list: toolbox repos and website", D5 and fixes for Kodic
- Location: Kodic README.md
- Decision: implemented
- Reason: Kodic runs in production. The warning became a note: in production, 1.0 after the test phase, breaking
  changes announced until then.

## 2026-12-21: Kodic concept header still said draft
- Source: "Correction list: toolbox repos and website", fixes for Kodic
- Location: Kodic docs/konzept.md lines 5 and 7
- Decision: implemented
- Reason: the concept is kept up to date with the code, only its header said "Entwurf" and "Proof of Concept".
  Now "umgesetzt (0.7.0), wird mit dem Code gepflegt" and "läuft produktiv".

## 2026-12-21: Pocket ID v3 features in Kodic's concept and README
- Source: "Correction list: toolbox repos and website", fixes for Kodic
- Location: Kodic docs/konzept.md line 11, README.md "Background"
- Decision: implemented
- Reason: the concept named LDAP and custom claims as new in Pocket ID 3.0. LDAP came with 0.25.0, custom claims
  existed at least since 0.29.0 (Pocket ID changelog). 3.0 brought the MCP server, Terraform, HA and theming.
  Both texts now keep the two apart.

## 2026-12-21: Kodic command line tools were never tried
- Source: "Correction list: toolbox repos and website", fixes for Kodic
- Location: Kodic docs/deployment.md "Command line tools"
- Decision: implemented
- Reason: the systemd-run call for recover and rotate-key ran next to the running service. systemd does not
  document two units under the same dynamic user at once, and StateDirectory= can change the owner of the data. The
  call now runs while Kodic is stopped. Tested on the production server: check, recover, passkey added through the
  link, sign-in to Dirl afterwards. rotate-key was not run, it would replace the signing key.

## 2026-12-21: Kovexy status, Zoraxy and internal notes
- Source: "Correction list: toolbox repos and website", D5, D6 and fixes for Kovexy
- Location: Kovexy README.md, docs/story.md, docs/superpowers/
- Decision: implemented
- Reason: the README said "proof of concept" and "Not yet run in real operation", Kovexy runs on a test server.
  story.md never said that Kovexy is meant to replace Zoraxy at home, now it does and calls Zoraxy the benchmark.
  docs/superpowers held agent plans and specs with stale status lines, linked from nowhere, removed (history keeps
  them).

## 2026-12-21: KNot brought to the family standard
- Source: "Correction list: toolbox repos and website", D2, D6, D10, D11, D15, D17, D18, D19 and fixes for KNot
- Location: KNot build, src, knot.service, README.md, docs/, CLAUDE.md, .idea/
- Decision: implemented, KNot 1.2.0
- Reason: Kotlin 2.5.0, Ktor 3.6.3, Gradle 9.9.4, KotNexLib replaced by an own ResultOf2. config=- reads the config
  from standard input, the unit runs with DynamicUser and StandardInput=file: like Argos, the old setup with
  /home/knot and run.sh keeps working and docs/deployment.md describes the move. /healthz added, /health stays as
  alias. README with Scope, Kovexy as proxy example, the gap KNot fills in "Why KNot", IDE files no longer
  tracked, CLAUDE.md added. Verified end to end against an SMTP server with STARTTLS and AUTH: 1.1.2 and 1.2.0 send
  the same mails, from a config file and with config=-. Still open: the Ktor plugin instead of Shadow (D17).

## 2026-12-22: Argos CLAUDE.md in English and what Argos replaced
- Source: "Correction list: toolbox repos and website", D6, D15 and fixes for Argos
- Location: Argos CLAUDE.md, README.md "Why Argos"
- Decision: implemented
- Reason: CLAUDE.md was the only German one of the family, translated without changing the content. The README now
  says that Argos replaced Kuvasz and why.

## 2026-12-22: Noggerl brought to the family standard
- Source: "Correction list: toolbox repos and website", D6, D7, D11, D14, D19 and fixes for Noggerl
- Location: Noggerl README.md, SECURITY.md, docs/security.md, docs/deployment.md
- Decision: implemented
- Reason: docs/security.md added, every statement that can be tried was checked against the released 0.1.1. README
  with the shared Scope section and "Why Noggerl" (replaced Mealie, named after a dish). The memory figure of 130 MB
  was too low: measured with -Xmx384m about 150 MB after the start and 388 MB after four photos, now "plan 512 MB".
  The install block downloads JAR, unit and example config and checks the SHA-256 sum like Argos and KNot.

## 2026-12-22: The authorized_keys command could lose other keys
- Source: private review of 2026-12-22, point B1
- Location: src/main/kotlin/bayern/kickner/dirl/ssh/SshKeys.kt (authorizedKeysCommand)
- Decision: implemented
- Reason: GNU grep took a file with a comment that is no valid UTF-8 as binary and dropped that line, and the `;` after
  grep went on when the file could not be read or written, so mv replaced it by Dirl's line alone. Now awk filters and
  every step needs the one before. Accepted: a symbolic link is still replaced by a normal file with the same keys, and
  its target gets nothing. Writing through it would give up the rename that never leaves half a file.

## 2026-12-22: Upgrade header kept a held back form from the second check
- Source: private review of 2026-12-22, point B2
- Location: src/main/kotlin/bayern/kickner/dirl/web/Security.kt (installGuards)
- Decision: implemented
- Reason: the check after the body was skipped for every request with `Upgrade: websocket`, a POST can carry it too.
  Somebody just removed could finish one form held back before. The method decides now, WebSockets are always a GET.

## 2026-12-22: Timeout while logging in counts as a rejected login
- Source: private review of 2026-12-22, point B3
- Location: src/main/kotlin/bayern/kickner/dirl/ssh/ConnectionManager.kt (UserAuthException)
- Decision: rejected
- Reason: sshj reports a timeout or a lost connection during the login as UserAuthException too, so three of them in a
  row stop the host with "Login rejected 3 times". Rare, and "Connect now" starts it again.

## 2026-12-22: "Connect now" leaves the other hosts of a jump chain in their backoff
- Source: private review of 2026-12-22, point B4
- Location: src/main/kotlin/bayern/kickner/dirl/web/HostRoutes.kt (/hosts/{id}/connect)
- Decision: rejected
- Reason: only the clicked host is reset. After a failed jump host, click "Connect now" there and then on the host
  behind it, or wait for the backoff of at most 15 minutes.

## 2026-12-22: Docs and KDoc that disagreed with the code
- Source: private review of 2026-12-22, doc corrections for Dirl
- Location: docs/development.md, docs/security.md, docs/usage.md, crypto/Argon2Kdf.kt (KDoc)
- Decision: implemented
- Reason: keys can be imported as RSA and ECDSA too, the AES-GCM nonce is random, KotNexLib is gone, and the question
  before a paste only knows ASCII control characters (not U+0080 to U+009F or U+202E). Texts only, no behavior change.
