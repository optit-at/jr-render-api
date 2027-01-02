# Deployment

A reference setup for a Podman host. Every instance of the service is a container of its own, run as a rootless systemd service that Quadlet generates from [`systemd/jr-render-api@.container`](systemd/jr-render-api@.container). The host needs Podman 5.4 or newer and nothing else: no Java, no checkout, no registry login.

The deployment updates itself. A release is signed by this repository and published under a line tag, `v1`; the host's nightly `podman auto-update` pulls it, checks the signature and restarts the instances. Nothing on the host names a release, so nothing there goes stale. A new major version is the one update done by hand (see [Updates](#updates)).

## Releases

Pushing a release tag runs the *Publish* workflow ([`publish.yml`](../.github/workflows/publish.yml)):

```sh
git fetch origin
git tag v1.0.0 origin/main
git push origin v1.0.0
```

1. It refuses a tag that is not `v<major>.<minor>.<patch>`, so a pre-release such as `v1.1.0-rc1` never reaches a host.
2. It waits for the CI run of the push that put the commit on main and refuses the release unless that run passed. Pull requests do not have to be up to date with main, so main itself is checked before every host takes it.
3. It builds [`Containerfile`](Containerfile) and pushes `ghcr.io/optit-at/jr-render-api` under the release tag and an immutable `sha-<commit>` tag, with a list of every library and Ubuntu package in the image (SBOM, in SPDX format) attached.
4. It signs the image with the repository's cosign key and pulls it back with Podman 5.4 under this folder's policy, as a host does.
5. Only then does it move the line tag (`v1` for every 1.x release) to the release. The line only moves forward, to the newest release of its major that was published, so a late or re-run older release leaves it alone, and a tag that never published does not hold it.
6. It writes a GitHub Release on the tag: the image with its digest, whether the line moved, and the pull requests merged since the previous release.

The list of what a release contains, for a vulnerability scanner or whoever asks for it:

```sh
docker buildx imagetools inspect ghcr.io/optit-at/jr-render-api:<release tag> --format '{{ json .SBOM.SPDX }}'
```

There is no `latest`: it would carry the hosts across a major version. Only the repository owner can create `v*` tags, and nobody can move or delete one.

A run that failed on something passing, such as a registry that refused a download, is re-run from its page in Actions; the tag stays as it is.

Pick the next version from what changed since the last release: a patch for dependency updates and fixes, a minor for new features. A major means the hosts have to change something (a new mount, a renamed setting), so its release notes say what, and each host moves to the new line by hand (see Updates).

## Signatures

A moving tag is safe to deploy only because the host refuses every image that does not carry this repository's signature: whoever repoints `v1` without the key gets the pull refused, by hand or overnight.

- [`cosign.pub`](cosign.pub) is the public half of the key. The private half and its password are the repository secrets `COSIGN_PRIVATE_KEY` and `COSIGN_PASSWORD`. The key was created once, with `cosign generate-key-pair github://optit-at/jr-render-api`, which stores both secrets in the repository, and the public half as `COSIGN_PUBLIC_KEY`, which nothing uses.
- [`policy.json`](policy.json) requires the signature for this image and leaves every other image as it is. It names the key as `/etc/jr-render-api/cosign.pub`.
- [`registries.d/ghcr.yaml`](registries.d/ghcr.yaml) tells Podman to fetch signatures from ghcr.io, where cosign stores them next to the image.

Signatures stay out of the public transparency log: the policy checks the key alone.

## Host setup

Once per host. The files go to these places, owned by the deployment user except for the key, which sits root-owned with the instances' environment files:

| File | Destination |
| --- | --- |
| `systemd/jr-render-api@.container` | `~/.config/containers/systemd/` |
| `systemd/podman-auto-update.service.d/no-rollback.conf` | `~/.config/systemd/user/podman-auto-update.service.d/` |
| `policy.json` | `~/.config/containers/policy.json` |
| `registries.d/ghcr.yaml` | `~/.config/containers/registries.d/ghcr.yaml` |
| `cosign.pub` | `/etc/jr-render-api/cosign.pub` |

A `policy.json` in the user's folder replaces the system's policy for that user. If the deployment user already has one, add this image's entry to its `transports.docker` instead of replacing the file.

As root, with the deployment user's name for `deploy`:

```sh
install -d -m 0750 -g deploy /etc/jr-render-api
install -m 0644 cosign.pub /etc/jr-render-api/cosign.pub
loginctl enable-linger deploy        # the user's services start at boot, not at first login
```

As the deployment user, check the policy and pull the image once by hand, so a refused signature shows now rather than at night, then switch the nightly update on:

```sh
podman image trust show                          # lists the image as signed by the key
podman pull ghcr.io/optit-at/jr-render-api:v1
systemctl --user enable --now podman-auto-update.timer
```

## Instances

Once per instance, which has its own reports, fonts, database and credentials. Its name, `acme` below, is lowercase letters, digits and hyphens; it names the container (`jr-render-api-acme`), the environment file and the folders.

As root, create the environment file with the instance's settings ([README.md](../README.md#configuration)): `JR_AUTH_USER`, `JR_AUTH_PASSWORD`, the database, and `TZ` and `JAVA_TOOL_OPTIONS` for the default time zone and locale. Reports that come from JasperReports Server usually also need `JR_JASPER_PROPERTIES` with the server's text layout settings ([README.md](../README.md#coming-from-jasperreports-server)). Leave out `JR_BIND_ADDRESS`, `JR_PORT` and `JR_REPORTS_DIR`: the container listens on 8080 and reads `/reports`, which the unit relies on.

```sh
install -m 0640 -g deploy /dev/null /etc/jr-render-api/acme.env    # then fill it in
```

As the deployment user, create the folders, the instance and its drop-in. The drop-in publishes the instance's port on the address its callers reach the host on; never a public one:

```sh
mkdir -p ~/jr-render-api/acme/reports ~/jr-render-api/acme/fonts
cd ~/.config/containers/systemd
ln -s jr-render-api@.container jr-render-api@acme.container
mkdir jr-render-api@acme.container.d
cat > jr-render-api@acme.container.d/10-network.conf <<'EOF'
[Container]
PublishPort=<host address>:<port>:8080
EOF
systemctl --user daemon-reload
systemctl --user start jr-render-api@acme
```

The symlink makes the instance start at boot. The start returns once the instance is healthy: it has compiled every report and warmed them up. A report that does not compile does not keep it from being healthy, so look at the count:

```sh
curl http://<host address>:<port>/health    # "failed" has to be 0; the instance's journal names the files
```

- **Reports** go into `~/jr-render-api/acme/reports/`. Any way of copying files there works, for example rsync from a Git checkout. The service picks up changed files within `JR_RELOAD_INTERVAL_SECONDS`, without a restart.
- **Fonts**, the font extension jars, go into `~/jr-render-api/acme/fonts/`. They are read at start: restart the instance after adding one.
- **The `JR_JASPER_PROPERTIES` file** is read at start too: restart the instance after changing it, even when it is deployed with the reports.
- The container reads both folders as its own user, not as the deployment user, so keep them readable for all, as the default umask 022 does.
- **A changed environment file** takes effect with `systemctl --user restart jr-render-api@acme`.
- **The memory limit** is 2 GB, of which the JVM takes 75 % for its heap. Another value goes into the drop-in, `PodmanArgs=--memory=3g` for example: Podman applies the last of two.

## Updates

`podman-auto-update.timer`, which ships with Podman, runs nightly. For every instance whose `v1` has moved, it pulls the new image, checking its signature, and restarts the instance. An instance is down while it restarts, about as long as a start takes.

- An instance counts as started only once its health check passes (`Notify=healthy`). One that does not come up healthy stays down, and the update service fails. [`no-rollback.conf`](systemd/podman-auto-update.service.d/no-rollback.conf) turns off Podman's automatic rollback, which would put the previous release back and report success.
- An instance that does not start tries again every 30 seconds, and every start first pulls a newer `v1` if there is one (`Pull=newer`), so a fixed release repairs it soon after it is published. A pull that fails starts the local image, so a registry outage does not keep an instance down.
- An instance that stops answering its health check is killed and restarted.

`podman auto-update --dry-run` shows what the next run would do, and `systemctl --user start podman-auto-update.service` runs it at once. The journal of `podman-auto-update.service` shows what the last runs did, and that of `jr-render-api@acme.service` the instance's log.

To hold an instance on one release, name its release tag in the instance's drop-in, `Image=ghcr.io/optit-at/jr-render-api:v1.0.0`, then `daemon-reload` and restart it: a release tag never moves. A major version is done the same way, with the new line tag: one instance at a time in its drop-in, or all at once in `jr-render-api@.container`. The release notes say what else that major needs.
