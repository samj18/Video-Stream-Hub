# Stream Hub

JavaFX + Spring Boot desktop app. Open **as many senders and receivers as you like** (one tab each):

* a **sender** takes ONE source (webcam, desktop or video file, opened once) and sends it through **any number of
  outputs at the same time**: RTSP, RTP, UDP direct URL (MPEG-TS), HLS, WebRTC and HTTP Range;
* a **receiver** plays a stream (RTSP, RTP, HTTP, HLS, UDP, WebRTC / WHEP, any URL) and can **re-send** it over any of
  the output protocols (e.g. receive RTP, send RTSP).

```
 webcam / desktop / file --FFmpeg grab--+--> RTSP server   rtsp://IP:8554/live          (H.264)
        (one source per sender)         +--> RTP push      udp IP:5004  + SDP           (H.264)
                                        +--> UDP direct    udp://@:5004  MPEG-TS        (H.264 / H.265)
                                        +--> HLS           http://IP:8080/hls/index.m3u8 (H.264 / H.265)
                                        +--> WebRTC        http://IP:8080/  (WHEP)       (libwebrtc)
 video file (as is) ---------------------------> HTTP Range  http://IP:8080/video       (no re-encoding)

 receiver: RTSP / RTP / HTTP / HLS / UDP / any URL --FFmpeg decode--> preview --(optional)--> same outputs as above
           WebRTC (WHEP) --webrtc-java--------------> preview --(optional)--> same outputs as above
```

## Requirements
* JDK 17+ and Maven 3.9+
* Internet on the first build (JavaFX + JavaCV/FFmpeg natives, ~250 MB for all platforms)

## Run
```bash
mvn javafx:run                       # development
mvn clean package && java -jar target/stream-hub-1.0.0.jar     # fat jar (built for the OS you build on)
```
Only download the natives of one OS (much smaller): `mvn -Djavacpp.platform=windows-x86_64 clean package`
(`linux-x86_64`, `macosx-arm64`, `macosx-x86_64`).

## Tabs
`+ Sender` and `+ Receiver` (top left) add a tab; closing a tab stops and removes that stream. Every tab is independent.
New tabs suggest shifted default ports (8554 -> 8564 -> 8574 ..., 8080 -> 8090 ...) so several can run side by side.
Two outputs can not listen on the same TCP port - the app tells you which one clashes when you press Start.

## Sender tab
**Source (shared by all outputs of the tab)**

| Setting | Meaning |
|---|---|
| Source | Webcam, Desktop (screen capture) or Video file / URL (looped, paced in real time) |
| Device | Webcam name (Windows/DirectShow), `/dev/videoN` (Linux), `index - name` (macOS). **Refresh** re-scans. Editable. A webcam can only be opened by one sender at a time. |
| Resolution / FPS | Size and rate of everything that is encoded. `Same as source` keeps the source size. |

**Outputs** - `+ Add output` for each way you want to send the video. Every output has its own protocol, address,
port, encoder and bitrate:

| Protocol | Meaning |
|---|---|
| **RTSP** | The app is the server. *Bind IP* `0.0.0.0` (all NICs) or one local IP, port default 8554, path default `live`. Clients open `rtsp://<this-pc-ip>:8554/live` (UDP or TCP transport). H.264. |
| **RTP** | Pushes UDP/RTP to *Destination IP : Port* (unicast or multicast e.g. 239.255.0.1). A plain RTP stream carries no description, so the app generates an **SDP** - *Save SDP file...* and open it in VLC. H.264. |
| **UDP** | "Direct URL" streaming: MPEG-TS over UDP to *Destination IP : Port* (unicast or multicast). No SDP needed: receivers open `udp://@:5004`. H.264 or H.265. |
| **HLS** | 2 s MPEG-TS segments + playlist served over HTTP: `http://<ip>:8080/hls/index.m3u8`. VLC, ffplay, Safari / iOS, and any browser through the page at `http://<ip>:8080/` (it loads hls.js from a CDN, so the viewer needs internet). Expect 4-8 s delay. H.264 or H.265. |
| **WebRTC** | A web server (default 8080): open `http://<this-pc-ip>:8080/` in a browser. Signalling is **WHEP** (`POST /whep`). Up to 8 viewers; libwebrtc encodes per viewer, so encoder and bitrate are ignored. |
| **HTTP** | Serves the sender's local video file **as is** (no re-encoding) at `http://<ip>:8080/video` with full **HTTP Range** support (`206`, `416`, `If-Range`, `HEAD`). Needs Source = Video file. |

**Encoder** (per output): Automatic H.264 (x264, else a hardware encoder), x264, NVIDIA NVENC, Intel Quick Sync,
AMD AMF, Apple VideoToolbox (H.264), x265 and NVENC (H.265). RTSP / RTP only list H.264 (their packetizer is H.264);
H.265 is offered for UDP and HLS. A hardware encoder needs the matching GPU / driver - if it is missing the app tells you.

While running, the right side lists every output with its URL, encoder, fps, kbps and viewers. *Copy URLs* copies them.
If one output fails while running it is switched off and shown as FAILED; the others keep going.

**Hot-plug:** the webcam list and the IP address lists update by themselves (IPs every 3 s, webcams every 5 s while no
sender is streaming) and whenever you open a drop-down; your selection is kept.

### Watch it in VLC
* **RTSP:** Media -> Open Network Stream -> `rtsp://<ip>:8554/live`
* **UDP:** `udp://@:5004`   **HLS:** `http://<ip>:8080/hls/index.m3u8`   **HTTP file:** `http://<ip>:8080/video`
* **RTP:** *Save SDP file...* in the app, copy `stream.sdp` to the receiving PC and open it with VLC
  (the SDP's `c=` address must be the receiving PC's IP, so set *Destination IP* to that PC before starting).

## Receiver tab
Input:
* **RTSP** - `rtsp://ip:port/path`, optional TCP transport.
* **RTP** - listens on a local UDP port (H.264, payload type 96).
* **HTTP / file URL (Range, seekable)** - e.g. `http://ip:8080/video`. A player bar appears: **Pause/Play, -10 s, +10 s**, a seek slider and `mm:ss / mm:ss`. Needs a sender that serves a *file*.
* **WebRTC (WHEP)** - e.g. `http://ip:8080/whep` (this app's WebRTC output, or any WHEP server such as MediaMTX). Video only.
* **HLS** - the `.m3u8` URL.   **UDP direct URL** - `udp://@:5004` (multicast `udp://@239.255.0.1:5004`).
* **Any URL / SDP file** - anything FFmpeg opens.
* Live RTSP / RTP / UDP / HLS / WebRTC cannot be seeked (live feed); only the HTTP file mode can go back and forward.
* *Auto-reconnect* keeps retrying while the sender is not up yet.

**Re-send** (right side): tick *Re-send the received video*, add one or more outputs (same list as the sender, except
HTTP file) and press *Start receiving*. The video is **decoded and encoded again** for each output, so any input can be
combined with any output: RTP in -> RTSP out, UDP in -> HLS + WebRTC out, RTSP camera in -> RTSP + UDP out ...
Relay fps follows the input's frame rate (25 if unknown, 30 for WebRTC input).

Typical test on one PC: Sender tab -> RTSP -> Start; Receiver tab -> `rtsp://127.0.0.1:8554/live` -> Start.
Two PCs: sender on PC-A, receiver (or VLC) on PC-B using PC-A's IP. Open the firewall for the TCP ports / UDP ports you use.

## Defaults
`src/main/resources/application.yml` (`streamsim.*`): ports, path, fps, bitrate, RTP packet size.

## Code map
| Package | Purpose |
|---|---|
| `model` | `SenderConfig` (one source + `List<OutputConfig>`), `OutputConfig`, `ReceiveConfig` (+ relay outputs), enums |
| `output` | `OutputSink` per protocol (`RtpSink`, `TsUdpSink`, `HlsSink`, `WebRtcSink`, `HttpFileSink`), `OutputGroup` (fan-out, failure isolation), `Encoders` |
| `service` | `SessionManager` (creates sessions, TCP port claims), `SenderSession`, `ReceiverSession` (one worker thread each) |
| `web` | `HttpMediaServer` (JDK `HttpServer`), `RangeFileResponder` (RFC 9110 ranges), WHEP endpoint, HLS files, viewer pages |
| `webrtc` | `WebRtcHub` (publish) and `WhepReceiver` (receive) - the only classes that use `webrtc-java` |
| `net` | `H264RtpPacketizer` (RFC 6184), `RtspServer`, `UdpRtpOutput`, `TsUdpOutput`, `SdpBuilder`, `H264RtpStream` |
| `capture` | `I420Converter`, `I420ToArgb`, `FramePixels`, `CaptureSourceFactory`, `DeviceService` (device + IP discovery) |
| `ui` | `MainView` (tabs + hot-plug watcher), `SenderPane`, `ReceiverPane`, `OutputsEditor` / `OutputRow`, `OutputsInfoView`, `VideoPane` |

## Theme
`src/main/resources/app.css`: background `#061228`, buttons `#5b3df5` (hover `#7358ff`). Change the colours in that one file.

## Notes
* WebRTC / firewall: the viewer page needs TCP 8080; the media itself flows over UDP on ephemeral ports chosen by libwebrtc.
* WebRTC needs `webrtc-java` natives for your OS (downloaded by Maven for the OS you build on). If it fails to load, add the classifier shown in `pom.xml`.
* Custom `jlink` / `jpackage` runtime images must include the `jdk.httpserver` module (`--add-modules jdk.httpserver`).
* H.264 encoder: libx264 (from `ffmpeg-platform-gpl`; this makes the distributed app GPL).
* Every encoded output runs its own encoder: many outputs of one source cost CPU roughly per output.
* Linux desktop capture uses X11 (`x11grab`); on Wayland use an X11 session or XWayland.
* macOS: grant Screen Recording / Camera permission to the terminal or app.
* `ffmpeg` bundled with JavaCV is used for device discovery; no system FFmpeg is required.
