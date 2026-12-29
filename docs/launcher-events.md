# Launcher events in the log server (impressbox flavor)

The launcher writes its log lines and its actions to the same log index as the player, with the player's field
names. A person who reads a device's log then sees both halves in one place: what the player did and what the
launcher did, also when the player is dead.

- Contract: [`docs/launcher-events.json`](launcher-events.json), `contractVersion` 1. It holds every field, every
  limit and one example document per type. The document builder and its unit tests follow that file.
- Commands that cause many of these events: [`docs/launcher-remote-commands.json`](launcher-remote-commands.json)
  (stages, result codes, privilege levels). Names shared with it mean the same here.
- This page explains the contract. Where the two differ, the JSON is right.

## Transport

- `POST` to the player's batch log endpoint. The address is set at build time (a build-config value) and is not kept
  in this repository. An empty value switches the upload off.
- Body: NDJSON, one document per line, gzip. Headers `Content-Type: application/x-ndjson` and
  `Content-Encoding: gzip`. This is what the player sends.
- No authentication. The endpoint accepts anyone, so a document proves nothing about its sender.
- Any 2xx answer means delivered. Otherwise the batch stays in the queue.
- Flush every 60 s plus up to 5 s of random delay, at once when 50 documents wait, and before a deliberate reboot.
- After a failure: wait 30 s, then double up to 300 s.
- Launcher setting `elk_enabled` switches it per configuration; `false` or `off` stops queuing and uploading.
- Implementation: `impressbox/events/ElkUploader` (own thread, never the UI thread), `ElkHttpTransport`, glue
  `impressbox/ElkLog`. The address is the build value `ELK_URL` (Gradle property `impressboxElkUrl`, CI secret
  `IMPRESSBOX_ELK_URL`, see `docs/ci-runners.md`).
- A 4xx answer (not 408, 429) means the server will not take this batch: it is dropped, counted, and the next
  delivered batch is followed by a `warn` line "Log server refused N documents". 5xx, 408, 429, timeouts and
  connection errors keep the batch and back off (30 s, doubling up to 300 s, plus up to 10 % random).
- No network: nothing is sent. A metered network: at most one batch per 15 minutes.

## Document

| Field | Sent | Meaning |
|---|---|---|
| `source` | always | `hmdm-launcher`. Tells launcher documents from the player's. |
| `label` | always | `launcher`. The player's field. |
| `hmdmNumber` | always | The device number in the MDM. Unique in the fleet. |
| `serial` | always | Hardware serial, or `unknown`. Not unique: some devices share one. |
| `deviceId` | when known | The player's device id, word for word. Never filled with anything else. |
| `launcherVersion` | always | Version name. |
| `seq` | always | Counter of documents made on this device, kept across reboots. Orders equal `ts`, shows gaps. |
| `severity` | always | `debug`, `info`, `warn`, `error`, `fatal`: the player's values. |
| `message` | always | One line for a person, at most 4096 characters. |
| `action.type` | events | One of the types below. |
| `action.payload` | events | **A string** that holds one JSON object. |
| `timestamp` | always | Device local time, `MM-dd HH:mm:ss.SSS`. The player's field. |
| `ts` | always | Epoch milliseconds on the device. The log server makes it the document time. |
| `tsEstimated` | when true | The clock was not set when the document was made; `ts` was worked out later. |

Not sent: `user` (the launcher does not know the account; the field is left out, not null) and `errorCode`.

Differences from a player document, on purpose:

- The player sends either `message` or `action`. A launcher event has both, so every line can be read without
  opening the payload.
- The player has no `source`, `hmdmNumber`, `serial`, `launcherVersion`, `seq`.

### Why the payload is a string

The player's `action.payload` is a string, and the index maps the field as text. An object in that field would be
refused by the index and the document would be lost. So the launcher writes the object as JSON text. Its first key
is `v` (1). A reader ignores keys it does not know. Unknown values are left out; `null` is not used.

## Identity

- `hmdmNumber` and `serial` are in every document from the first one.
- `deviceId` is the player's own id. The player hands it over through the local API (`setDeviceId`, P5.2); the launcher
  keeps it on disk, so it stays known when the player is dead or removed, and it always wins. Until then the launcher
  uses the id it computes itself from MAC, serial or Android ID (P1.11; right on Android 9 and older, often wrong on
  Android 10+). The heartbeat's `deviceIdSource` says which one: `player`, `computed-mac`, `computed-serial` or
  `computed-androidid`.
- The CMS log view finds a device's documents by `deviceId` and accepts documents without `user`. A launcher
  document that carries `deviceId` therefore appears next to the player's with no server change.
- Before `deviceId` is known, search by number: `source:"hmdm-launcher" AND hmdmNumber:"<number>"`.
- One command end to end: search its `cmdId` as a phrase.

## Plain log lines

Every `RemoteLogger` line of impressbox code at INFO or above, and every upstream line at WARN or above, goes out
without the MDM server's log rules. DEBUG goes out only while `elk_debug` is on. A plain line has no `action`:

```json
{"source":"hmdm-launcher","label":"launcher","hmdmNumber":"LAB_EXAMPLE0001","serial":"EXAMPLE0001","deviceId":"3f9c1e0b7a6d4c52","launcherVersion":"6.39.2","seq":126,"severity":"info","message":"VPN: tunnel is up, address 192.0.2.12","timestamp":"12-14 10:00:11.050","ts":1797235211050}
```

## Event types

| Type | When | Main payload fields |
|---|---|---|
| `launcher.boot` | Once per boot | `bootCount`, `bootReason`, `uptimeMs`, `previousVersion` after an update, `lastCmdId` after a commanded reboot |
| `launcher.config.updated` | A configuration sync finished | `trigger`, `changed`, `changedKeys` (names only), `appsToInstall`, `appsToRemove` |
| `launcher.config.failed` | A sync did not finish | `stage`, `reason`, `failuresInRow` |
| `launcher.app.installed` | New application installed | `pkg`, `version`, `trigger` |
| `launcher.app.updated` | Version replaced | `pkg`, `version`, `previousVersion` |
| `launcher.app.removed` | Application uninstalled | `pkg`, `version` |
| `launcher.app.failed` | Each failed attempt | `pkg`, `operation`, `stage`, `targetVersion`, `reason`, `attempt` |
| `launcher.push.received` | Every push message | `messageType`, `payloadBytes`, `handled`; never the payload |
| `launcher.status` | Every 15 minutes and after boot | `bootEpoch`, `buildKind`, `deviceIdSource`, `player`, `vpn`, `adb` (with `adb.exposure` and, when `adb_firewall` is not off, `adb.fence`), `storage`, `memory`, `level`, `permissions`, `homePackage`, `foregroundPackage`, `mdm`, `firstAid`, `queue` |
| `launcher.vpn.enrolled` | Each enrolment result | `ok`, `address`, `publicKey`, `reason`, `attempt` |
| `launcher.vpn.up` | Tunnel down → up | `address`, `alwaysOn`, `trigger`, `downForSec` |
| `launcher.vpn.down` | Tunnel up → down | `reason`, `upForSec` |
| `launcher.vpn.handshake` | Handshake state changed | `state` (`fresh`, `stale`, `never`), `handshakeAgeSec` |
| `launcher.vpn.alwaysOn` | Always-on VPN set or cleared | `enabled`, `ok` |
| `launcher.adb.state` | ADB changed, whoever did it; once after boot | `adbEnabled`, `tcpPort`, `wirelessDebugging`, `adbMode`, `previous`, `reason`, `actor`, `silentSec` |
| `launcher.adb.exposure` | The ADB exposure report changed (answer of port 5555 on loopback and each own address: `closed` / `key` / `none` / `unknown`; interfaces; build type; `su` presence); first measurement after start | `loopback`, `addresses`, `interfaces`, `buildType`, `debuggable`, `adbEnabled`, `suPresent`, `previous` |
| `launcher.adb.fence` | The state or the reason of the adbd port restriction changed (setting `adb_firewall`, default off; while it is off and no rules were loaded the launcher opens no canary socket, runs no root command and sends nothing; the fence starts only once the kiosk was locked once; runs after boot, at the `:vpn` process start, every minute, on a connectivity change including a VPN coming or going, and after an adbSession has opened adbd and before the session is reported open; an unknown `adb_firewall` value keeps the applied state and gives reason `bad_setting`; a changed mode, VPN net, deny list, port or launcher uid is applied again even while the canaries refuse) | `state` (`off` / `watching` / `applied` / `reapplied` / `missing_deferred` / `failed`), `mode`, `route`, `canaries` (`v4in`, `v4out`, `v6in`), `reason` (also `bad_setting`, `uncovered_port`, `adbd_away`, `local_locked_out`, `v6_failed`, `v6_unavailable` (no IPv6 filter table in the kernel: not a failure, the IPv4 half is the fence), `remove_failed`, `port_conflict`, `bad_params`, `canary_missing_after_apply`), `failure`, `appliedAfterMs`, `reapplies`, `hardFailureBoots` |
| `launcher.adb.session.opened` | `adbSession` opened ADB or moved the expiry | `cmdId`, `actor`, `minutes`, `expiresAt`, `extended`, `fence` (only `pending`) |
| `launcher.adb.session.closed` | The session ended | `cmdId`, `actor`, `reason`, `closedBy`, `durationSec` |
| `launcher.cmd.rejected` | A command envelope with an unknown key or a bad signature | `codeName`, `keyId`, `envelopeBytes`, `envelopeSha256`; nothing of the payload |
| `launcher.cmd.received` | A verified command arrived | `cmdId`, `cmd`, `actor`, `via`, `args` (redacted); `code`, `codeName` when refused here |
| `launcher.cmd.started` | The executor took it | `cmdId`, `cmd`, `actor`, `via` |
| `launcher.cmd.result` | Exactly one per started command | `cmdId`, `cmd`, `actor`, `via`, `code`, `codeName`, `message`, `data`, `durationMs` |
| `launcher.firstaid.decision` | A first-aid reflex fired or was capped | `reflex`, `mode`, `decision`, `action`, `actor` = `launcher-first-aid`, `decisionId`, `evidence`, `restartsLastHour` |
| `launcher.firstaid.result` | After a first-aid restart | `decisionId`, `method`, `recovered`, `afterSec` |
| `launcher.settings.refused` | A settings write refused by the allow-list (a command, or the wake-on-LAN keeper once per key) | `source`, `namespace`, `key`, `verdict`, `reason`, `cmdId`, `actor` (the last two for commands); never the value |
| `launcher.diag.chunk` | One piece of the long output of `collectDiag` or `exec` | `diagId`, `cmd`, `section`, `index`, `count`, `data` |
| `launcher.safemode.state` | Each start in safe mode, the retry of normal mode, a retry that survived | `state`, `crashes`, `failedRetries`, `retryInSec`, `versionCode` |
| `launcher.events.dropped` | The queue was full | `dropped`, `fromTs`, `toTs` |

Rules that tie them together:

- **Commands.** The stages are those of the remote commands contract.
  - An envelope that fails the key or signature check gives one `launcher.cmd.rejected` and nothing else. At most
    10 of them leave the device per hour.
  - A verified command gives `received`. If a check before the executor refuses it (form, wrong device, expired,
    duplicate, unknown command, arguments), that `received` carries the `code` and is the last event.
  - Otherwise `started` follows, and then exactly one `result`, also when the executor refuses
    (`NEEDS_PRIVILEGE`, `RATE_LIMITED`, `MANAGED_BY_CONFIG` and the like).
  - `cmdId` and `actor` are copied exactly as sent into every stage and into every event the command causes
    (`launcher.adb.*`, `launcher.app.*`, `launcher.diag.chunk`).
- **Confirmed by effect.** For `reboot` and `restartPlayer` the `result` is written when the effect was seen: the
  next boot, or the player healthy again. `launcher.boot` then carries `lastCmdId`.
- **ADB.** `launcher.adb.state` reports the real state, also a change made by someone else (`reason: external`).
  There is one session per device; it always gets a `closed` event, at the latest at the next boot.
- **First aid (P6.1, as built).** Setting `first_aid_mode` = `off` (default, also for a typo) | `observe` | `act`;
  `first_aid_start_after_s` (N, 30-600, default 60), `first_aid_health_silent_min` (M, 2-60, default 5),
  `first_aid_allowed_foreground` (packages that may be in front instead of the player, comma separated, e.g. Hikvision
  WonderCast). Nothing runs unless the configuration expects a player (kiosk mode or a main app). Two reflexes, checked every
  20 s on the ELK uploader's thread (no loop of its own, so it runs only while the log pipeline exists):
  1. the process is gone, or the player is not in front and not one of the allowed packages, for N s while the health port
     does not answer: `startPlayer` (`reflex` `playerGone` / `notInFront`). While the health port answers, the foreground is
     never a reason (health first, foreground second);
  2. the health port (`127.0.0.1:3050/status`) silent for M min and the process not known to be gone: `restartPlayer`
     (`healthSilent`; the command picks force-stop or hide itself, as the remote command does).
  Caps compiled in: at most 3 actions (start and restart together) in any 60 minutes, then `skippedCap` and nothing more;
  at least 2 minutes between two actions and the reboot command's playback gate (`skippedCooldown`). A stopped decision is
  reported at most every 30 minutes. First aid never fights a person: while kiosk mode is not required (off, or suspended by
  the exit code or the server's exit-kiosk command), an ADB session is open, one of the launcher's own admin screens is in
  front, the display is off (`PowerManager.isInteractive()`), or for 10 minutes after an operator `startPlayer`,
  `restartPlayer` or `exec` (push or local API, not first aid itself), both timers are reset and only a `paused` decision
  with its `reason` is reported (at most every 30 minutes per reason, also in `observe`). The health reflex and the "behind"
  part of reflex 1 are armed only after `/status` has answered once for this package and versionCode (kept in the first-aid
  folder; a new versionCode starts unarmed): before that one `noHealthPort` decision is reported and nothing is done; a gone
  process is still started. A reflex that fires while the previous first-aid command is still running is reported as
  `skippedBusy` and not counted. `launcher.firstaid.result` has `recovered` true only when the command's own check saw a
  healthy player. In `observe` there is only a `decision` with `wouldStart` or `wouldRestart`; the
  would-actions are counted in memory so caps and timing behave as in `act`. In `act` the `decision` is sent first, then the
  action goes through the executor as `startPlayer` / `restartPlayer` with `actor` `launcher-first-aid`, `cmdId` = `decisionId`
  and `args.decisionId` (so the limits, the 2-minute start log and the `launcher.cmd.*` events are the remote command's own),
  then one `launcher.firstaid.result` with the same `decisionId`. First aid can run only these two commands: never `reboot`.
  `launcher.status` carries `firstAid.mode` and `restartsLastHour`.
  Without kiosk mode: `first_aid_without_kiosk` = `off` (default, also for a typo) | `start`. With `start`, first aid also
  works where the configuration itself has kiosk mode off (never while kiosk is suspended), but only to start a dead
  player: process known to be gone for N s (`playerGone`), or process not visible to the launcher and the health port, armed
  as above, silent for M min (`healthSilent` with `startPlayer`). It never restarts, a player that is alive behind another
  app is left alone, and a known other app in front pauses it (`otherApp`; home screens, the launcher and
  `first_aid_allowed_foreground` do not count). The launcher knows the app in front only with usage access, so do not set
  it on configurations where another app is meant to stay in front. `first_aid_mode` must still be `observe` or `act`.
- **VPN.** `handshake` is sent on a change of state only. The handshake age is in every `launcher.status`. `up`, `down` and `handshake` share a limit of 6 events per 10 minutes: the rest are dropped and the next one carries `suppressed` (the count); `launcher.status` always has the true state. Enrolment success is sent when the address is new or after a failure; the same failure again at most once an hour.
- **Times.** `ts` is in milliseconds. Every other moment in a payload (`iat`, `exp`, `expiresAt`, `openedAt`) is in
  UTC seconds, as in the remote commands contract.

### Boot, configuration, application and push events (P1.3)

Code: `impressbox/events/StructuredEvents` (builders), `BootTracker`, `ConfigFingerprints`, `ConfigTrigger`,
`AppChanges`, `PushRules` (all pure, unit-tested) and the glue `impressbox/LauncherEvents`.

- **Boot.** One `launcher.boot` per device boot, queued once the device number is known (at launcher process start, and
  again after each configuration sync until it is sent). The launcher keeps a marker file and decides "new boot" by
  `Settings.Global.BOOT_COUNT` when the ROM has it; without it by uptime going backwards, or by the boot epoch (wall
  clock minus uptime) moving more than 60 s while the clock was set both times. A box with no battery clock never
  produces a second event when the time is set. `bootReason` is read from `sys.boot.reason` / `ro.boot.bootreason`
  without root and left out when empty. `bootEpochMs` is the launcher's own boot marker, `lastSeenTs` the last time the
  launcher was seen before this boot, `previousVersion` the version before an update.
- **Configuration.** After every sync one `launcher.config.updated` (or `launcher.config.failed`). The launcher keeps one
  16-hex hash per top-level setting on the device; only the names of the settings whose hash moved are sent
  (`changedKeys`), never a value, and `configRevision` is a 12-hex hash over all of them. The HMDM configuration has
  no name or id on the device, so `configName` is not sent. `trigger`: `manual` (asked on screen), `push` (within two
  minutes of a `configUpdated` push), `boot` (first sync since the process started), else `periodic`. The counts
  `appsToInstall` / `appsToRemove` are not sent yet.
- **Applications.** `installed` / `updated` after the installer reports success (the version is read from the package
  list, `previousVersion` is the one seen before the install began). `failed` for every failed attempt (download,
  installer status, session error) with an `attempt` counter per package and target version. `removed` / `failed` for
  an uninstall are decided by looking at the package list for up to 60 s, because the installer's answer to an
  uninstall carries no package name.
- **Push.** One `launcher.push.received` per push, before it is handled: the type (anything that is not a short token
  becomes `other`), the byte size of the payload and `handled`. For `impressbox.cmd` also `cmdId`, read from the
  unverified envelope only when it looks like an id; nothing else of the envelope. `transport` is not sent by this
  build.

Example of an event (payload shown as it is sent, a string):

```json
{
  "source": "hmdm-launcher",
  "label": "launcher",
  "hmdmNumber": "LAB_EXAMPLE0001",
  "serial": "EXAMPLE0001",
  "deviceId": "3f9c1e0b7a6d4c52",
  "launcherVersion": "6.39.2",
  "seq": 121,
  "severity": "info",
  "message": "Command adbSession: OK, ADB open for 30 minutes",
  "action": {
    "type": "launcher.cmd.result",
    "payload": "{\"v\":1,\"cmdId\":\"7b1d6f0e-3c1a-4e55-9a51-0c9d2f6f4a10\",\"cmd\":\"adbSession\",\"actor\":\"user:42\",\"via\":\"push\",\"code\":0,\"codeName\":\"OK\",\"message\":\"ADB open for 30 minutes\",\"data\":{\"adbEnabled\":true,\"tcpPort\":5555,\"wirelessDebugging\":false,\"expiresAt\":1797237020,\"adbMode\":\"on_demand\"},\"durationMs\":640}"
  },
  "timestamp": "12-14 10:00:20.640",
  "ts": 1797235220640
}
```

The examples in the JSON are independent of each other; their `seq` and `ts` do not form one story.

## Safe mode

Code: `impressbox/safemode` (`SafeModeGuard` decides, pure; `SafeMode` is the Android side). Main process only.

- **What counts.** An uncaught Java exception within 2 minutes of a start (every module has had its first run by
  then). Restarts, updates, reboots, power cuts and kills do not count. Native crashes and ANRs do not count either:
  no handler sees them, so they never lead to safe mode. A module whose start throws is logged and skipped, not counted.
- **safe** after 3 such crashes without a 2-minute run in between: ADB keeper (with `adb_firewall`), VPN, command
  results and network restore, boot event, status and log upload stay; Wake-on-LAN keeper, first aid and device setup
  are off. HMDM sync and push run as always.
- **bare** after 3 more crashes in safe mode: none of the launcher's own modules are started and nothing is uploaded to
  the log server (the `Safe mode: bare` line is in the HMDM log only). The VPN settings on the device are not touched.
  What is triggered from outside still runs: an `adbSession` command starts the ADB keeper (so the session ends on
  time), and the adbd port restriction still runs after boot, at the `:vpn` process start and on kiosk lock.
- **Leaving.** A new version code starts from zero. Without one, normal mode (device setup included) is tried after 30
  minutes in safe mode, then 2 hours, then every 6 hours while retries keep crashing. The time waited is saved every 5
  minutes and kept across restarts and power-offs, counted in time since boot, so the clock does not matter.

## Size limits

The log server cuts `action.payload` at 204 800 bytes (200 KB). A cut payload is broken JSON, so the launcher never
sends one that long.

| Limit | Value |
|---|---|
| `message` | 4096 characters |
| Payload of an ordinary event | 32 768 bytes |
| Payload of `launcher.diag.chunk` | 180 000 bytes |
| `data` of one chunk | 102 400 bytes |
| Long output of one command | 2 097 152 bytes of data |
| One document (one NDJSON line) | 200 000 bytes |
| One batch | 50 documents or 524 288 bytes before gzip |
| Queue on the device | 2000 documents or 4 MB; the oldest go first |

- Bytes are UTF-8 bytes. A payload is measured as the string that is in the document.
- An ordinary event that would be too long is trimmed: string values are cut longest first, arrays from the end, and
  the payload carries `truncated: true`. It is never split. The limit leaves room for the 16 384 bytes of result
  data that the remote commands contract allows.
- When the queue is full the oldest documents are deleted and one `launcher.events.dropped` reports how many.

## Chunking (long command output only)

1. The long output of one command has one `diagId`, equal to the command id. It is made of sections.
   `collectDiag` has the sections its arguments name (`status`, `packages`, `storage`, `network`, `permissions`,
   `logcatOwn`, `logcatAll`, `exitReasons`); `exec` has the one section `output`.
2. Each section's text is redacted, then split into chunks of at most 102 400 bytes of `data`.
3. The payload string is measured after building. If it passes 180 000 bytes (text with many escaped characters),
   the chunk is halved and measured again.
4. A chunk ends at a line end whenever a line fits. A longer line is split between characters, never inside a UTF-8
   sequence or a surrogate pair.
5. `index` runs from 0 to `count`-1 inside the section. Every chunk of a section carries the same `count`.
6. To read a section: take all chunks with one `diagId` and `section`, sort by `index`, join `data` with nothing in
   between. Fewer than `count` chunks means the section is incomplete.
7. An empty section is one chunk with `count` 1 and empty `data`.
8. When one command would send more than 2 097 152 bytes, the log sections are cut first, oldest lines first, and
   their chunks carry `sectionTruncated: true`.
9. The command's `launcher.cmd.result` is queued last. For `collectDiag` its `data.sections` gives the chunks and
   bytes of every section, so a reader knows what to expect.

## Redaction

- An argument that the remote commands contract marks secret is carried as `***`.
- In `args` and `data`, the value of every other key whose name contains `password`, `passphrase`, `passwd`,
  `secret`, `token` or `authorization`, or has `psk`, `pin` or `pincode` as a whole word, becomes `***` too.
  Words are split at `-`, `_`, `.`, digits and camelCase: `pin`, `pinCode`, `pin_code`, `devicePin` are masked,
  `mapping` and `spinner` are not.
- In `message` and in chunk text, the same is done to `name=value` pairs, bearer and basic credentials, and the
  password inside a URL. The command line of `exec` is logged as sent: no secret belongs in it.
- Private keys, enrolment secrets, Wi-Fi passwords and push payloads are never written, redacted or not.

## Clock

Many boxes have no battery clock and boot with a wrong date. A document made while the clock is earlier than the
launcher's build time is queued with the time since boot. Once the clock is right, `ts` is worked out and the
document carries `tsEstimated: true`. Documents are held for at most 10 minutes for this, then sent as they are.

## Changing the contract

- A new type or a new payload key is added to the JSON with an example; `contractVersion` and `v` stay.
- A key is never renamed and never changes meaning. A change of that kind raises `v` and `contractVersion`.
- Top-level fields are added only after checking that the log index has no field of that name with another type.
