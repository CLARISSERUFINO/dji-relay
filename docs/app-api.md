# DJI Relay app: integration reference

How to consume the DJI Relay Android app as a data source ("API"): the live video, the
JSON messages (telemetry, events, per-frame metadata, clock beacons) and the 4K
recordings. The wire format is defined in [`protocol.md`](protocol.md); this document
puts it together with the files, the full telemetry dictionary and the behaviours seen
on the aircraft.

## 1. Setup

| Item | Value |
|---|---|
| Aircraft / controller | DJI Mini 3 Pro / DJI RC-N1 |
| Phone app | `com.rufino.djirelay`, DJI Mobile SDK (MSDK) 5.20.1, Android |
| Direction | **Phone → PC only.** The app opens no listening socket and accepts no command |
| Transport | UDP unicast to one PC IP, entered in the app ("PC IP"). Phone and PC on the same network |
| Ports on the PC | **5600** live video (RTP), **5601** JSON messages |
| When data flows | Only while the app's "Live streaming" switch is on. Each on → off period is one *streaming session* (one RTP SSRC, one `phone_session`) |
| Firewall | Allow UDP 5600–5601 in |

The app also configures the drone (camera preset, radio band, gimbal) and starts/stops
the microSD recording, from its own UI. It never sends flight commands.

## 2. Live video (UDP 5600)

| Property | Value |
|---|---|
| Codec | H.264 High profile, Annex B NAL units carried in RTP |
| Resolution | Follows the camera mode: **1920×1080** in video mode (16:9, the mode the app locks), 1440×1080 in photo mode (4:3) |
| Frame rate | 30 fps (frames arrive in bursts over Wi-Fi; not on a regular 33 ms grid) |
| Bitrate | About 3–5 Mb/s |
| While the drone records 4K | The live stream keeps 1920×1080 at 30 fps |
| Latency | Glass to glass about 150–225 ms to a PC display |
| SPS/PPS | Before every IDR |
| Never re-encoded | The bytes are the drone's own bitstream |

RTP: RFC 3550 + RFC 6184 (packetization mode 1: single NAL unit and FU-A), payload type
96, 90 kHz clock, timestamp = `pts_ms × 90` (strictly increasing), marker bit on the last
packet of each access unit. The first packet of each access unit carries a 32-byte
RFC 8285 header extension with `t_rx_ns`, `pts_ms`, `frame_idx` and `segment`
(byte layout in `protocol.md`). Standard depayloaders ignore it.

Receive and display (GStreamer):

```bash
gst-launch-1.0 udpsrc port=5600 \
  caps="application/x-rtp,media=video,clock-rate=90000,encoding-name=H264,payload=96" \
  ! rtpjitterbuffer latency=50 ! rtph264depay ! h264parse ! avdec_h264 \
  ! videoconvert ! autovideosink sync=false
```

Record without re-encoding: replace the decoder part with
`! rtph264depay ! h264parse ! matroskamux ! filesink location=live.mkv` (send EOS with
`-e` to finalise the file).

## 3. 4K recordings (drone microSD)

| Property | Value (measured) |
|---|---|
| Container | MP4 (`hvc1`) |
| Codec | **H.265 / HEVC Main**, yuv420p. The codec is the setting stored on the drone (chosen once in DJI Fly); MSDK 5.20.1 cannot set it on the Mini 3 Pro |
| Resolution | 3840×2160 |
| Frame rate | Container: **59.94 fps (60000/1001)**, even when 60 fps is selected. The file timeline itself runs about 2700 ppm slow against real time (about 60.10 real fps), so file time is not real time: see "Time of a 4K frame" below |
| Bitrate | About 152 Mb/s, about 1.1 GB per minute |
| Start time in the file | MP4 `creation_time`, UTC, 1 s resolution |
| Started / stopped | Only from the app's "Start/Stop drone recording" buttons (the RC-N1 record button does nothing while this app runs) |
| Split into files | The aircraft closes a file every ~3.76 GB (FAT32 limit): 197 s per file, then a new one, with no frame lost between them. One `media_file` event per file |
| Subtitles (`.SRT`) | Enabled, but no `.SRT` file has been seen yet |

The recording events (`record_started`, `record_stopped`, `media_file`, section 5.5) give
the start and stop times on the phone clock and the file size.

### Getting the files to the PC

The microSD could not be read by the PC's card readers (it reads as zeros, although the
drone uses it normally). The working path is:

1. Close the relay app (only one app can use the RC-N1), open **DJI Fly**, Album →
   Aircraft → select the video → download the **original** (QuickTransfer: the phone
   joins the drone's own Wi-Fi while it copies). Close DJI Fly.
2. The file lands on the phone in `/sdcard/DCIM/DJI Album/`, named
   `dji_fly_<yyyyMMdd>_<HHmmss>_<index>_<epoch ms>_video.mp4` (`HHmmss` = the drone's
   local time when the file was closed).
3. Copy it with adb (wireless debugging; it is switched off by Android when the phone
   changes network, so turn it on again after the QuickTransfer):

   ```bash
   adb pull "/sdcard/DCIM/DJI Album/<file>.mp4" .
   ```
4. Check that the size equals `media_file.file.FileSize mod 2³²` (`FileSize` is a signed
   32-bit integer, negative above 2 GB; it matched byte for byte), then `ffprobe` it. No
   step re-encodes the video. Transfer every file of a recording: the time map needs all
   of them.

### Time of a 4K frame

Measured in E3 with a blinking LED seen in both the live stream and the 4K files:

- The first frame of a recording is about **122 ms after `record_started`** (both on
  the PC clock, in the time base of the live frames' capture estimates).
- The files of one recording form one continuous timeline. `F` = file time since the
  start of the recording (durations of the earlier files + MP4 time in the file).
- Real time = `t_start + s · F`, with `s` = 1 − 2717 ppm = 0.997283 (the file timeline
  runs slow, constant over 10 min). Using the container rate as real time drifts by
  about 0.5 s per 197 s file.
- `media_file` arrives 3–131 ms after its file ends (less for later files): use it to
  check that no file is missing, not to fit the rate. The reference implementation is
  `ssl-aggregator/analysis/drone_filetime.py`.

## 4. Message format (UDP 5601)

One JSON object per datagram, UTF-8. Common fields:

| Field | Meaning |
|---|---|
| `type` | `frame`, `telemetry`, `event`, `key_rates`, `clock` |
| `seq` | Per `type`, from 0, +1 per message: a gap is a lost datagram. Restarts with the app process (`clock`: with each streaming session) |
| `t_ph_ns` | Phone `SystemClock.elapsedRealtimeNanos()` when the message was built (monotonic, includes deep sleep). **The time base of everything the phone sends** |
| `t_ph_utc_ms` | Phone wall clock, for humans only (absent in `clock`) |
| `phone_session` | UTC start of the streaming session, `yyyyMMddTHHmmssZ` |

Messages built while live streaming is off are not sent. To compensate, the app sends a
**snapshot** of every telemetry key (`"snapshot": true`) when the aircraft connects and
when live streaming or the phone recording starts, and re-sends the last
`camera_config_applied` when live streaming starts.

### 4.1 `frame`: one per video access unit sent

```json
{"type":"frame","seq":447,"t_ph_ns":1735533818005568,"phone_session":"20261129T201418Z",
 "segment":0,"frame_idx":4384,"rtp_ts":1696182858,"rtp_seq_first":9351,"rtp_seq_last":9422,
 "pts_ms":1795983282228,"t_rx_ns":1735533813085411,"t_tx_ns":1735533818005568,
 "key":true,"size":83073,"nal_types":[7,8,5],"sei":{"count":1,"types":[240]},
 "w":1920,"h":1080,"fps":30,"mime":"H264"}
```

| Field | Meaning |
|---|---|
| `frame_idx` | Callback index since the app started (gaps = frames not sent). Restarts with the app |
| `segment` | +1 each time the drone stream is re-attached within the session |
| `rtp_ts`, `rtp_seq_first`, `rtp_seq_last` | Link to the RTP packets of this access unit |
| `pts_ms` | DJI `presentationTimeMs`: phone UTC milliseconds that follow the arrival times (not a fixed-rate encoder clock) |
| `t_rx_ns` | Phone time (`elapsedRealtimeNanos`) when the SDK delivered the frame: the best available estimate of capture time, after the clock mapping of section 6 |
| `t_tx_ns` | Phone time right after the last packet was sent |
| `key`, `size`, `nal_types`, `sei` | Keyframe flag, bytes, NAL types in order, SEI count/types |
| `w`, `h`, `fps`, `mime` | Only on keyframes and on change |

### 4.2 `telemetry`: one per key update

```json
{"type":"telemetry","seq":1203,"t_ph_ns":1735512200000000,"phone_session":"20261129T201418Z",
 "key":"KeyAircraftAttitude","value":{"pitch":-4.9,"roll":0.5,"yaw":-80.2}}
```

`key` is one of the 73 keys of section 5; `value` as listed there; `snapshot: true` when
read on request rather than reported as a change. Subscriptions report **changes only**:
a value that does not change is not repeated, so hold the last value per key.

### 4.3 `key_rates`: every 10 s

`{"type":"key_rates","window_s":10.0,"rates_hz":{"KeyAircraftAttitude":4.9,...}}`: change
reports per second for each key in the last window (snapshots not counted).

### 4.4 `clock`: one-way clock beacons, 10 Hz

`{"type":"clock","seq":n,"phone_session":"...","t_ph_ns":t}`, `t` read right before
`sendto`. Timestamp each datagram on arrival with the kernel receive time
(`SO_TIMESTAMPNS`). See section 6.

### 4.5 `event`

`event` holds the name. Fields per event:

| `event` | Fields |
|---|---|
| `session_start` | `ssrc`, `rtp_timestamp_mode` (`pts_ms*90`), `payload_max`, `codec`, `w`, `h`, `fps`, `app_version`, `msdk_version`, `video_port`, `message_port` |
| `session_stop` | `frames_sent`, `drops`, `messages_sent`, `messages_dropped`, `beacons_sent` |
| `reconnect` | `segment` |
| `drop` | `count`, `consumer` |
| `mime_changed` | `from`, `to` |
| `camera_config_applied` | `reason`, `preset` (`OUTDOOR`/`SHADE`/`INDOOR`), `config`, `steps`, `resent` (bool, when re-sent at streaming start) |
| `camera_config_snapshot` | `reason` (`periodic`, every 30 s; `focus locked` / `focus moved` / `focus auto` after a focus control), `preset`, `config` |
| `camera_mode_changed` | `from`, `to`, `lock`, `action` (`restore` / `none`) |
| `airlink_band` | `range`, `result` |
| `record_start_requested` | — |
| `record_started` | — (the drone confirmed: `KeyIsRecording` true) |
| `record_stopped` | `requested`: false if the drone stopped on its own (overheating, card full) |
| `media_file` | `file`: the new file's info (`FileSize` in bytes as a signed 32-bit integer: take it mod 2³²; `createTime` in the drone's local time, when the file was closed; `index`, ...). One per file of a recording |
| `gimbal_nadir` | `ok`, `error` |
| `error` | `where`, `error` |

`config` (enum **names**, readable directly):

```json
{"band":"BAND_5_DOT_8G","camera_mode":"VIDEO_NORMAL","resolution":"RESOLUTION_3840x2160",
 "frame_rate":"RATE_60FPS","file_format":"MP4","exposure_mode":"MANUAL","iso":"ISO_400",
 "shutter":"SHUTTER_SPEED1_120","wb_mode":"MANUAL","wb_kelvin":4000,"color":"NONE",
 "focus_mode":"AF","focus_ring":512,"anti_flicker":"ANTI_FLICKER_60HZ","subtitles":true,
 "codec_set":null,"codec_set_ok":false}
```

`steps`: one `{step, title, ok, unsupported, value, error}` per configuration step.
`unsupported: true` means the aircraft does not handle the key (on the Mini 3 Pro: the
video codec).

Camera presets applied by the app (on every aircraft connection and by a button):

| Preset | ISO | Shutter | White balance | Anti-flicker |
|---|---|---|---|---|
| `OUTDOOR` (button "Sun") | 100 | 1/8000 | 5500 K | off |
| `SHADE` | 100 | 1/1000 | 6500 K | off |
| `INDOOR` | 400 | 1/120 | 4000 K | 60 Hz |

`OUTDOOR` is for full sun: the lens is fixed at f/1.7 and there is no ND filter, so even
1/8000 (the fastest shutter) is about half a stop bright. At 4K 60 fps the aircraft accepts
ISO 100–6400 and shutter 1/8000–1/60; the manual focus position runs from 0 to 98. `SHADE` is for shade under
trees or an overcast sky; `INDOOR` fits a bright room or lab (about 200 lux). Each preset
can be edited in the app; exposure stays fixed during a capture.

All: video mode, 3840×2160 at 60 (59.94) fps, MP4, manual exposure, colour profile
normal (`NONE`), autofocus `AF` by default, radio band 5.8 GHz when offered (it is, in Brazil).
Each preset can switch to manual focus: "Lock here" holds the lens where autofocus left it
(`focus_mode` `MANUAL`, `focus_ring` = lens position, no documented unit), a typed position moves it, "Auto"
returns to `AF`.

## 5. Telemetry dictionary

Value formats: DJI value objects are JSON objects; enums are names (strings); numbers,
booleans and strings as they are; lists as arrays. **Enums nested inside an object are
integer codes**, not names (e.g. `KeyVideoResolutionFrameRate`): use the `config` of
the `camera_config_*` events for readable camera settings.

"Doc" = unit or meaning from DJI's MSDK documentation. "Seen" = observed on the Mini 3
Pro. "No value" = the key did not report on the ground or indoors.

### 5.1 Flight controller

| Key | Value | Meaning / unit |
|---|---|---|
| `KeyAircraftAttitude` | `{pitch, roll, yaw}` | Degrees, [−180, 180]; all 0 = level, nose north (doc). About 5 Hz in a steady hover |
| `KeyAircraftVelocity` | `{x, y, z}` | Velocity in the NED frame (doc), m/s |
| `KeyAircraftLocation3D` | `{latitude, longitude, altitude}` | Degrees, degrees, m. No value without a GPS fix |
| `KeyAircraftLocation` | `{latitude, longitude}` | Degrees. No value without a GPS fix |
| `KeyAltitude` | number | Not documented; 0 on the ground (seen) |
| `KeyUltrasonicHeight` | int | Height above the ground, **dm** (doc) |
| `KeyTakeoffLocationAltitude` | number | Take-off altitude, m (doc) |
| `KeyCompassHeading` | number | Degrees, north 0, east 90, [−180, 180] (doc) |
| `KeyGPSSatelliteCount` | int | Satellites |
| `KeyGPSSignalLevel` | enum | `LEVEL_0` … (`LEVEL_0` indoors) |
| `KeyFlightMode` | enum | e.g. `GPS_NORMAL`, `GPS_TRIPOD` |
| `KeyFCFlightMode` | enum | e.g. `GPS_ATTI` |
| `KeyAreMotorsOn`, `KeyIsFlying` | bool | |
| `KeyFlightTimeInSeconds` | int | Flight time since the motors started, **0.1 s** despite the name (doc); reset at power-on |
| `KeyWindSpeed` | int | **dm/s** (doc) |
| `KeyWindDirection` | enum | e.g. `WINDLESS`, `NORTH` |
| `KeyWindWarning` | enum | `LEVEL_0` … |
| `KeyIsLowBatteryWarning`, `KeyIsSeriousLowBatteryWarning` | bool | Low / serious-low battery |
| `KeyLowBatteryRTHInfo` | object | `remainingFlightTime` (**s**, doc: time left before returning home with the reserve, landing included), `timeNeededToGoHome` (65535 without a home point), `timeNeededToLand`, `batteryPercentNeededToGoHome`, `batteryPercentNeededToLand`, `maxRadiusCanFlyAndGoHome`, `smartRTHCountdown`, `lowBatteryRTHStatus`. 0 on the ground |
| `KeyRemainingFlightTime` | int | Not documented (unit unknown); 0 on the ground |
| `KeyBatteryPercentNeededToGoHome`, `KeyTimeNeededToGoHome` | — | Not handled on the Mini 3 Pro: use the fields of `KeyLowBatteryRTHInfo` |
| `KeyShouldGoHome` | bool | No value on the ground |
| `KeyHomeLocation` | `{latitude, longitude}` | Degrees. Holds a placeholder (`45836623.61…`) while `KeyIsHomeLocationSet` is false |
| `KeyIsHomeLocationSet` | bool | |
| `KeyGoHomeState` | enum | e.g. `IDLE` |
| `KeyAutoRTHReason` | enum | e.g. `NONE` |
| `KeyIsVisionSensorUsed` | bool | |
| `KeyVisionPositioningLevel` | — | Not handled on the Mini 3 Pro |
| `KeyIsNearHeightLimit`, `KeyIsNearDistanceLimit` | bool | Limits reached |
| `KeyCompassHasError` | bool | |
| `KeyIsLandingConfirmationNeeded` | bool | |

### 5.2 Gimbal

| Key | Value | Meaning / unit |
|---|---|---|
| `KeyGimbalAttitude` | `{pitch, roll, yaw}` | Degrees; yaw in the NED frame (doc). Pitch −90 = nadir. About 6 Hz in a hover |
| `KeyYawRelativeToAircraftHeading` | number | Gimbal yaw relative to the nose, degrees |
| `KeyGimbalJointAttitude` | `{pitch, roll, yaw}` | Joint angles, degrees (not documented) |
| `KeyGimbalCMode` | enum | e.g. `YAW_FOLLOW` |

### 5.3 Camera

| Key | Value | Meaning / unit |
|---|---|---|
| `KeyIsRecording` | bool | microSD recording on |
| `KeyRecordingTime` | int | Length of the current recording, s (doc) |
| `KeyCameraStorageInfos` | `{current_type, storages: [{type, state, capacity, left_capacity, available_video_duration}]}` | `type` `INTERNAL` / `SDCARD`; capacities in MB and duration in s (seen). About 3 Hz while recording |
| `KeyNewlyGeneratedMediaFile` | object | New file: `FileSize` (bytes, signed 32-bit: take it mod 2³²), `createTime` `{year, month, day, hour, minute, second}` (drone local time), `index`, `type` |
| `KeyCameraMode` | enum | `VIDEO_NORMAL`, `PHOTO_NORMAL`, … |
| `KeyVideoResolutionFrameRate` | `{resolution, frameRate}` | **Integer codes** (e.g. 16 = 3840×2160); names in `config` |
| `KeyExposureSettings` | `{iso, aperture, shutterSpeed, exposureCompensation}` | Actual exposure: `iso` as a number, `aperture` × 100 (170 = f/1.7), the others as codes |
| `KeyExposureMode` | enum | `MANUAL`, `PROGRAM`, … |
| `KeyISO` | enum | `ISO_100`, `ISO_400`, … |
| `KeyShutterSpeed` | enum | `SHUTTER_SPEED1_120` = 1/120 s |
| `KeyWhiteBalance` | `{colorTemperature, whiteBalanceMode}` | `colorTemperature` × 100 = kelvin (doc); mode as a code (6 = manual, seen) |
| `KeyExposureCompensation` | enum | e.g. `NEG_0EV`, `NEG_3P0EV` |
| `KeyCameraFocusMode` | enum | `AF`, `AFC`, `MANUAL` |
| `KeyCameraTemperatureState` | — | No value on the Mini 3 Pro |
| `KeyIsShootingPhoto` | bool | |

### 5.4 Battery

| Key | Value | Meaning / unit |
|---|---|---|
| `KeyChargeRemainingInPercent` | int | % |
| `KeyVoltage` | int | Pack voltage, **mV** (doc) |
| `KeyCurrent` | int | mA; negative = discharging (doc) |
| `KeyBatteryTemperature` | number | °C (doc) |
| `KeyCellVoltages` | [int] | Per cell, mV (doc); 2 cells |
| `KeyChargeRemaining` | int | mAh (doc) |
| `KeyFullChargeCapacity` | int | mAh (doc) |
| `KeyNumberOfDischarges` | int | Lifetime discharges |
| `KeySerialNumber` | string | Battery serial number: identifies the battery of each flight |

### 5.5 Radio link

| Key | Value | Meaning / unit |
|---|---|---|
| `KeyFrequencyBand` | enum | `BAND_5_DOT_8G`, `BAND_2_DOT_4G`, `BAND_MULTI` |
| `KeyUpLinkQuality`, `KeyDownLinkQuality` | int | 0–100 (seen; not documented) |
| `KeyLinkSignalQuality` | int | Small integer, 0–5 seen (not documented) |
| `KeyBandwidth` | enum | e.g. `BANDWIDTH_20MHZ` |
| `KeySDRCurrentDataRate` | number | Not documented (0–2.4 seen) |
| `KeyRcAntennaRssi`, `KeyAircraftAntennaRssi` | — | No value on the Mini 3 Pro |
| `KeyDynamicDataRate`, `KeyChannelNumber` | — | Not handled on the Mini 3 Pro |

### 5.6 Behaviour of the keys

- For a few seconds after the aircraft connects, camera and gimbal keys answer
  `REQUEST_HANDLER_NOT_FOUND`; values follow shortly after. A missing key is simply
  absent from the stream, never sent as an error.
- Change-only reporting: on the ground most keys stay silent after the snapshot.

## 6. Timing

All phone times (`t_ph_ns`, `t_rx_ns`, `t_tx_ns`) are on the phone's monotonic clock.
To put them on the PC clock, fit the `clock` beacons: for each beacon,
`d = rx_kernel_ns − t_ph_ns` (PC realtime ns minus phone ns) is the clock offset plus
the one-way delay. Take the minimum of `d` per 10 s window (lower envelope) and fit a
line through it: `pc_ns ≈ t_ph_ns + a + b·(t_ph_ns − t0)`. Measured: drift 1.6–2.5 ppm,
residual under 2 ms over an hour. Then a frame's capture time on the PC clock is about
`t_rx_ns` mapped through that line (plus a constant camera → phone delay).

The PC's own receive times include the Wi-Fi jitter (about 10 ms sd); prefer the mapped
`t_rx_ns` for per-frame timing.

## 7. Reference receiver

`drone_logger` (C++, in [`LimaBR/ssl-aggregator`](https://github.com/LimaBR/ssl-aggregator),
branch `feature/dji`) receives both ports, records the live video to `.mkv` without
re-encoding, decodes it into a v4l2loopback virtual camera, and stores everything in
PostgreSQL schema `drone`: `live_frame` (one row per RTP access unit, with arrival and
injection times), `phone_frame` (`frame` messages), `telemetry` (`key`, `value` JSONB),
`event` (`event` and `key_rates` messages as JSONB), `clock_beacon` (`t_ph_ns`,
`rx_kernel_ns`) and `config_check`. `analysis/drone_time.py` there implements the clock
fit of section 6.
