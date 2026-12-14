# Launcher events in the log server (impressbox flavor)

The launcher writes its log lines and its actions to the same log index as the player, with the player's field
names. A person who reads a device's log then sees both halves in one place: what the player did and what the
launcher did, also when the player is dead.

- Contract: [`docs/launcher-events.json`](launcher-events.json), `contractVersion` 1. It holds every field, every
  limit and one example document per type. The document builder and its unit tests follow that file.
- Commands that cause many of these events: `docs/launcher-remote-commands.json` (result codes, privilege levels).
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
- Launcher setting `elk_enabled` switches it per configuration.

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
- `deviceId` is the player's own id, a hash the launcher cannot compute. The player hands it over through the local
  API; the launcher keeps it on disk, so it stays known when the player is dead or removed.
- The CMS log view finds a device's documents by `deviceId` and accepts documents without `user`. A launcher
  document that carries `deviceId` therefore appears next to the player's with no server change.
- Before `deviceId` is known, search by number: `source:"hmdm-launcher" AND hmdmNumber:"<number>"`.
- One command end to end: search its `cmdId` as a phrase.

## Plain log lines

Every `RemoteLogger` line of impressbox code at INFO or above, and every upstream line at WARN or above, goes out
without the MDM server's log rules. DEBUG goes out only while `elk_debug` is on. A plain line has no `action`:

```json
{"source":"hmdm-launcher","label":"launcher","hmdmNumber":"LAB_EXAMPLE0001","serial":"EXAMPLE0001","deviceId":"3f9c1e0b7a6d4c52","launcherVersion":"6.39.2","seq":125,"severity":"info","message":"VPN: tunnel is up, address 192.0.2.12","timestamp":"12-14 10:00:11.050","ts":1797235211050}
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
| `launcher.status` | Every 15 minutes and after boot | `player`, `vpn`, `adb`, `storage`, `memory`, `privilege`, `homePackage`, `foregroundPackage`, `mdm`, `firstAid`, `queue` |
| `launcher.vpn.enrolled` | Each enrolment result | `ok`, `address`, `publicKey`, `reason`, `attempt` |
| `launcher.vpn.up` | Tunnel down → up | `address`, `alwaysOn`, `trigger`, `downForSec` |
| `launcher.vpn.down` | Tunnel up → down | `reason`, `upForSec` |
| `launcher.vpn.handshake` | Handshake state changed | `state` (`fresh`, `stale`, `never`), `handshakeAgeSec` |
| `launcher.vpn.alwaysOn` | Always-on VPN set or cleared | `enabled`, `ok` |
| `launcher.adb.state` | ADB changed, whoever did it; once after boot | `enabled`, `tcpPort`, `mode`, `previous`, `reason`, `actor` |
| `launcher.adb.session.opened` | `adbSession` opened ADB | `sessionId`, `cmdId`, `actor`, `minutes`, `expiresAt` |
| `launcher.adb.session.closed` | A session ended | `sessionId`, `actor`, `reason`, `durationSec` |
| `launcher.cmd.received` | A command reached the executor | `cmdId`, `cmd`, `actor`, `via`, `args` (redacted) |
| `launcher.cmd.started` | It passed every check | `cmdId`, `cmd`, `actor`, `via`, `privilege` |
| `launcher.cmd.result` | Exactly one per received command | `cmdId`, `cmd`, `actor`, `via`, `code`, `resultMessage`, `data`, `durationMs` |
| `launcher.firstaid.decision` | A first-aid reflex fired or was capped | `reflex`, `mode`, `decision`, `actor` = `launcher-first-aid`, `evidence`, `restartsLastHour` |
| `launcher.firstaid.result` | After a first-aid restart | `decisionId`, `method`, `recovered`, `afterSec` |
| `launcher.diag.chunk` | One piece of a diagnostics collection | `diagId`, `cmdId`, `part`, `index`, `count`, `data` |
| `launcher.events.dropped` | The queue was full | `dropped`, `fromTs`, `toTs` |

Rules that tie them together:

- **Commands.** Every command gives `received` and exactly one `result`. A refused command (bad signature, expired,
  duplicate, rate limit, missing privilege) has no `started`. `cmdId` and `actor` are copied exactly as sent into
  all three, and into every event the command causes (`launcher.adb.*`, `launcher.app.*`, `launcher.diag.chunk`).
- **Confirmed by effect.** For `reboot` and `restartPlayer` the `result` is written when the effect was seen: the
  next boot, or the player healthy again. `launcher.boot` then carries `lastCmdId`.
- **ADB.** `launcher.adb.state` reports the real state, also a change made by someone else (`reason: external`).
  A session always gets a `closed` event, at the latest at the next boot.
- **First aid.** In `observe` mode there is only a `decision` with `wouldRestart`. In `act` mode a `decision` with
  `restart` is followed by one `result` with the same `decisionId`.
- **VPN.** `handshake` is sent on a change of state only. The handshake age is in every `launcher.status`.

Example of an event (payload shown as it is sent, a string):

```json
{
  "source": "hmdm-launcher",
  "label": "launcher",
  "hmdmNumber": "LAB_EXAMPLE0001",
  "serial": "EXAMPLE0001",
  "deviceId": "3f9c1e0b7a6d4c52",
  "launcherVersion": "6.39.2",
  "seq": 120,
  "severity": "info",
  "message": "Command adbSession: OK, session a41c for 30 min",
  "action": {
    "type": "launcher.cmd.result",
    "payload": "{\"v\":1,\"cmdId\":\"7b1d6f0e-3c1a-4e55-9a51-0c9d2f6f4a10\",\"cmd\":\"adbSession\",\"actor\":\"jonas@example.com\",\"via\":\"push\",\"code\":\"OK\",\"resultMessage\":\"ADB session a41c open for 30 minutes\",\"data\":{\"sessionId\":\"a41c\",\"expiresAt\":1797237020400,\"tcpPort\":5555},\"durationMs\":640}"
  },
  "timestamp": "12-14 10:00:20.640",
  "ts": 1797235220640
}
```

The examples in the JSON are independent of each other; their `seq` and `ts` do not form one story.

## Size limits

The log server cuts `action.payload` at 204 800 bytes (200 KB). A cut payload is broken JSON, so the launcher never
sends one that long.

| Limit | Value |
|---|---|
| `message` | 4096 characters |
| Payload of an ordinary event | 8192 bytes |
| Payload of `launcher.diag.chunk` | 180 000 bytes |
| `data` of one chunk | 150 000 bytes |
| One diagnostics collection | 2 000 000 bytes of data |
| One document (one NDJSON line) | 200 000 bytes |
| One batch | 50 documents or 524 288 bytes before gzip |
| Queue on the device | 2000 documents or 4 MB; the oldest go first |

- Bytes are UTF-8 bytes. A payload is measured as the string that is in the document.
- An ordinary event that would be too long is trimmed: string values are cut longest first, arrays from the end, and
  the payload carries `truncated: true`. It is never split.
- When the queue is full the oldest documents are deleted and one `launcher.events.dropped` reports how many.

## Chunking (diagnostics only)

1. A collection has one `diagId` and is made of parts: `logcat`, `exitReasons`, `packages`, `storage`, `network`,
   `permissions`, `dumpsys.<service>`.
2. Each part's text is redacted, then split into chunks of at most 150 000 bytes of `data`.
3. The payload string is measured after building. If it passes 180 000 bytes (text with many escaped characters),
   the chunk is halved and measured again.
4. A chunk ends at a line end whenever a line fits. A longer line is split between characters, never inside a UTF-8
   sequence or a surrogate pair.
5. `index` runs from 0 to `count`-1 inside the part. Every chunk of a part carries the same `count`.
6. To read a part: take all chunks with one `diagId` and `part`, sort by `index`, join `data` with nothing in between.
   Fewer than `count` chunks means the part is incomplete.
7. An empty part is one chunk with `count` 1 and empty `data`.
8. When a collection would pass 2 000 000 bytes, `logcat` is cut first, oldest lines first, and its chunks carry
   `partTruncated: true`.
9. The command's `launcher.cmd.result` is queued last. Its `data` holds `diagId` and `parts` (`{<part>: <count>}`),
   so a reader knows what to expect.

## Redaction

- In `args` and `data`, the value of every key whose name contains `password`, `passwd`, `psk`, `secret`, `token`,
  `key`, `pin` or `authorization` becomes `[REDACTED]`. `publicKey` is the one exception.
- In `message` and in diagnostics text, the same is done to `name=value` pairs, bearer and basic credentials, and the
  password inside a URL.
- Private keys, enrolment secrets, Wi-Fi passwords and push payloads are never written, redacted or not.

## Clock

Many boxes have no battery clock and boot with a wrong date. A document made while the clock is earlier than the
launcher's build time is queued with the time since boot. Once the clock is right, `ts` is worked out and the
document carries `tsEstimated: true`. Documents are held for at most 10 minutes for this, then sent as they are.

## Changing the contract

- A new type or a new payload key is added to the JSON with an example; `contractVersion` and `v` stay.
- A key is never renamed and never changes meaning. A change of that kind raises `v` and `contractVersion`.
- Top-level fields are added only after checking that the log index has no field of that name with another type.
