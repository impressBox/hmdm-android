# Launcher remote commands (impressbox flavor, contract v1)

When the player is dead, nothing can call the launcher's [local API](launcher-local-api.md). The launcher's
HTTPS long-poll to the Headwind server still works. A **signed command inside a Headwind push** therefore becomes
the second caller of the same command executor. The Headwind server is not changed.

- Contract: [`docs/launcher-remote-commands.json`](launcher-remote-commands.json). The verifier, the executor and
  every signer are checked against it. Change the file first, then the code.
- Status: the verifier (steps 1-8) is in `app/src/main/java/com/hmdm/launcher/impressbox/command/` and passes all test
  vectors (`CommandVerifierVectorsTest`). The push entry (`CommandPush`, hooked in `PushNotificationProcessor`) and the
  executor (`CommandExecutor`, also used by the local API service) are in; no command has a handler yet, so every
  command answers `UNSUPPORTED` until P3.3 and later register theirs in `CommandRuntime.pushHandlers`.
- Launcher side of step 6, 5 and 9: seen ids in `files/impressbox/command/seen-ids.txt` (live ids with their expiry and the highest accepted `iat`, atomic, at most 1000), limit
  counters in `limits.txt` (table `CommandPolicy`, checked against this JSON by `CommandPolicyTest`), results waiting
  for a reboot in `pending.json` (sent at the next launcher start). Server time comes from the `Date` header of every
  HMDM answer (`ServerDateInterceptor` -> `ServerClock`).
- Events: `launcher.cmd.rejected|received|started|result` documents of `docs/launcher-events.json`, built by
  `CommandEvents` and queued through `ElkLog.event` (`DocumentSink` is the `EventSink` of `CommandRuntime`). Secret
  arguments (`CommandSecrets`, checked against this file by a test) are `***` in every document and line. At most 10
  `rejected` per hour; the next one carries `suppressed`. Read-only commands that worked stay in logcat.
  The HMDM devicelog keeps one line per result, `IBCMD result {json}` (also `IBCMD received {json}` for a refusal and
  for a rejected envelope); `ElkLog.onLog` skips those lines so the log server does not get them twice.
- Keys: `BuildConfig.COMMAND_PUBLIC_KEYS` (`kid=base64 SPKI`, comma separated) and `COMMAND_BUILD_KIND` (`release` or
  `lab`, Gradle properties `commandPublicKeys`, `commandBuildKind`). A release build loads only `prod-` keys, a lab build
  only `lab-` keys; `test-` keys are loaded by no build, only by the unit tests.

## How a command travels

1. The sender builds the payload, signs it and sends one Headwind push to one device:
   `messageType = impressbox.cmd`, `payload = ibc1.<kid>.<payloadB64>.<sigB64>`.
2. The launcher verifies the envelope (steps below) and reports the stage `received`.
3. The executor, shared with the local API, checks Android version, privilege level, configuration ownership and
   limits, reports `started`, runs the command and reports `result {code, message, data}`.
4. The three stages go to the log pipeline with the command `id` and the `actor`. The event documents are defined in
   `docs/launcher-events.json`.

## Envelope and signature

| Part | Content |
|---|---|
| `ibc1` | Fixed prefix: format version 1 |
| `kid` | Key id, `[a-z0-9-]`, 1-32 characters. Selects one public key compiled into the launcher |
| `payloadB64` | base64url without padding of the payload: the UTF-8 bytes of one JSON object |
| `sigB64` | base64url without padding of the signature |

- **Signature:** ECDSA P-256 with SHA-256 (`SHA256withECDSA`), DER encoded, over the ASCII bytes of
  `ibc1.<kid>.<payloadB64>`. The prefix and the key id are signed too.
- **Canonical form:** the launcher never rebuilds the JSON. It verifies the characters it received and then parses
  exactly those bytes, so two JSON libraries cannot disagree about what was signed.
  - A signer still writes the payload one way: UTF-8, keys sorted, no whitespace, integers only, no duplicate keys.
    In Python: `json.dumps(obj, sort_keys=True, separators=(',', ':'), ensure_ascii=False)`.
  - The launcher accepts another key order or spacing when the signature is valid. It refuses duplicate keys.
- **Why not JWS:** JWS ES256 uses the 64-byte raw signature, which Android's `Signature` does not accept without a
  conversion. DER is what Java, OpenSSL and Python produce and accept directly.

### Payload

| Field | Type | Rule |
|---|---|---|
| `v` | int | `1` |
| `id` | String | UUID from the sender, lower case. The same id is in every log line, at the sender and on the device |
| `device` | String | HMDM device number of the one device that may run it |
| `cmd` | String | A name from the command list |
| `args` | Object | Arguments of the command, `{}` when none |
| `iat` | long | Signed at, UTC seconds |
| `exp` | long | Not started after this, UTC seconds. Default life 600 s, maximum 3600 s |
| `actor` | String | Person or rule that asked, for the audit. A label, not an authorisation |
| `sn` | String | Hardware serial of the device (`Build.getSerial()`), 1-64 printable ASCII characters. The signer takes it from the HMDM device info of the device. Binds the command to the hardware (step 4) |

The first eight fields are required; `sn` is optional in the format but release builds refuse a command without it on
a device that can read its serial (step 4). An unknown field or an unknown argument is `BAD_ARGUMENT`. The payload is at most
4096 bytes, the whole envelope at most 6000 characters.

### Keys

- The launcher holds a compiled list of key id → public key. Nothing can add a key at run time.
- `prod-…` keys are accepted by release builds, `lab-…` keys only by lab builds, `test-…` keys by no APK.
- **The key in the contract (`test-2026-12`) is a test key.** It exists for the test vectors and for unit tests.
  Its private key is in no repository. A unit test must check that the key list of the main source set holds no
  `test-` key.
- The payload is signed, **not encrypted**. The Headwind server can read it. Arguments marked secret
  (`wifiAdd.passphrase`) are never logged and appear as `***` in events.

## Verification steps

The order is part of the contract: each test vector has exactly one right answer.

| Step | Check | Refusal |
|---|---|---|
| 1 | Envelope format, prefix, known key id, both base64url parts decode | `BAD_SIGNATURE` |
| 2 | Signature verifies with the key of that key id | `BAD_SIGNATURE` |
| 3 | Payload: size, one JSON object, no duplicate keys, all fields with the right type, no unknown field, `v` is 1, `id` is a UUID, `iat` and `exp` inside 2020..2100, `0 < exp - iat <= 3600`, `sn` (if present) is a serial string | `BAD_ARGUMENT` |
| 4 | `device` equals this device's HMDM number, and `sn` equals the hardware serial where the device can read it | `WRONG_DEVICE` |
| 5 | `iat - 120 <= now <= exp + 120`, and `iat` is not more than 3840 s below the highest `iat` ever accepted | `EXPIRED` |
| 6 | `id` not among the live ids that reached this step (an id is kept until `exp + 120 + 900` is behind the monotonic server clock; the 900 s cover a clock slew back and the lag of the stored maximum); the id is stored now, on disk (two copies). A store full of live ids (1000) refuses the new id; a state that cannot be written refuses it too | `DUPLICATE`, `RATE_LIMITED` when full, `FAILED` "state not writable" |
| 7 | `cmd` is in the list and open to pushes | `UNKNOWN_COMMAND` |
| 8 | `args` match the command | `BAD_ARGUMENT` |
| 9 | Executor: Android version, privilege level, configuration, limits, action | the other codes |

- **Clock:** `now` is HMDM server time when the launcher has it (the `Date` header of the latest HMDM answer,
  carried forward with the monotonic clock), otherwise the device clock. A device with a wrong clock can therefore
  still be given `setTime`. Every accepted `Date` replaces the anchor, so a drifting monotonic clock is corrected at
  the next answer. The clock may be set back by at most 10 minutes below the highest time it has reached (this boot's
  anchor or the stored maximum); a `Date` further back is ignored and logged once. A `Date` more than one day ahead of
  the running anchor is ignored (the first `Date` of a boot is held against the device clock, 7 days, or, with no
  plausible device clock, against the stored maximum, 400 days). The highest time is stored in `server-clock.txt`
  (rewritten when it advanced by 300 s) in two places (the files directory and the device-protected storage); the
  higher copy wins and a missing copy is logged and written again. Without a `Date` the clock is the device clock,
  but not below the stored maximum carried forward with the monotonic clock. The rate limits use the same clock.
- **Device binding:** the HMDM number can be changed by the server (`newNumber`), the hardware serial cannot. The
  launcher reads it with `Build.getSerial()` (API 26+; the device owner may read it on 29+, `READ_PHONE_STATE`
  covers 26-28). A signer takes `sn` from the HMDM device info of the device (`cmdsign.py --serial`). If the launcher
  cannot read its serial (a `SecurityException`, nothing or `unknown`) only the number is checked and a line is
  logged. **Release builds** refuse a command without `sn` (`WRONG_DEVICE`) on a device that knows its serial, so
  the field cannot be dropped on the way. **Lab builds** accept a command without `sn` (and log it once) so a lab
  signer can work without the device info; a command with a different `sn` is refused by every build. A change of
  the device number by the server is logged by the launcher; it does not change the serial.
- **Refusals are reported.** After a failure in step 1 or 2 nothing of the payload is trusted: the report has only
  the key id, the length and the SHA-256 of the envelope, at most 10 such reports per hour.

## Result codes

The numbers 0-8 are those of the local API. New for remote commands:

| Code | Number | Meaning |
|---|---|---|
| `EXPIRED` | 9 | Outside `iat`…`exp` (with 120 s of tolerance) |
| `DUPLICATE` | 10 | The id was already seen |
| `BAD_SIGNATURE` | 11 | Envelope malformed, key id unknown or signature wrong |
| `NEEDS_PRIVILEGE` | 12 | The device lacks the level the command needs; `data.needs`, `data.has` |
| `RATE_LIMITED` | 13 | A limit is used up; `data.retryAfterSeconds` |
| `ROLLED_BACK` | 14 | Network change applied, HMDM not reachable, previous state restored |
| `WRONG_DEVICE` | 15 | Validly signed, for another device |

`UNSUPPORTED` means the device can never do it (Android version, hardware, device class). `NEEDS_PRIVILEGE` means
it could with a higher level. `REFUSED` means a rule of the launcher forbids it now.

## Privilege levels

| Level | What gives it |
|---|---|
| none | Nothing needed |
| L0 | Device owner: every enrolled device |
| L1 | `pm grant` once: `READ_LOGS`, `DUMP`, `PACKAGE_USAGE_STATS`, `WRITE_SECURE_SETTINGS` |
| L2 | Shell UID through the launcher's local ADB client; only where adbd accepts the launcher |
| L3 | Root (`adb root` on a userdebug ROM, or `su`); never assumed |
| vendor | An adapter of the device class |

`getCapabilities` and every status event report the level reached (`owner`, `shell` or `root`) and the L1
permissions held. A command answers `NEEDS_PRIVILEGE` instead of trying.

## Commands

"Android" is the lowest version that can run the command at all. Limits count per device and per command, whoever
asks (push, local API, first aid), and survive a reboot. A refused command does not use a limit.

| Command | Arguments | Level | Android | Limit | Notes |
|---|---|---|---|---|---|
| `getCapabilities` | – | none | 8+ | 30 / h | What this device can really do: level, permissions, each command available or the reason why not |
| `getStatus` | – | none | 8+ | 60 / h | As in the local API (includes `adbExposure`) |
| `reboot` | `reason` (optional, ≤ 200) | L0 | 8+ | 3 / 24 h | Result after boot with the new boot count and boot reason; no boot in 300 s is `FAILED` |
| `startPlayer` | `waitSeconds` (5-120, default 60) | L0 | 8+ | 12 / h | Starts the configuration's player, never a package from the arguments. Never installs |
| `restartPlayer` | `method` = `auto`, `hide`, `killBackground`, `forceStop`; `waitSeconds` | L0 (`forceStop`: L2) | 8+ | 6 / h, 120 s apart | `OK` only when a new player process is healthy or in front within `waitSeconds` |
| `adbSession` | `minutes` (0-120; 0 closes) | L0 | 8+ | 6 / h, a close (`minutes` 0) is exempt | Opens ADB (only with `adb_mode` `on_demand`), closes at expiry and at every boot. Needs `remote_shell` on in the configuration. Result says whether adbd listens on 5555 (`tcpListening`) |
| `collectDiag` | `sections`, `logcatLines` (100-5000), `sinceMinutes` | none; `logcatAll`, `exitReasons`: L1 | 8+ (`exitReasons`: 11+) | 6 / h | Chunked events, ≤ 100 KB per chunk, ≤ 2 MB per command |
| `exec` | `command` (≤ 2000), `timeoutSeconds` (1-120, default 30), `maxOutputBytes` (≤ 256 KB), `asRoot` | L2 (`asRoot`: L3) | 8+ | 30 / h | One at a time, not interactive. Push only. Needs `remote_shell` on in the configuration |
| `setSetting` | `namespace` = `launcher`, `global`, `secure`, `system`; `key`; `value` | L0 or L1, per key | 8+ (`system`: 9+) | 30 / h | Only keys of the allow-list in the contract; others are `REFUSED` |
| `setAutoTime` | `enabled` | L0 | 8+ | 12 / h | As in the local API |
| `setTime` | `epochMillis` | L0 | 9+ | 12 / h | `REFUSED` while automatic time is on |
| `setTimeZone` | `zone` (IANA id or `auto`) | L0 | 9+ | 12 / h | `MANAGED_BY_CONFIG` while the configuration sets a fixed zone |
| `setSystemUpdatePolicy` | as in the local API | L0 | 8+ | 12 / h | |
| `setDeviceId` | `deviceId` (14 characters of 0-9 and A-Z) | none | 8+ | 30 / h | Local API only, not a push command: the player tells the launcher its deviceId |
| `wifiAdd` | `ssid`, `security` = `open`, `wpa2-psk`, `wpa3-sae`; `passphrase` (secret); `hidden`; `connect`; `verifySeconds` | L0 | 8+ (`wpa3-sae`: 10+) | 6 / h | Network guard |
| `setProxy` | `mode` = `none`, `manual`, `pac`; `host`, `port`, `exclusionList`; `pacUrl`; `verifySeconds` | L0 | 8+ | 6 / h | Network guard. No proxy credentials |
| `setPrivateDns` | `mode` = `off`, `opportunistic`, `hostname`; `host`; `verifySeconds` | L0 (`off`: L1) | 10+ | 6 / h | Network guard |
| `ethernetSet` | `mode` = `dhcp`, `static`; `iface` (default `eth0`); `address`, `prefix` 8-30, `gateway`, `dns` (1-4), static only; `verifySeconds` | L2 (shell UID: Android 8-10; root: any) or a vendor adapter | 8+ | 6 / h | Network guard. Offered only on proven device classes: none yet |

Argument types, result fields and every refusal are in the JSON.

- **Network guard** (`wifiAdd`, `setProxy`, `setPrivateDns`, `ethernetSet`): remember the state, apply, wait up to `verifySeconds`
  (30-300, default 90) for one successful HTTPS request to the HMDM server, otherwise restore the state and answer
  `ROLLED_BACK`. One guarded command at a time. A device class that cannot restore the previous state does not
  offer the command.
- **Network guard as built (P4.2a, `impressbox/netguard/NetworkGuard`):** capture the old state, write the pending record
  (`files/impressbox/netguard/pending.json`: command id, kind, opaque restore state, deadline, boot marker; never the
  arguments) and only then apply; probe HMDM every 5 s (first probe 3 s after the apply) for `verifySeconds`; two
  successful probes in a row (5 s apart) keep the change and delete the record, otherwise the old state is restored (3 tries) and the code is
  `ROLLED_BACK` (a failed apply is `FAILED` after the restore; a restore that fails stays on disk, is retried in the running
  process after 1, 5 and 15 minutes and then hourly (an error event each time), and again at every start, given up after 5 starts;
  a restore blocked by a missing permission does not count as a start). Apply may hand the pending record a more exact restore
  state while it runs (the id of a network just added), so the record holds it before the next system call. While the guard record
  exists the generic pending resolver leaves the command alone. At start `recover()` restores a record left by a crash or reboot; only a `verifying`
  record of the same boot still inside its window resumes the wait. A second change while one runs or its record
  exists is `REFUSED`. Events `launcher.net.change.started|applied|kept|rolledBack|failed|restoreFailed|recovering|abandoned|recordLost`.
  The three commands are P4.2b (below).
- **Network commands as built (P4.2b, `impressbox/netguard/NetGuardCommands`):** each command answers "started" at once;
  the guard runs on a thread of its own (verify blocks up to 300 s) and the final result goes out as the result of the same
  command id (pending record, like `reboot`). At launcher start `NetworkGuard.recover()` runs before the generic pending
  resolver: a change cut off by a crash or reboot is restored and its original command id gets `ROLLED_BACK`
  (`recovered: true`), or `OK` when a restart inside the window found HMDM answering. The HMDM probe is the launcher's own
  server client (primary, then secondary URL; 8 s read timeout): a GET of the device-log rules of this device number, which
  changes nothing and consumes no push message; a 2xx answer that parses counts, a captive portal's page does not.
  Offered (no handler otherwise, so `UNSUPPORTED`, and `NetGuardCommands.capabilities()` leaves them out) only for the
  device owner: `wifiAdd`, `setProxy` on API 26+, `setPrivateDns` on API 29+; `wifiAdd` also needs the Wi-Fi feature.
  `wpa3-sae` is `UNSUPPORTED` below API 29.
  - Wi-Fi by level: the launcher uses the legacy `WifiManager.addNetwork/enableNetwork/removeNetwork/getConfiguredNetworks/reconnect`
    on every level. They are deprecated in API 29 and fail for apps targeting 29+ (the launcher targets 34) "except Device Owner (DO),
    Profile Owner (PO) and system apps" (https://developer.android.com/reference/android/net/wifi/WifiManager), so API 29+ works
    only while the launcher is device owner. `WifiNetworkSuggestion`/`WifiNetworkSpecifier` are not used (not a switch now / not a
    system-wide connection). WPA3-SAE on API 29 sets the hidden `KeyMgmt.SAE` (8) and `requirePmf` by reflection (lab check).
  - `wifiAdd`: an SSID that is already configured is `REFUSED` (the contract's "replace our own network" is not built). The command
    answers `FAILED` before changing anything when location is off or the location permission is missing (Android 10+), or when
    Wi-Fi is connected but the configured-network list is empty: the list is hidden from the launcher then, and a restore
    depends on it. Restore removes the network by the id saved right after `addNetwork` (and every configuration with that SSID
    other than the previous one when the list is readable), treats an empty list that cannot be trusted as "unknown" (the restore
    fails and is retried, the record stays), checks every Wi-Fi call, and re-enables the previous network id. After a reboot the
    restore first waits (up to 45 s) for Wi-Fi and its list.
    `connected`/`transport` are not in the result. The passphrase lives only in the change object: not in the pending record, not
    in any `launcher.net.change.*` event, not in the result (a test checks all three).
  - `setProxy`: `BAD_ARGUMENT` for a host that is not a host name or IPv4 address, a bad exclusion entry or PAC address (the system drops
    such a proxy silently); after apply the system's reported proxy is read back and must match, else the guard restores.
    `MANAGED_BY_CONFIG` when the configuration has a `proxy` setting. Previous state is read from the global
    proxy settings; `setRecommendedGlobalProxy` applies and restores (null clears).
  - `setPrivateDns`: previous mode from `private_dns_mode`/`private_dns_specifier` (unset = opportunistic).
    `opportunistic`/`hostname` use `setGlobalPrivateDnsModeOpportunistic/SpecifiedHost`; a host that does not serve DNS-over-TLS
    makes the call return an error code, which is `FAILED` after the (no-op) restore, not `ROLLED_BACK`. `off` writes the setting and
    answers `NEEDS_PRIVILEGE` without WRITE_SECURE_SETTINGS; restoring to `off` needs it too, so the command also answers
    `NEEDS_PRIVILEGE` up front when the CURRENT mode is `off` and L1 is missing.
- **`ethernetSet` as built (P4.3d1, `impressbox/netguard/Ethernet*`):** a `NetworkGuard.Change` like the three above (`EthernetChange`): the
  restore state is the configuration **read before the change through the same route** (DHCP or static, interface, route id; no
  secrets), in the pending record before anything is written; after the write the route is read back and must show the new
  configuration, else the guard restores and the code is `FAILED`. `NetGuardCommands.recoverAtStart()` restores a change cut off by a
  crash or reboot and answers its command id `ROLLED_BACK`. Pure input rules (`EthernetRules`) refuse with `BAD_ARGUMENT` before the guard:
  addresses plain dotted IPv4 without leading zeros; none of 0.0.0.0, 0.x.x.x, 255.255.255.255, 127/8, 224/4, 240/4; prefix 8-30; address
  not the network or broadcast address of its subnet; gateway in the same subnet, not the address, not network/broadcast; DNS 1-4.
  - Route layer: `EthernetRoute` (`id`, `read`, `write`). `EthernetShellRoute` (id `shell`) runs
    `CLASSPATH=<own apk> app_process / com.hmdm.launcher.impressbox.netguard.EthernetShellMain get|set ...` over the launcher's local ADB shell
    (P3.7); the main calls `IEthernetManager.getConfiguration/setConfiguration` by reflection (8.0: no interface argument) and changes only
    the assignment and static part of the current `IpConfiguration` (its proxy stays). Usable as root on any Android, as shell UID only on
    Android 8-10 (`EthernetPlan.shellRouteProblem`, else `NEEDS_PRIVILEGE`). `VendorEthernetRoutes` is the empty slot for vendor adapters
    (Hikvision P4.3e, NovaStar after P4.3c).
  - Offered only where proven: `EthernetClasses` is a per-class allow-list (manufacturer, optional model, SDK range, route id) and is
    **empty** in this change, so no handler is registered and `getCapabilities` shows `ethernetSet` as `UNSUPPORTED` on every device. P4.3d2 (device
    lab) adds a class only after the route wrote, read back and restored on a lab box of that class.
- **Player commands as built (P3.3):** `reboot` is refused (`REFUSED`) only when the player is running (health answers, not known to be behind another app)
  and has been so less than 120 s (no force argument exists), or while another reboot waits. A player that is not
  running never blocks it. Without `Settings.Global.BOOT_COUNT` the reboot still happens: a marker (uptime, wall clock)
  is written before the call and the result says `confirmedBy` `uptime` or `bootEpoch`, `bootCount` null; it also
  carries `bootReason` and `downSeconds` (P3.3b). `startPlayer` and `restartPlayer` also return `data.signal` = `health` (player
  HealthServer `127.0.0.1:3050/status` answered) or `foreground` (UsageStats if granted, else process importance).
  A normal app cannot see other apps' process ids, so a restart without ids is confirmed only after the player was
  seen down and then up. `forceStop` runs `am force-stop` through the local ADB client of P3.7 (`PlayerCommands.setForceStopper`) and is
  `NEEDS_PRIVILEGE` while that client has no shell level.
- **Confirmed by effect:** `reboot` and `restartPlayer` send their result only when the effect is seen. A result
  that waits for a reboot is kept on disk.
- **`exec` as built (P3.7):** only commands of the allow-list in `docs/launcher-adb-client.md` (whole-line patterns, two tiers
  `read` and `act`; anything else is `REFUSED` with `data.reason`), run through the launcher's own ADB client. The long output
  goes out as `launcher.diag.chunk` (section `output`) before the result. The launcher's ADB public key (adb_keys line) is
  `data.adb.publicKey` of `getCapabilities` and `adb.publicKey` of `launcher.status`. With `local_shell_auto`
  on, the launcher also grants itself `DUMP` and `READ_LOGS` through that client when it has the shell level.
- **`remote_shell`:** a launcher setting from the HMDM configuration, `off` (compiled default) or `on`. While it is
  off, `exec` and `adbSession` answer `MANAGED_BY_CONFIG` (an open ADB session can still be closed). `setSetting` cannot change it. The same holds for `first_aid_mode`: the launcher reads it from the HMDM application settings only, so `setSetting` answers `REFUSED` for it.
  `remote_shell` covers remote `exec` and `adbSession` only. The launcher's other uses of its local ADB client do not depend on it: what runs by itself is behind `local_shell_auto`; the force-stop of `restartPlayer` and the Ethernet route belong to a command.
- **`local_shell_auto`:** a launcher setting from the HMDM configuration, `off` (compiled default) or `on` (also `true`, `1`). While it is off the launcher does not use its local ADB shell by itself: no level check for `launcher.status` (`level` stays `owner`/`none`), no port proof (`adb.tcpPortState` is `answersUnproven` when something answers on 5555, `tcpPort` 0) and no self-grant of `DUMP` and `READ_LOGS`, also not after a command (`permissions` lists only what is already held). Commands still use the shell when they need it (`getCapabilities`, `exec`, `adbSession`, `restartPlayer`, the Ethernet route) and answer `NEEDS_PRIVILEGE` when they cannot. Two features that are switched on by their own settings use it too: `adb_firewall` with the `su` root route, and the player restart of `first_aid_mode` `act`. `setSetting` cannot change it.
- **`wol_enabled`:** a launcher setting from the HMDM configuration, off (compiled default) or `on`/`true`/`1`. Only while it is on the launcher looks for the vendor Wake-on-LAN switches and turns them on (plus the keys of `wol_settings`). Off writes nothing: a switch that is already on stays on.
- **`adbSession` (P3.4):** with `adb_mode` `on_demand` it opens ADB for `minutes` and the session is kept on disk: a launcher
  restart keeps it until expiry, a device boot or an `adb_mode`/`remote_shell` change closes it. `adb_mode` `keep` answers OK with
  `data.alwaysOn` (nothing opened), `off` answers `REFUSED`. `data.portState` is `proven`, `answersUnproven` (something answers on 5555 but the launcher key is not authorised yet, so it is not proved to be adbd; the launcher does not switch wireless debugging on for it) or `notListening`; `data.tcpListening` (true only for `proven`) and `tcpPort` (5555 or 0) tell the jump host whether
  to `adb connect`. The answer is the real outcome: the command waits (at most 20 s) for the keeper thread that applies the policy. A close (`minutes` 0) never uses the limit of 6 an hour. Dead-man rule (setting `adb_deadman`, default off):
  with `on_demand`, 6 hours of uptime without an HMDM answer and at least one failed HMDM attempt in that time (a power-off is no silence; a new boot counts from its start) ADB opens until HMDM answers again; the keeper looks again at every HMDM answer and every configuration update (events `launcher.adb.state` `deadman` / `deadmanEnd`).
- **`collectDiag` (P3.6).** Never `NEEDS_PRIVILEGE` for the whole command: `logcatAll` needs `READ_LOGS` held by the launcher and `exitReasons` needs `DUMP` and Android 11; the launcher only checks, never asks. A section the device cannot give comes back in `data.sections.<name>` with its code (`NEEDS_PRIVILEGE`, `UNSUPPORTED`, `FAILED`) and `reason`, the permissions that would give more are in `data.missingPermissions`, and the command is `OK` when at least one section was queued (`FAILED`/`NEEDS_PRIVILEGE` only when none was). `logcatOwn` is the launcher's own lines (its own process when `READ_LOGS` is held). Logcat is masked (Redactor rules, JSON web tokens, long key strings) before chunking. Player traces in `exitReasons` are kept for ANR and native crash only: 32 KiB each, 96 KiB in all; the last 16 records. Over 2 MiB in all, `logcatAll` then `logcatOwn` lose their oldest lines (`sectionTruncated`).
- **Push only:** `startPlayer`, `restartPlayer`, `adbSession`, `collectDiag`, `exec`, `setSetting` and the network
  commands are not offered through the local API in this version. The player keeps its six commands.
- **Not this contract:** the upstream Headwind pushes (`reboot`, `runCommand`, …) are unsigned and unchanged here.

## Test vectors

`testVectors.vectors` in the JSON holds 23 signed envelopes: 6 that pass and 17 refusals, at least one for every
refusal code of steps 1-8. Each vector gives the envelope, the device number, the time and the ids already seen,
and expects `ACCEPT` or a code name.

- A verifier must give the expected answer for every vector.
- A signer cannot reproduce the bytes (ECDSA signatures are random). It is tested the other way: its envelopes must
  pass a verifier that passes the vectors.
- Vectors are signed with the test key. Never add the test key to a build to make something work.

Quick check of one vector with OpenSSL (`testKey.pem` saved as `pub.pem`):

```sh
env='<envelope>'
printf %s "${env%.*}" > in.bin
printf %s "${env##*.}" | tr '_-' '/+' | awk '{ while (length($0) % 4) $0 = $0 "="; print }' | base64 -d > sig.bin
openssl dgst -sha256 -verify pub.pem -signature sig.bin in.bin   # Verified OK
```

## Open points

- Who holds the `prod-` key and when the server side can sign. Until then only `lab-` keys exist.
- The largest push payload the Headwind server carries is not measured yet. The 6000-character limit is this
  contract's own limit and may have to shrink.
- Which device classes open a classic ADB TCP port for `adbSession`, and which reach L2, is known only after the
  lab tests. `getCapabilities` reports the truth per device.
- The `setSetting` allow-list starts small on purpose. A new key is a change of the JSON, reviewed like code.
- `wol_settings` (launcher setting of the Wake-on-LAN feature) goes through the same class. It still takes
  `[global:|secure:|system:]key=value` items, but a key must have a Wake-on-LAN name (`wol`, `wake_on_lan`,
  `lan_wake`, `network_standby`, `magic_packet`, ...) and the value must be a plain token of at most 64 characters
  (`1`, `true`, `on`, `enable`, ...). Before this change any key could be written. A configuration that names a
  vendor key without such a name is refused and shows up as `launcher.settings.refused` with source `wol`; check
  the log server for it after the first rollout.
