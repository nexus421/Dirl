# Deployment

The recommended way is the fat JAR as a systemd service. The Docker image is an offer for hosts that run everything
in Docker. Both run behind a reverse proxy that does TLS.

## Install with systemd

A server needs no clone. `master` is always the latest release, so this gets `dirl.jar` with its SHA-256 sum, the
unit and the example config of the same version:

```bash
cd "$(mktemp -d)"
curl -fL --remote-name-all https://github.com/nexus421/Dirl/releases/latest/download/dirl.jar{,.sha256} \
  https://raw.githubusercontent.com/nexus421/Dirl/master/{deploy/dirl.service,config.example.json}
sha256sum -c dirl.jar.sha256
```

For a fixed version replace `latest/download` with `download/v1.3.0` and `master` with `v1.3.0`. Or build the JAR
with `./gradlew build` (`build/libs/dirl.jar`). Then install, set `publicUrl` and `oidc` in the config and start:

```bash
sudo install -Dm 0644 dirl.jar /opt/dirl/dirl.jar
sudo install -Dm 0600 config.example.json /etc/dirl/config.json
sudoedit /etc/dirl/config.json
sudo install -Dm 0644 dirl.service /etc/systemd/system/dirl.service
sudo systemctl daemon-reload
sudo systemctl enable --now dirl
```

Open `publicUrl` right away and create the vault, see [Quick start](../README.md#quick-start). To update, replace
`/opt/dirl/dirl.jar` and run `sudo systemctl restart dirl`.

## Docker

In an empty directory get the compose file and the example config:

```bash
curl -fL --remote-name-all https://raw.githubusercontent.com/nexus421/Dirl/master/{deploy/docker-compose.yml,config.example.json}
mv config.example.json config.json
```

In `config.json` set `publicUrl`, `oidc` and `"host": "0.0.0.0"` and leave `dataDir` at its default. The compose file
publishes the port only on `127.0.0.1` of the host. Then:

```bash
sudo install -d -o 10001 -g 10001 -m 0700 data
sudo chown 10001:10001 config.json
sudo chmod 0400 config.json
docker compose up -d
```

Open `publicUrl` and create the vault. Update with `docker compose pull` and `docker compose up -d`.

## Reverse proxy

Proxy `publicUrl` to Dirl with WebSocket support: to `port` from the config under systemd, to `127.0.0.1:8080` with
Docker. A proxy in a container joins Dirl's Docker network instead. Keep the plain HTTP hop from the proxy to Dirl on
one machine, see [Network between the proxy and Dirl](#network-between-the-proxy-and-dirl).

## Optional hardening

- Keep the keys out of swap in an Incus container: `incus config set <container> limits.memory 512MiB` and
  `incus config set <container> limits.memory.swap false`. The systemd unit and the compose file do this already,
  see [The systemd unit](#the-systemd-unit).
- Let only the proxy reach Dirl: listen on the address the proxy uses, allow the port only from it, see
  [Network between the proxy and Dirl](#network-between-the-proxy-and-dirl).
- Key file mode for unattended restarts: [Unlocking](configuration.md#unlocking). With systemd enable the
  second `ExecStartPre` line of the unit, with Docker give the key to UID 10001 with `0400` and enable the `kek` line of
  the compose file.
- Without the unit, for example a plain `java -jar`: start Dirl with `umask 077`. Otherwise data directory and log
  follow the shell's umask and other users on the machine can read the log (host and user names, no secrets).
- No connection to GitHub: turn the update check off under Settings, see [Update check](security.md#update-check).

## Backup and starting over

- Backup: the encrypted download under Settings, or `tar czf dirl-$(date +%F).tgz -C /var/lib/dirl .` (with Docker the
  `data` directory). Both are useless without the passphrase, and in key file mode without the key file. Either of the
  two opens them. Keep the key file out of that backup.
- Starting over, after a forgotten passphrase or a restored file that does not belong to its passphrase: stop Dirl and
  delete `vault.json`, `vault.json.*` and `access.json` in the data directory. The next login creates a new vault, the
  old data is lost.

## Details

### The systemd unit

[deploy/dirl.service](../deploy/dirl.service) runs Dirl with `-Xmx256m`, no core dumps, no swap and sandboxing.

- `DynamicUser=yes`: a user that only exists while Dirl runs. Its data directory `/var/lib/dirl` (`0700`) is created
  by systemd and lives in `/var/lib/private/dirl`, which no other user can enter.
- `RuntimeDirectory` and `ExecStartPre`: the config stays root's file. Before every start root copies it to
  `/run/dirl/config.json` (tmpfs, `0400`, owned by Dirl's user), systemd deletes `/run/dirl` when Dirl stops. The key
  file can go the same way. `LoadCredential` would do the same, but fails in an unprivileged container without
  nesting.
- `MemorySwapMax=0`: the decrypted keys never reach the disk. Out of memory the kernel ends Dirl instead, it restarts
  sealed in passphrase mode.
- An install with an earlier unit (`LoadCredential`, or a `dirl` user created by hand) keeps working. To switch,
  install the new unit, in key file mode set `"keyFile": "/run/dirl/kek"`, and run `systemctl daemon-reload` and
  `systemctl restart dirl`.
- The unit runs in an unprivileged Incus container without nesting. If a sandboxing option fails there with
  `status=226/NAMESPACE`, drop the option the journal names.
- About 0.3 MiB heap per connected host, so 256 MiB are enough for a few hundred hosts.

### The Docker image

- `ghcr.io/nexus421/dirl` for amd64 and arm64, tagged with the version and `latest`. Same `dirl.jar` on Corretto 25,
  UID 10001, config `/etc/dirl/config.json`, data `/var/lib/dirl`.
- Base image updates: a daily workflow rebuilds the image of the latest release when Corretto or Amazon Linux has a
  new digest. The rebuild has the same `dirl.jar`, passes the image test and gets the tag `<version>-r2`, `-r3` and so
  on (never overwritten), `<version>` and `latest` move to it. Older releases are not rebuilt. Get it with
  `docker compose pull`, whoever pins a digest or a `-rN` tag gets nothing on their own.
- The compose file restricts the container like the unit: read-only file system except `data`, no capabilities, no
  core dumps, 512 MiB without swap.
- A rejected config exits with code 78 and Compose restarts it over and over, `docker compose logs` shows why.

### Network between the proxy and Dirl

From the proxy to Dirl the traffic is plain HTTP with session cookies, the passphrase and everything typed into
terminals. Keep that hop on one machine: let Dirl listen on the address the proxy uses (for example the container's
address on the Incus bridge, not `0.0.0.0`) and allow the port only from the proxy. A proxy on another machine needs a
tunnel (WireGuard, SSH). The 20 second WebSocket ping keeps idle terminals open through the proxy.

### Outgoing connections and logs

Dirl connects to the identity provider, the SSH hosts and `api.github.com` (update check). Logs go to journald and
`dataDir/logs/app.log` (5 MiB, rotated), see [Logs](security.md#logs).

[Back to the README](../README.md)
