# Optional automatic server updates (rootless Podman)

GitHub Actions tests server changes on main, then publishes a multi-architecture
image to GitHub Container Registry:

`ghcr.io/lydiaperspective/lyd-notes-server:stable`

The image contains the API and WebUI. The existing Compose source-build method
still works; you do not need to migrate if you prefer manually rebuilding.
The Android app is updated separately via Obtainium.

## 1. Check prerequisites and image access

Use the same normal host user as the current container. A recent Podman with
Quadlet and health-based systemd notification (Podman 5.3 or newer recommended)
and a working user systemd session are required. The example assumes UID/GID
1000, just like the Compose file.

```sh
podman --version
podman pull ghcr.io/lydiaperspective/lyd-notes-server:stable
```

Wait for the first successful **Publish server container** workflow if the
image has not been published yet. New GHCR packages may be private. The
repository owner can make the package public in GitHub package settings, or
authorized users can authenticate using a classic GitHub PAT with
`read:packages` and access to the package. For private images, store registry
credentials persistently and configure the relevant systemd service:

```sh
mkdir -p ~/.config/containers
podman login --authfile ~/.config/containers/auth.json ghcr.io
podman pull --authfile ~/.config/containers/auth.json ghcr.io/lydiaperspective/lyd-notes-server:stable
```

For private images add these lines in the indicated sections of the Quadlet
template before starting it (replace existing lines if necessary):

```ini
[Container]
Label=io.containers.autoupdate.authfile=%h/.config/containers/auth.json

[Service]
Environment=REGISTRY_AUTH_FILE=%h/.config/containers/auth.json
```

Keep the auth file private. The PAT is only for registry access; never use the
Android signing key or a write-capable token on the server.

## 2. Configure the service without losing notes

From your existing LYD Notes repository directory, fetch the new deployment
files (first commit or stash any local source modifications):

```sh
git pull --ff-only
mkdir -p ~/.config/containers/systemd
cp deploy/lyd-notes.container ~/.config/containers/systemd/
realpath ./data
```

Edit `~/.config/containers/systemd/lyd-notes.container`:

- Set `Volume=` to the exact absolute path printed by `realpath`, followed by
  `:/data:Z`. If you customized the Compose mount, use that existing host path
  instead. The database, accounts and photos remain in that directory.
- Match `PublishPort=` to your existing `LYD_BIND` and `LYD_PORT`.
  Keep the loopback default when using a local reverse proxy or Tailscale Serve.
- Match both `Environment=` values to your existing `.env` configuration.
- If your account is not UID/GID 1000, configure the appropriate user namespace
  mapping and verify access to the existing data before proceeding.

Stop the old container and make a consistent backup before switching.
Make sure there is enough disk space:

```sh
podman compose down
cp -a ./data "./data-backup-$(date +%Y%m%d-%H%M%S)"
systemctl --user daemon-reload
systemctl --user start lyd-notes.service
systemctl --user status lyd-notes.service
```

If using a custom data mount, back up that directory instead. Do not delete
`data`, run compose down with volume removal, or run two servers using the
same database. Check the existing account and notes at your usual WebUI URL
before enabling automatic updates.

## 3. Turn on automatic updates

```sh
systemctl --user enable --now podman-auto-update.timer
systemctl --user list-timers podman-auto-update.timer
podman auto-update --dry-run
```

To keep the rootless service running and start it after boot without an
interactive login, enable lingering if permitted by your host administrator:

```sh
loginctl enable-linger "$USER"
```

The Quadlet's install section handles boot startup; do not enable the generated
service manually. Podman's standard timer checks for new images daily (the
exact schedule can be inspected with the list-timers command). To check for and
apply a new image immediately:

```sh
systemctl --user start podman-auto-update.service
journalctl --user -u podman-auto-update.service -n 50
```

The container is replaced, but the data mount, host port and account settings
stay the same. Expect a brief interruption during updates. A failed startup
can trigger Podman's image rollback; healthy startup is checked using
`/api/status`. This is not a database rollback or a substitute for regular
backups. The WebUI should be reloaded after updating.

## Pause, pin or revert

To opt out just for LYD Notes, remove `AutoUpdate=registry` from the Quadlet,
reload systemd and restart the service. Disabling the global
`podman-auto-update.timer` affects other rootless containers too.

To pin a known good image instead, additionally replace `:stable` with the
commit-specific `:sha-<full GitHub commit SHA>` tag and reload/restart the
service. Older server images may not understand a newer database schema.

To go back to the existing Compose deployment, stop `lyd-notes.service`, move
its Quadlet file out of the systemd directory, reload systemd, and then use
`podman compose up -d --build` in the repository. Do not start Compose alongside
the Quadlet service.
