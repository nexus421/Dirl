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
