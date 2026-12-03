package com.streamsim.service;

import com.streamsim.capture.DeviceService;
import com.streamsim.capture.FramePixels;
import com.streamsim.config.StreamSimProperties;
import com.streamsim.model.OutputConfig;
import com.streamsim.model.TcpUse;
import com.streamsim.model.ReceiveConfig;
import com.streamsim.model.ReceiveProtocol;
import com.streamsim.net.SdpBuilder;
import com.streamsim.output.OutputContext;
import com.streamsim.output.OutputGroup;
import com.streamsim.output.OutputInfo;
import com.streamsim.webrtc.WhepReceiver;
import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.Frame;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * One receiver: takes a stream with FFmpeg (RTSP / RTP / HTTP / HLS / UDP / any URL) or WebRTC (WHEP) and shows it.
 * When the config has relay outputs it also re-sends the decoded video over any other protocol
 * (e.g. receive RTP, send RTSP): the video is decoded and encoded again.
 * Works with this app on another PC, VLC, ffmpeg, IP cameras ...
 */
public final class ReceiverSession {

    private static final Logger log = LoggerFactory.getLogger(ReceiverSession.class);

    public interface Listener {
        void onFrame(FramePixels frame);

        void onStatus(String text);

        /** Relay only: once a second, URL / fps / viewers of every re-sending output. */
        default void onOutputs(List<OutputInfo> outputs) {
        }

        /** Playback position of a seekable stream (~5x per second). Not called for live streams. */
        default void onPosition(long positionUs, long durationUs) {
        }

        /** Always called once when the worker ends. @param error null when stopped normally */
        void onStopped(String error);
    }

    private final String name;
    private final StreamSimProperties props;
    private final DeviceService devices;
    private final SessionManager manager;
    private volatile Worker worker;

    ReceiverSession(String name, StreamSimProperties props, DeviceService devices, SessionManager manager) {
        this.name = name;
        this.props = props;
        this.devices = devices;
        this.manager = manager;
    }

    public String name() {
        return name;
    }

    public boolean isRunning() {
        Worker w = worker;
        return w != null && w.isAlive();
    }

    /** @throws IllegalStateException when already running or a relay output needs a TCP port that is taken */
    public synchronized void start(ReceiveConfig config, Listener listener) {
        if (isRunning()) {
            throw new IllegalStateException(name + " is already running");
        }
        java.util.Map<Integer, String> binds = OutputConfig.bindHosts(config.relay());
        List<TcpUse> tcp = new java.util.ArrayList<>(config.relay().stream()
                .map(o -> o.tcpUse(binds.getOrDefault(o.port(), o.host())))
                .filter(java.util.Objects::nonNull).collect(Collectors.toList()));
        if (config.protocol() == ReceiveProtocol.RTSP && config.rtspListen()) {
            tcp.add(new TcpUse(rtspListenPort(config.url()), TcpUse.LISTEN, rtspListenHost(config.url()), ""));  // we are the RTSP server: exclusive
        }
        manager.claimTcp(name, tcp);
        try {
            worker = new Worker(config, listener);
            worker.start();
        } catch (RuntimeException e) {
            manager.releaseTcpPorts(name);
            throw e;
        }
    }

    /** The TCP port in an rtsp:// URL (554 when absent). */
    static int rtspListenPort(String url) {
        try {
            int p = java.net.URI.create(url.trim()).getPort();
            return p > 0 ? p : 554;
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Not a valid RTSP URL: " + url);
        }
    }

    /** The host in an rtsp:// URL (the address we listen on). */
    static String rtspListenHost(String url) {
        try {
            String h = java.net.URI.create(url.trim()).getHost();
            return h == null ? "0.0.0.0" : h;
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Not a valid RTSP URL: " + url);
        }
    }

    private boolean listening(ReceiveConfig c) {
        return c.protocol() == ReceiveProtocol.RTSP && c.rtspListen();
    }

    public void setPaused(boolean paused) {
        Worker w = worker;
        if (w != null) {
            w.paused = paused;
        }
    }

    public boolean isPaused() {
        Worker w = worker;
        return w != null && w.paused;
    }

    /** Relative seek (negative = backward). Only has an effect on seekable streams (HTTP file). */
    public void seekBy(long deltaMs) {
        Worker w = worker;
        if (w != null) {
            w.requestSeek(true, deltaMs * 1000L);
        }
    }

    /** Absolute seek to a position in milliseconds. */
    public void seekTo(long positionMs) {
        Worker w = worker;
        if (w != null) {
            w.requestSeek(false, positionMs * 1000L);
        }
    }

    /** Asynchronous: {@link Listener#onStopped} fires when the connection is closed (a few seconds at most). */
    public void stop() {
        Worker w = worker;
        if (w != null) {
            w.cancel();
        }
    }

    void join(long ms) {
        Worker w = worker;
        if (w != null) {
            try {
                w.join(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // ---------------------------------------------------------------------------------------------

    private final class Worker extends Thread {
        private final ReceiveConfig cfg;
        private final Listener listener;
        private volatile boolean cancelled;
        volatile boolean paused;
        private Path sdpFile;
        private boolean seekPending;
        private boolean seekRelative;
        private long seekValueUs;

        Worker(ReceiveConfig cfg, Listener listener) {
            super("receiver-" + name);
            setDaemon(true);
            this.cfg = cfg;
            this.listener = listener;
        }

        void cancel() {
            cancelled = true;
        }

        synchronized void requestSeek(boolean relative, long us) {
            if (relative && seekPending && seekRelative) {
                seekValueUs += us;                 // quick repeated clicks add up
            } else {
                seekPending = true;
                seekRelative = relative;
                seekValueUs = us;
            }
        }

        /** @return the absolute target in microseconds, or -1 when no seek is pending */
        private synchronized long takeSeek(long currentUs, long durationUs) {
            if (!seekPending) {
                return -1;
            }
            seekPending = false;
            long t = seekRelative ? currentUs + seekValueUs : seekValueUs;
            long max = durationUs > 0 ? Math.max(0, durationUs - 500_000L) : Long.MAX_VALUE;
            return Math.max(0, Math.min(t, max));
        }

        private synchronized void clearSeek() {
            seekPending = false;
        }

        @Override
        public void run() {
            String error = null;
            try {
                while (!cancelled) {
                    try {
                        receiveOnce();
                        if (!cancelled) {
                            listener.onStatus("Stream ended");
                        }
                    } catch (Exception e) {
                        if (cancelled) {
                            break;
                        }
                        String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                        boolean waitTimeout = listening(cfg) && (msg.contains("-110") || msg.contains("timed out"));
                        if (!waitTimeout) {
                            log.warn("Receive error: {}", e.toString());
                        }
                        if (!cfg.autoReconnect() && !listening(cfg)) {
                            error = msg;
                            break;
                        }
                        listener.onStatus(waitTimeout
                                ? "Waiting for a sender to publish to " + cfg.url().trim() + " ..."
                                : "No stream (" + shorten(e.getMessage()) + ") - retrying...");
                    }
                    if (!cfg.autoReconnect() && !listening(cfg)) {
                        break;
                    }
                    sleepInterruptibly(1500);
                }
            } catch (Throwable t) {
                log.error("Receiver {} failed", name, t);
                error = t.getMessage() == null ? t.toString() : t.getMessage();
            } finally {
                if (sdpFile != null) {
                    try {
                        Files.deleteIfExists(sdpFile);
                    } catch (IOException ignored) {
                    }
                }
                manager.releaseTcpPorts(name);
                listener.onStatus(error == null ? "Stopped" : "Stopped: " + error);
                listener.onStopped(error);
            }
        }

        private void receiveOnce() throws Exception {
            clearSeek();
            // a fresh relay group per connection: outputs are rebuilt after a reconnect
            OutputGroup relay = cfg.relay().isEmpty() ? null
                    : new OutputGroup(cfg.relay(), new OutputContext(props, devices, null, manager.servers(), OutputConfig.bindHosts(cfg.relay())));
            try {
                if (cfg.protocol() == ReceiveProtocol.WEBRTC) {
                    receiveWebRtc(relay);
                } else {
                    receiveWithFfmpeg(relay);
                }
            } finally {
                if (relay != null) {
                    relay.close();
                }
            }
        }

        private void receiveWithFfmpeg(OutputGroup relay) throws Exception {
            FFmpegFrameGrabber g = createGrabber();
            long lastUi = 0;
            long lastPos = 0;
            long relayStatsAt = System.nanoTime();
            boolean relayOpen = false;
            try {
                listener.onStatus(listening(cfg)
                        ? "Waiting for a sender to publish to " + cfg.url().trim() + " ..." : "Connecting...");
                g.start();
                final long durationUs = cfg.protocol() == ReceiveProtocol.HTTP ? g.getLengthInTime() : 0;
                final boolean seekable = durationUs > 0;
                String info = g.getImageWidth() + "x" + g.getImageHeight()
                        + (g.getVideoCodecName() != null ? " (" + g.getVideoCodecName() + ")" : "");
                listener.onStatus((seekable ? "Playing " : "Receiving ") + info
                        + (relay != null ? " - re-sending to " + cfg.relay().size() + " output(s)" : ""));

                long baseTs = -1;          // pacing: stream time <-> wall clock (seekable streams only)
                long baseWall = 0;
                long currentUs = 0;
                boolean showNext = false;  // after a seek while paused: still show one frame
                while (!cancelled) {
                    if (seekable) {
                        long target = takeSeek(currentUs, durationUs);
                        if (target >= 0) {
                            g.setTimestamp(target);
                            currentUs = target;
                            baseTs = -1;
                            showNext = true;
                        }
                        if (paused && !showNext) {
                            baseTs = -1;
                            listener.onPosition(currentUs, durationUs);
                            sleepInterruptibly(40);
                            continue;
                        }
                    }
                    Frame f = g.grabImage();
                    if (f == null) {
                        if (seekable) {
                            listener.onPosition(durationUs, durationUs);
                        }
                        return;                       // end of stream
                    }
                    if (seekable) {
                        currentUs = f.timestamp;
                        if (!showNext) {
                            if (baseTs < 0) {
                                baseTs = f.timestamp;
                                baseWall = System.nanoTime();
                            }
                            if (!paceUntil(baseWall + (f.timestamp - baseTs) * 1000L)) {
                                continue;            // a seek / pause arrived while waiting
                            }
                        }
                        showNext = false;
                        long now = System.nanoTime();
                        if (now - lastPos >= 200_000_000L) {
                            lastPos = now;
                            listener.onPosition(currentUs, durationUs);
                        }
                    }
                    long now = System.nanoTime();
                    if (relay != null) {
                        if (!relayOpen) {
                            double fr = g.getFrameRate();
                            relay.openAll(even(f.imageWidth), even(f.imageHeight),
                                    fr >= 1 && fr <= 120 ? (int) Math.round(fr) : 25);
                            relayOpen = true;
                        }
                        if (relay.accept(f, now, listener::onStatus) == 0) {
                            throw new IOException("All re-sending outputs stopped working (see the output list)");
                        }
                        if (now - relayStatsAt >= 1_000_000_000L) {
                            listener.onOutputs(relay.sample((now - relayStatsAt) / 1e9));
                            relayStatsAt = now;
                        }
                    }
                    if (now - lastUi >= 30_000_000L || seekable) {   // max ~33 fps to the UI
                        lastUi = now;
                        FramePixels px = FramePixels.from(f, 1280);
                        if (px != null) {
                            listener.onFrame(px);
                        }
                    }
                }
            } finally {
                try {
                    g.stop();
                } catch (Exception ignored) {
                }
                try {
                    g.release();
                } catch (Exception ignored) {
                }
            }
        }

        /**
         * Waits until the wall-clock deadline (nanoTime) in small slices.
         *
         * @return false when interrupted by a pending seek, pause or cancel (the frame is then skipped)
         */
        private boolean paceUntil(long deadlineNs) {
            while (!cancelled) {
                long wait = deadlineNs - System.nanoTime();
                if (wait <= 1_000_000L) {
                    return true;
                }
                synchronized (this) {
                    if (seekPending) {
                        return false;
                    }
                }
                if (paused) {
                    return false;
                }
                try {
                    Thread.sleep(Math.min(20, wait / 1_000_000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return false;
        }

        private void receiveWebRtc(OutputGroup relay) throws Exception {
            listener.onStatus("Connecting (WebRTC)...");
            final long[] last = {System.nanoTime()};
            final boolean[] first = {true};
            // Re-sending runs on its own thread and always takes the newest frame, so a slow encoder drops frames
            // instead of delaying the preview (or the decoder). relayError is the only state shared back.
            final AtomicReference<Throwable> relayError = new AtomicReference<>();
            final AtomicReference<FramePixels> relayLatest = new AtomicReference<>();
            final Object relayLock = new Object();
            Thread relayThread = null;
            if (relay != null) {
                relayThread = new Thread(() -> relayLoop(relay, relayLatest, relayLock, relayError), "webrtc-relay");
                relayThread.setDaemon(true);
                relayThread.start();
            }
            // preview only: a 960-wide picture is plenty and costs a quarter of the CPU of 1080p; re-sending keeps 1280+
            final int previewWidth = relay != null ? 1280 : 960;

            try (WhepReceiver r = WhepReceiver.connect(cfg.url().trim(), previewWidth, px -> {
                last[0] = System.nanoTime();
                if (first[0]) {
                    first[0] = false;
                    listener.onStatus("Receiving WebRTC " + px.width() + "x" + px.height()
                            + (relay != null ? " - re-sending to " + cfg.relay().size() + " output(s)" : ""));
                }
                listener.onFrame(px);
                if (relay != null) {
                    relayLatest.set(px);
                    synchronized (relayLock) {
                        relayLock.notifyAll();
                    }
                }
            })) {
                listener.onStatus("Connected, waiting for video...");
                while (!cancelled) {
                    Thread.sleep(200);
                    Throwable t = relayError.get();
                    if (t != null) {
                        throw t instanceof Exception ex ? ex : new IOException(t);
                    }
                    if (System.nanoTime() - last[0] > 10_000_000_000L) {
                        throw new IOException("no video for 10 s");
                    }
                }
            } finally {
                if (relayThread != null) {
                    relayLatest.set(null);
                    relayThread.interrupt();
                    relayThread.join(3000);
                }
            }
        }

        /** Re-send worker: opens the outputs on the first frame, then encodes the newest frame each time. */
        private void relayLoop(OutputGroup relay, AtomicReference<FramePixels> latest, Object lock,
                               AtomicReference<Throwable> error) {
            Frame reuse = null;
            boolean open = false;
            long statsAt = System.nanoTime();
            try {
                while (!cancelled) {
                    FramePixels px;
                    synchronized (lock) {
                        while ((px = latest.getAndSet(null)) == null) {
                            lock.wait(500);
                            if (cancelled) {
                                return;
                            }
                        }
                    }
                    reuse = px.toBgrFrame(reuse);
                    long now = System.nanoTime();
                    if (!open) {
                        relay.openAll(even(px.width()), even(px.height()), 30);
                        open = true;
                    }
                    if (relay.accept(reuse, now, listener::onStatus) == 0) {
                        throw new IOException("All re-sending outputs stopped working (see the output list)");
                    }
                    if (now - statsAt >= 1_000_000_000L) {
                        listener.onOutputs(relay.sample((now - statsAt) / 1e9));
                        statsAt = now;
                    }
                }
            } catch (InterruptedException e) {
                // stopping
            } catch (Exception e) {
                error.set(e);
            }
        }

        private FFmpegFrameGrabber createGrabber() throws IOException {
            FFmpegFrameGrabber g;
            switch (cfg.protocol()) {
                case RTSP -> {
                    g = new FFmpegFrameGrabber(cfg.url().trim());
                    if (cfg.rtspListen()) {
                        // we are the RTSP server: the sender pushes (ANNOUNCE/RECORD); it chooses TCP or UDP itself.
                        // listen_timeout (seconds) makes the wait end so that Stop is noticed
                        g.setOption("rtsp_flags", "listen");
                        g.setOption("listen_timeout", "2");
                    } else {
                        g.setOption("rtsp_transport", cfg.rtspTcp() ? "tcp" : "udp");
                    }
                    g.setOption("allowed_media_types", "video");
                }
                case RTP -> {
                    String sdp = SdpBuilder.forRtpReceive(cfg.listenAddress().trim(), cfg.port());
                    sdpFile = Files.createTempFile("streamsim-recv-", ".sdp");
                    Files.writeString(sdpFile, sdp, StandardCharsets.US_ASCII);
                    g = new FFmpegFrameGrabber(sdpFile.toString());
                    g.setFormat("sdp");
                    g.setOption("protocol_whitelist", "file,udp,rtp,crypto,data");
                    g.setOption("max_delay", "200000");
                }
                case HTTP -> {
                    g = new FFmpegFrameGrabber(cfg.url().trim());
                    g.setOption("reconnect", "1");
                    g.setOption("seekable", "1");
                    g.setOption("timeout", "5000000");
                    return g;                      // no low-delay flags: this is file-style playback
                }
                default -> {
                    String url = cfg.url().trim();
                    g = new FFmpegFrameGrabber(url);
                    if (url.toLowerCase().startsWith("udp:")) {
                        g.setOption("fifo_size", "5000000");          // survive bursts without dropping packets
                        g.setOption("overrun_nonfatal", "1");
                    }
                    if (url.toLowerCase().endsWith(".sdp")) {
                        g.setFormat("sdp");
                        g.setOption("protocol_whitelist", "file,udp,rtp,rtsp,tcp,crypto,data");
                    }
                }
            }
            // low latency + socket timeout (microseconds) so a dead sender never blocks us (or Stop) forever
            if (!cfg.rtspListen()) {
                g.setOption("fflags", "nobuffer");   // (breaks RTSP listen mode: the stream description arrives by ANNOUNCE)
            }
            g.setOption("flags", "low_delay");
            g.setOption("timeout", "5000000");
            return g;
        }

        private int even(int v) {
            return Math.max(2, v & ~1);
        }

        private String shorten(String m) {
            if (m == null) {
                return "no data";
            }
            return m.length() > 80 ? m.substring(0, 80) + "..." : m;
        }

        private void sleepInterruptibly(long ms) {
            long end = System.currentTimeMillis() + ms;
            while (!cancelled && System.currentTimeMillis() < end) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }
}
