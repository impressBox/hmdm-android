# The launcher's local ADB client (P3.7)

Gives the launcher the shell level (L2 of PLAN D4) on devices whose adbd listens on TCP, and builds `exec` on it.
Code: `app/src/main/java/com/hmdm/launcher/impressbox/shell/`. Tests: `app/src/test/.../impressbox/shell/` (a fake adbd on a socket).

## Library choice: own client, no dependency

| | dadb 2.0.0 | In-repo client (chosen) |
|---|---|---|
| Licence | Apache-2.0 | Apache-2.0 (our code) |
| Size on Maven Central | dadb jar 132 KB, plus `kotlin-stdlib` 1.72 MB and `okio` 0.37 MB (jar sizes) | no dependency; 8 small classes, about 1000 lines with comments |
| Kotlin | Yes: the app has no Kotlin today, so the Kotlin stdlib (1.9.20) would join the APK. `minifyEnabled` is false in this build, so nothing is shrunk | None |
| Android | Library written for JVM and Android, min SDK 21 (fits 26) | Plain `java.net.Socket` and `java.security` |
| Testing | Needs a fake adbd anyway | Fake adbd on a loopback socket, in JVM tests |
| Fit | Fully featured (push/pull, port forwarding, TLS pairing); we use one thing: `shell:` | Exactly what `exec` needs: CNXN, AUTH signature, OPEN, WRTE/OKAY/CLSE, shell v2 |

Reasons: the protocol part we need is small and stable (about 300 lines), the dependency would add about 2 MB of Kotlin and
okio to an APK that has none of them, and we want the exact control over the AUTH step described below (dadb offers the
public key to adbd on a refused signature, which is a dialog on the player's screen). TLS wireless debugging
(Android 11+, `_adb-tls-connect`) is out of scope: it needs pairing and a random port.

APK size: the new code is about 8 classes of plain Java; the dex increase is a few tens of KB (see the commit message for
the number measured on the CI APK). dadb would have added about 2 MB (jar sizes above).

## Key

- The launcher's ADB key is an RSA-2048 key in AndroidKeyStore (alias `impressbox_adb_key`, signing only, no digest, PKCS#1
  padding). The private half cannot be exported and no key file exists; an earlier file, if present, is deleted on start.
  The key is created only when the alias does not exist. A key store error is kept as the error of the key (status
  `error`) and retried after a minute; it never leads to a new key.
- The AUTH answer is a signature over the SHA-1 DigestInfo prefix plus the 20-byte token (the key signs with `NONEwithRSA`).
- The public half is shown in the format of an `adb_keys` file line (unchanged): base64 of adb's 524-byte struct (word count,
  n0inv, modulus and R^2 mod n little-endian, exponent), a space and the name `impressbox-launcher@<package>`:
  - `getCapabilities` (push command): `data.adb.publicKey`;
  - the `launcher.status` heartbeat: `adb.publicKey`.
  The Writer (P3.9) adds this line to `/data/misc/adb/adb_keys` of the device where the class needs it.
- The client never offers its key to adbd (AUTH type 3). On a device where the key is unknown the signature is refused and
  the client gives up (`unauthorized`); sending the key would put an "Allow USB debugging?" dialog over the player.
- No automatic path sends the key: not the handshake, not the privilege probe (status heartbeat, keeper, command checks), not the
  peer proof, not the exposure measurement. Only the packet class names the AUTH type 3 constant, and a JVM test
  (`NeverSendsPublicKeyTest`) fails when another class does. A future explicit trust step must be started by an operator
  command only, never by the launcher itself.

## Exposure self-report

- The launcher reports whether adbd requires a key and where it answers. For `127.0.0.1:5555` and every own non-loopback IPv4
  address that is up it connects (at most 2 s per address, addresses in parallel, never on the main thread), sends the CNXN
  banner, reads the first reply and closes. First reply CNXN = `none`, AUTH token = `key`, refused = `closed`, anything else or
  silence = `unknown`. It never signs and never sends the public key.
- A connection from the box to its own LAN address is routed over `lo`. The per-address result therefore says "adbd answers on
  this address, with or without a key" (what adbd binds to), not that other hosts can reach it: a packet filter is not part of
  the measurement. The report keeps room for a `filter` field (per address and for the device) that a later task fills with
  the packet-filter state.
- Beside the answers: `buildType`, `ro.debuggable`, `adb_enabled`, whether a `su` binary exists (looked for, never run) and the
  interfaces with an IPv4 address (tethering and access-point interfaces included).
- Where it shows: `adb.exposure` of `launcher.status`, `adbExposure` (JSON text) in the local API `getStatus`, and the event
  `launcher.adb.exposure` when the result changes (and once after the first measurement). Measured every 30 minutes; a result
  younger than 60 s is reused by `getStatus`, one up to 30 minutes old by the heartbeat.

## Connection

- `127.0.0.1:5555` and the port of the system property `service.adb.tcp.port` when it is set (that one first).
- Handshake: CNXN (version 0x01000001, 256 KB), AUTH token, AUTH signature (PKCS#1 v1.5 over the SHA-1 DigestInfo + the
  20-byte token, the way adbd checks it), CNXN. Shell: `shell,v2,raw:<command>` when adbd lists `shell_v2` (exit code,
  stdout and stderr together, no CR LF rewriting); otherwise `shell:<command>; echo "[[IBX-EXIT:$?]]"` and the marker is
  read from the end of the output (only allow-listed commands reach it).
- One command per connection. Timeout from the OPEN to the CLSE; on timeout the stream is closed and the result says
  `timedOut`. Output past the cap is counted, not kept.
- Peer proof: a shell level is granted only after the peer proves it is the system's adbd: through the connection the
  launcher writes a random value into a global setting, reads it back through the platform's settings provider, and deletes
  it. A peer that cannot do this gets status `untrusted`: no level, no `exec`, no self-grant.
- Level: `id -u` right after connecting: 2000 is `shell` (L2), 0 is `root` (L3), anything else is not a shell level. The
  result of the check is kept for 2 minutes (good) or 20 seconds (failed).
- Answers when there is no level: adbd closed or silent is `unreachable` (ADB is closed: `adbSession` opens it), key
  refused is `unauthorized`. Both make `exec` answer `NEEDS_PRIVILEGE` with `data.adb`.

## `exec`

- Push only, level L2 (`asRoot`: L3, only when adbd already runs as root; the launcher never runs `adb root`).
- The `remote_shell` setting is the gate (P3.4's setting): while it is not `on`, `exec` answers `MANAGED_BY_CONFIG`, also
  on a device without L2 (the switch is asked before the privilege). Value `on`, `true` or `1`.
- Allow-list: the whole command line has to match one anchored pattern; first, a command with any of `; & | $ ` < > ( ) \ " '`,
  a line break or a non-ASCII character is refused. The list is that of the ADB jump host design
  (`hmdm-parity/docs/adb-jump-host.md` section 10), same tiers:

| Tier | Commands |
|---|---|
| `read` | `getprop [key]`, `dumpsys <service>`, `logcat -d [-v threadtime, time or brief] -t N` (N 1-5000), `pm list packages [-3, -d, -e or -s]`, `pm path <pkg>`, `ps -A`, `df [-h]`, `ip addr`, `ip route`, `ping -c N <host>` (N 1-5), `settings get <global, secure or system> <key>`, `cat /proc/<meminfo, uptime, loadavg or net/dev>`, `wm size`, `uptime`, `date` |
| `act` | `am force-stop <player>`, `am start -n <player>/<activity>`, `input keyevent <code>` |

  `<player>` is the player of the HMDM configuration, never taken from the command. The signed command is the grant for
  the `act` tier on the launcher side (the jump host has its own per-device grant). Never allowed: `settings put`,
  `pm install|uninstall|clear`, `reboot`, `rm`, `su`, file transfer.
- One `exec` at a time (a second is `REFUSED`). Result: `exitCode`, `timedOut`, `output` (first 2000 characters,
  redacted), `outputBytes`, `truncated`, `level`, `tier`, `sha256`, `tookMs`. The whole output (up to `maxOutputBytes`)
  goes out first as `launcher.diag.chunk` documents (section `output`, `diagId` = command id), then the
  `launcher.cmd.result`. A command that does not finish answers `FAILED` with `timedOut`.

## What the shell level is used for

- `restartPlayer` method `forceStop` (P3.3): `PlayerCommands.setForceStopper(ShellPrivilege)` runs `am force-stop <player>`.
- The launcher setting `local_shell_auto` (default off) gates everything the launcher does with the shell by itself:
  the level check of the heartbeat, the port proof of the ADB keeper and heartbeat, and the self-grant. Off: nothing
  of this connects to the local adbd.
- Self-grant (only with `local_shell_auto`): when a check shows the shell level, the launcher runs `pm grant <own package> android.permission.DUMP` and
  `...READ_LOGS` (only those not held yet; again after 10 minutes while one is missing; the time of an attempt is stored before the grant, so a
  restart caused by the grant does not repeat it at once). Each grant leaves the
  devicelog lines `IBADB self-grant <perm> through the local adbd` and `... done` or `... failed: <reason>`. The line is
  written before the grant because Android may restart the process when READ_LOGS (a group-id permission) is granted.
  With the setting on the heartbeat runs the check, so on a device with a working local ADB the grants happen within a few minutes of boot.
- `launcher.status`: `level` is `shell` or `root` when reached and `local_shell_auto` is on (else `owner`/`none`), `permissions` lists the held
  development permissions (`READ_LOGS`, `DUMP`, `WRITE_SECURE_SETTINGS`, `PACKAGE_USAGE_STATS`).

## Not covered / for the device lab (P3.8)

- Which classes accept the launcher's key without the Writer adding it (most do not: P3.9).
- Whether adbd listens on 5555 with `adb_mode on_demand` after `adbSession` (device class dependent).
- That READ_LOGS grant restarts the launcher process on all ROMs.
- `shell_v2` absent (Android before 7) is covered only by the fake adbd.
