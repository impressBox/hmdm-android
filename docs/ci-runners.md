# CI: building the launcher APK

`.github/workflows/build.yml` builds the impressbox launcher (`assembleImpressboxRelease`), signs
it with the impressbox release key, and keeps the APK:

| Trigger                           | Result                                                                  |
| --------------------------------- | ----------------------------------------------------------------------- |
| push to master                    | signed APK, encrypted (`….apk.cms`), as a **workflow artifact** (30 days), from the Environment `release` |
| push to any other branch          | unsigned `…-UNSIGNED.apk` artifact, no secrets                          |
| Actions → Build APK → Run workflow | unsigned build of the branch you pick, no secrets                       |
| run by hand on `zilvaras/hmdm-parity` | the unsigned build, then an encrypted signed [lab build](#lab-build) after approval |
| tag `v*`, `6.*`                   | signed, as for master; the encrypted file is attached to the **GitHub Release** of the tag |
| pull request from a fork          | unsigned build without secrets (a compile check only)                   |

Pull requests from branches of this repository are not built a second time: their pushes already
are. The run's summary shows the version, the commit, the signing certificate and the APK's
SHA-256. A signed APK is uploaded only encrypted to `ci/artifact-cert.pem`: decrypt it (see [Lab build](#lab-build)),
then install over the current launcher with `adb install -r hmdm-….apk`.

The APK is named `hmdm-<versionName>-impressbox-<branch or tag>-<commit>.apk`.

## Where it runs

**For now on GitHub-hosted `ubuntu-24.04`** (pinned: `ubuntu-latest` is moving to Ubuntu 26) (free for this public repository; JDK 17 via
`actions/setup-java`, the image's Android SDK, Gradle cache via `gradle/actions/setup-gradle`).

To move the builds to **this repository's own runner pool on the build server (10.0.0.200)**, set
up the pool (below) and set the repository variables `HMDM_BUILD_RUNNER=hmdm-build` and
`HMDM_CI_RUNNER=hmdm-ci`; the workflow picks them up without changes. Unset them to go back. The
pool is defined in
[`ci/runner/`](../ci/runner). It sits next to the impress-player, manage, gateway and impress-write
pools on that host and shares nothing with them: its own image, config, systemd units, containers,
cache volumes (all named `hmdm-runner`) and its own GitHub token, scoped to this repository only.

systemd keeps a fixed number of **slots**. Each slot registers a GitHub _just-in-time_ runner, runs
**one** job in a fresh container, removes the container and starts again. Nothing a job leaves
behind reaches the next job, except the slot's own cache volume (Gradle and its dependencies).

```
systemd: hmdm-runner@build-1.service (Restart=always)
  └─ /opt/hmdm-runner/hmdm-runner.sh build-1
       1. POST /repos/impressBox/hmdm-android/actions/runners/generate-jitconfig
          (the GitHub token is used here, on the host, and never enters a container)
       2. docker run --rm hmdm-runner:current   (one-time registration only)
            └─ run.sh --jitconfig …   takes exactly one job, then exits
       3. container gone → script exits → systemd starts the slot again
```

A container gets **no Docker socket and no host directory**, only its cache volume
(`hmdm-runner-cache-<slot>:/cache`), and at most 6 GB of memory and 4 CPUs (`EXTRA_DOCKER_ARGS`).
`ci/runner/check-wiring.sh` (run by every build) fails if the slot script ever mounts more.

The image (`ci/runner/Dockerfile`) is built on the build server and never pushed anywhere: the
GitHub actions-runner base plus JDK 17 and the Android SDK the build uses (android-34, build-tools
34.0.0 and 35.0.0, platform-tools). Gradle itself and the dependencies are downloaded by the job
into the cache volume, so only a slot's first job fetches them. A timer rebuilds the image every
Sunday on the current actions-runner release.

| Label        | Carried by              | Runs                                                       |
| ------------ | ----------------------- | ---------------------------------------------------------- |
| `hmdm-build` | pool slots `build-1..M` | signed builds (pushes, tags, manual runs): gets the key    |
| `hmdm-ci`    | pool slots `ci-1..N`    | builds of pull requests from forks: no secrets             |

The labels are set in `ci/runner/runner.env.example` and declared for actionlint in
`.github/actionlint.yaml`. `check-wiring.sh` checks that every `runs-on` is a label of this pool,
because a typo does not fail a job: it waits in the queue forever.

## Signing

The signed build is the workflow job `release`. It runs only on master and release tags, after the
`build` job (tests, unsigned build) passed, and uses the GitHub Environment `release`. The secrets below
live in that Environment (Settings → Environments → release), which is open only to master and the
release tags. Apart from the [lab build](#lab-build), every other branch runs only the `build` job, which reads no secret. Variables stay at
the repository level (Settings → Secrets and variables → Actions).

**Secrets** of the Environment `release` (all required except the VPN one):

| Secret                         | Value                                                                  |
| ------------------------------ | ---------------------------------------------------------------------- |
| `IMPRESSBOX_KEYSTORE_BASE64`   | the release keystore, base64: `base64 -w0 impressbox.keystore`         |
| `IMPRESSBOX_STORE_PASSWORD`    | its store password                                                     |
| `IMPRESSBOX_KEY_ALIAS`         | the key alias                                                          |
| `IMPRESSBOX_KEY_PASSWORD`      | the key password                                                       |
| `IMPRESSBOX_REQUEST_SIGNATURE` | the Gradle property `impressboxRequestSignature` (server's shared secret) |
| `IMPRESSBOX_LIBRARY_API_KEY`   | the Gradle property `impressboxLibraryApiKey`                          |
| `IMPRESSBOX_VPN_SECRET`        | k8s-services `vpn/registrar-secret.sh`; required for a signed build (empty or `changeme*` fails it, F-07); an unsigned build is not checked |
| `IMPRESSBOX_ELK_URL`           | the log server address, see [below](#log-server-address-secret-impressbox_elk_url); required for a signed build |

The key **must** be the one the shipped launcher is signed with. Android only installs an update
signed with the same key, and the only other way in is to uninstall the launcher, which drops
device owner and means provisioning the panel again on site.

The build checks the APK's certificate against the impressbox release certificate
(`CN=com.impressbox`, SHA-256 `7b8a6724…1fb13e56`, written in the workflow) and fails on any other.
The repository variable `IMPRESSBOX_CERT_SHA256` overrides it, should the key ever change.

The `build` job always builds unsigned: the APK is named `…-UNSIGNED.apk`, a panel will not install it,
and it is never attached to a release. If the key secrets are missing, the `release` job fails.

The keystore is written to the job's temporary directory, handed to Gradle through
`ORG_GRADLE_PROJECT_*` environment variables (never a command line), deleted at the end of the
job, and gone with the container anyway.

### Lab build

The job `lab` runs only when the workflow is started by hand on `zilvaras/hmdm-parity`, after the `build` job
passed and the required reviewer of the Environment `lab` approved it. GitHub shows the **Run workflow** button only
for a workflow file that is on the default branch, and `master` has none yet, so start it from the command line:
`gh workflow run build.yml --ref zilvaras/hmdm-parity`. The Environment `lab` must allow that branch and the job must
be able to read the `IMPRESSBOX_*` secrets. It signs with the release key, passes `commandBuildKind=lab` and the
repository variable `IMPRESSBOX_LAB_COMMAND_PUBLIC_KEYS`, and publishes no release. The only APK it uploads is
`….apk.cms`, encrypted to `ci/artifact-cert.pem`; the holder of that certificate's private key opens it:
`openssl cms -decrypt -binary -inform DER -in X.apk.cms -inkey private.key -recip ci/artifact-cert.pem -out X.apk`.

### Command public keys (variables)

`IMPRESSBOX_LAB_COMMAND_PUBLIC_KEYS` (lab build, required) and `IMPRESSBOX_COMMAND_PUBLIC_KEYS` (release build, a
warning while empty) are repository variables with **public** keys only: `kid=base64(X.509 SubjectPublicKeyInfo)`,
P-256, comma separated, ids `lab-…` and `prod-…` respectively. The base64 of a public key in PEM form:
`openssl pkey -pubin -in key.pub.pem -outform DER | base64 -w0`.

### Log server address (secret `IMPRESSBOX_ELK_URL`)

The launcher posts its log lines and events (`docs/launcher-events.md`) to the same batch log endpoint as the
player. The address is a build-config value (`BuildConfig.ELK_URL`, Gradle property `impressboxElkUrl`). It is a
**secret**, so that it is kept out of public logs and artifacts: only the jobs `release` and `lab` read it, as
`ORG_GRADLE_PROJECT_impressboxElkUrl`, and both fail while it is empty. The unsigned `build` job does not get it, so
the uploader is off in its APK.

The value is the full `https://…` URL of the player's batch log endpoint (the one the player's `logstashBatchUrl`
setting holds). The build accepts only an empty value or an `http(s)` URL without spaces or quotes.

### This repository is public

- **Anyone can download workflow artifacts and releases.** The `release` and `lab` jobs therefore upload a signed APK
  only encrypted (`….apk.cms`), so that what the build compiles into it is kept out of public logs and artifacts.
- **Pull requests from forks run on our build server** (the `hmdm-ci` slots: no secrets, a fresh
  container, no Docker socket or host mounts). Keep Settings → Actions → General → *Fork pull
  request workflows* on **Require approval for all external contributors**, so nothing runs before
  someone has read the change.

## One-time setup (on the build server, as root)

1. **GitHub token.** GitHub → your Settings → Developer settings → Personal access tokens →
   **Fine-grained tokens** → Generate:
   - Resource owner: `impressBox`
   - Repository access: **Only select repositories → hmdm-android**
   - Repository permissions: **Administration: Read and write** (what `generate-jitconfig` needs).
     Nothing else.
   - Expiry: as long as the org allows; put the date in the calendar.

   ```bash
   sudo install -d -m 700 /etc/hmdm-runner
   sudo sh -c 'umask 077; cat > /etc/hmdm-runner/github-pat'   # paste, Enter, Ctrl-D
   ```

   (A GitHub App with the same permission, installed on hmdm-android, also works: set
   `GITHUB_APP_ID`, `GITHUB_APP_INSTALLATION_ID`, `GITHUB_APP_KEY_FILE` in the config instead.)

2. **Install** from a checkout of this repository on the host:

   ```bash
   git clone https://github.com/impressBox/hmdm-android.git /opt/hmdm-android-ci   # once
   cd /opt/hmdm-android-ci && git fetch -q origin && git checkout -q origin/feature/impressbox-keep-adb
   sudo bash ci/runner/install.sh    # 1st run: writes /etc/hmdm-runner/runner.env and stops
   sudo bash ci/runner/install.sh    # builds the image, starts the slots and the weekly timer
   ```

   Defaults: 1 `ci` slot and 1 `build` slot.

3. **Check.** `systemctl list-units 'hmdm-runner@*'` shows two running slots, and hmdm-android →
   Settings → Actions → Runners lists two idle runners `build-hmdm-ci-1-…` and
   `build-hmdm-build-1-…`.

4. **Secrets and variable** as in [Signing](#signing).

5. **Smoke test.** Actions → Build APK → Run workflow on `feature/impressbox-keep-adb`. The job runs
   on `build-hmdm-build-1-…`, the summary shows the certificate, and the encrypted APK is under Artifacts.

## Operations

- Logs: `journalctl -u 'hmdm-runner@*' -f`
- Rebuild the image now: `sudo /opt/hmdm-runner/build-image.sh`; roll back with
  `docker tag hmdm-runner:<previous> hmdm-runner:current`
- More slots or other limits: edit `/etc/hmdm-runner/runner.env`, then
  `sudo bash ci/runner/install.sh --no-build`
- Clear a slot's Gradle cache: stop the slot, `docker volume rm hmdm-runner-cache-build-1`, start it
- Remove the pool: `sudo bash ci/runner/install.sh --uninstall` (keeps config, cache volumes, image)
- Token expired: slots log `JIT runner registration failed … HTTP 401` and retry every minute;
  replace `/etc/hmdm-runner/github-pat`, nothing else needs restarting.
