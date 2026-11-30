# Phone → PC protocol

The phone app sends and `drone_logger` (in `ssl-aggregator`) receives. Data flows
from the phone to the PC only: the PC never sends anything to the phone.

| Port | Content | Phase |
|---|---|---|
| UDP 5600 | Live video: RTP, H.264 (this document) | F3 |
| UDP 5601 | JSON messages: `frame`, `telemetry`, `event`, `key_rates`, `clock` (spec 7.7, 7.8) | F4 |

Unicast to the PC's IP, entered in the app. One RTP stream per streaming session (from
"Live streaming" on to off).

## Video: RTP over UDP 5600

RFC 3550 header with an H.264 payload (RFC 6184), packetization mode 1 (single NAL unit
and FU-A). Every field is big-endian.

### RTP header (12 bytes)

| Field | Value |
|---|---|
| V | 2 |
| P | 0 |
| X | 1 on the first packet of each access unit (header extension present), 0 otherwise |
| CC | 0 |
| M | 1 on the last packet of each access unit |
| PT | 96 |
| Sequence | 16 bits, random start, +1 per packet, wraps. Continues across segments |
| Timestamp | 32 bits, 90 kHz: **`pts_ms` × 90** (see below), the same for every packet of an access unit |
| SSRC | Random, fixed for the streaming session |

**Timestamp.** `pts_ms` is `StreamInfo.getPresentationTimeMs()`: UTC epoch milliseconds,
monotonic (E2, F2). The timestamp is `pts_ms × 90 + offset`, taken modulo 2³². The offset
starts at 0. If an access unit would not increase the timestamp (for example at the
start of a new segment), the offset is raised so that the timestamp is 3000 ticks (one
frame at 30 fps) after the previous one in a new segment, or 1 tick after it within a
segment. The timestamp is therefore strictly increasing for the whole session, modulo
2³². The raw `pts_ms` is always available in the header extension.

### Payload (RFC 6184)

- The phone receives one access unit per callback, in Annex B (E1, F2). Start codes are
  removed; each NAL unit is sent either:
  - in a **single NAL unit packet**, if it fits in the payload limit; or
  - in **FU-A** fragments (type 28): FU indicator = `F|NRI` of the NAL header + type 28;
    FU header = `S|E|0|type`. The NAL header byte is not repeated in the fragments.
- No STAP-A. AUD units (type 9) are dropped.
- If an IDR arrives without SPS and PPS in the same access unit, the last SPS and PPS
  seen are sent first, with the same timestamp. (E1 found SPS/PPS before every IDR.)
- Payload limit: 1200 bytes (UDP payload at most 12 + 1200 bytes). In the first packet
  of an access unit, the 32-byte extension is counted inside the limit.

### Header extension (first packet of each access unit)

RFC 8285 one-byte form. 32 bytes in total, placed right after the 12-byte header:

| Bytes | Content |
|---|---|
| 0–1 | `0xBE 0xDE` |
| 2–3 | length = 7 (32-bit words of elements that follow) |
| 4 | `0x17`: ID 1, length 8 |
| 5–12 | `t_rx_ns`: phone receive time of the callback, `SystemClock.elapsedRealtimeNanos()`, int64 |
| 13 | `0x27`: ID 2, length 8 |
| 14–21 | `pts_ms`: raw `presentationTimeMs`, int64 |
| 22 | `0x35`: ID 3, length 6 |
| 23–26 | `frame_idx`: callback index since the app started, uint32 (gaps = frames not sent) |
| 27–28 | `segment`: uint16, +1 each time the drone stream is attached again in the session |
| 29–31 | padding, `0x00` |

`rtph264depay` ignores the extension.

### Receiver rules (`drone_logger`)

- An access unit is the set of packets with the same timestamp, ending with the marker
  bit. The extension is read from its first packet.
- Gaps in the sequence number are lost packets. An access unit with a lost packet is
  incomplete.
- A new SSRC means a new streaming session. A new `segment` value means the drone stream
  was re-attached; neither requires restarting `drone_logger`.

## Messages: JSON over UDP 5601

One JSON object per datagram, UTF-8. Sent while "Live streaming" is on, from a socket
bound to the Wi-Fi network like the video. While the network is away the messages wait on
the phone (up to 16 384, about 2 min of telemetry) and are sent when it is back, starting
1.5 s after the network returns (the PC's MAC address must be resolved first) and paced at
about 5000 messages/s; clock
beacons and `frame` messages are not held (the frames are not sent either). The phone recording (spec 7.10) writes the
same `telemetry`, `event` and `key_rates` messages to its `messages.jsonl`.

### Common fields

| Field | Content |
|---|---|
| `type` | `frame`, `telemetry`, `event`, `key_rates` or `clock` |
| `seq` | Per type, from 0, +1 per message (gaps = lost datagrams). Restarts with each app process; for `clock`, with each live streaming session |
| `t_ph_ns` | Phone `SystemClock.elapsedRealtimeNanos()` when the message was built (for `clock`: right before `sendto`) |
| `t_ph_utc_ms` | Phone UTC, for humans only (not in `clock`) |
| `phone_session` | UTC start of the live streaming session, `yyyyMMddTHHmmssZ` |

### `frame`: one per access unit sent on 5600

| Field | Content |
|---|---|
| `frame_idx`, `segment` | As in the RTP header extension |
| `rtp_ts` | RTP timestamp of the access unit (32-bit) |
| `rtp_seq_first`, `rtp_seq_last` | Sequence numbers of its first and last packet |
| `pts_ms`, `t_rx_ns` | As in the RTP header extension |
| `t_tx_ns` | `elapsedRealtimeNanos` right after the last packet was sent |
| `key`, `size` | Keyframe flag; callback size in bytes |
| `nal_types` | NAL types sent, in order (inserted SPS/PPS included) |
| `sei` | `{count, types}` from `StreamInfo.getSeiList()` (payloads only in the phone recording) |
| `w`, `h`, `fps`, `mime` | Only on keyframes and when one of them changes |

### `telemetry`: one per key update

| Field | Content |
|---|---|
| `key` | Key name, e.g. `KeyAircraftAttitude` (the list is in spec 7.7) |
| `value` | DJI value objects as their `toJson()`; enums as their name; numbers, booleans and strings as they are; `KeyCameraStorageInfos` as `{current_type, storages: [...]}`; `null` if the SDK reports none |
| `snapshot` | `true` when the value was read with `KeyManager.getValue` (on aircraft connection, live streaming start and phone recording start) rather than reported as a change |

### `key_rates`: every 10 s

`window_s` and `rates_hz` (`{key: updates per second}`), counting change reports only
(snapshots are not counted).

### `event`

`event` = the name; other fields depend on it:

| `event` | Fields |
|---|---|
| `session_start` | `ssrc`, `rtp_timestamp_mode` (`pts_ms*90`), `payload_max`, `codec`, `w`, `h`, `fps`, `app_version`, `msdk_version`, `video_port`, `message_port` |
| `session_stop` | `frames_sent`, `drops`, `messages_sent`, `messages_dropped`, `beacons_sent` |
| `reconnect` | `segment` (the drone stream was attached again) |
| `network_lost` | `reason`: `lost` (the phone lost the Wi-Fi network) or `pc not on this network` (the phone joined a Wi-Fi network whose subnet does not contain the PC's address; nothing is sent there). Sent when a usable network is back, with the messages held meanwhile; `t_ph_ns` = time of the loss |
| `network_restored` | `down_ms`, `frames_not_sent` (drone frames received during the outage and not sent) |
| `aircraft_connection`, `rc_connection` | `connected` (bool): the aircraft or the remote controller connected or disconnected |
| `drop` | `count`, `consumer` (`live`): frames dropped by the live queue |
| `mime_changed` | `from`, `to` |
| `camera_config_applied` | `reason` (`aircraft connected`, `button`), `preset` (`OUTDOOR`, `SHADE`, `INDOOR`), `config` (read-back, below), `steps`: one `{step, title, ok, unsupported, value, error}` per step of spec 7.9 (`unsupported`: the aircraft does not handle the key, `REQUEST_HANDLER_NOT_FOUND`). Sent again with `resent: true` when live streaming starts, since the preset is usually applied before |
| `camera_config_snapshot` | `reason` (`periodic`, every 30 s while the aircraft is connected; `focus locked`, `focus moved`, `focus auto` after a focus control), `preset`, `config` |
| `airlink_band` | `range` (offered `FrequencyBand` names), `result` (`BAND_5_DOT_8G` after a change, which waits until the aircraft has reported it for 3 s; `BAND_5_DOT_8G (already set)`; or `not offered, unchanged`) |
| `camera_mode_changed` | `from`, `to` (`CameraMode` names), `lock` (bool), `action` (`restore`: the app sets `VIDEO_NORMAL` again; `none`) |
| `record_start_requested` | — (the user pressed "Start drone recording") |
| `record_started` | — (`KeyIsRecording` turned true) |
| `record_stopped` | `requested`: true if the user pressed "Stop drone recording", false if the aircraft stopped on its own (overheating, card full) |
| `media_file` | `file`: `KeyNewlyGeneratedMediaFile` as JSON. One per file: the aircraft splits a recording into files of about 3.76 GB. `FileSize` is a signed 32-bit integer and is negative above 2 GB: the size is `FileSize mod 2³²`. `createTime` is the drone's local time when the file was closed |
| `gimbal_nadir` | `ok` (bool), `error` |
| `error` | `where` (`camera_mode_lock`, `record_start`, `record_stop`), `error` |

`config` in `camera_config_*` (enum names, not codes; a field that cannot be read is
left out): `band`, `camera_mode`, `resolution`, `frame_rate`, `file_format`,
`exposure_mode`, `iso`, `shutter`, `wb_mode`, `wb_kelvin`, `color`, `focus_mode`,
`focus_ring` (lens position, no documented unit), `anti_flicker`, `subtitles_settable`, `subtitles`, and `codec_set` / `codec_set_ok`:
`KeyVideoCodecFormat` can only be set in MSDK 5.20.1, so these report the value the
app set and whether the drone accepted it (the codec itself is checked on the file).

### `clock`: one-way clock beacons, 10 Hz (spec 7.8)

`{"type":"clock","seq":n,"phone_session":"...","t_ph_ns":t}`, with `t` read immediately
before `sendto`. `drone_logger` stores each one with its kernel receive time
(`SO_TIMESTAMPNS`, `CLOCK_REALTIME`). `d = rx_kernel_ns − t_ph_ns` is the clock offset
plus the one-way delay; its lower envelope gives offset and drift.

### Receiver rules (`drone_logger`)

- Unknown `type` or invalid JSON: ignored and counted (`bad_msgs` in the health line).
- `frame` → `drone.phone_frame`; `telemetry` → `drone.telemetry` (`value` as JSONB);
  `event` and `key_rates` → `drone.event` (the whole message as JSONB); `clock` →
  `drone.clock_beacon`.
- `drone.live_frame` (from RTP) and `drone.phone_frame` are joined on
  `(capture_session, segment, frame_idx)`.
