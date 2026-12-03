package com.streamsim.service;

import com.streamsim.capture.CaptureSourceFactory;
import com.streamsim.capture.DeviceService;
import com.streamsim.capture.FramePixels;
import com.streamsim.config.StreamSimProperties;
import com.streamsim.model.OutputConfig;
import com.streamsim.model.SenderConfig;
import com.streamsim.model.SourceType;
import com.streamsim.output.OutputContext;
import com.streamsim.output.OutputGroup;
import com.streamsim.output.OutputInfo;
import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.Frame;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;
import java.util.stream.Collectors;
import java.util.concurrent.locks.LockSupport;

/**
 * One sender: ONE source (webcam, desktop or file, opened once) feeding any number of outputs
 * (RTSP, RTP, UDP, HLS, WebRTC, HTTP file) at the same time. Listener callbacks come from the worker thread.
 */
public final class SenderSession {

    private static final Logger log = LoggerFactory.getLogger(SenderSession.class);

    public interface Listener {
        /** Live preview of what is being sent (about 10 fps). */
        void onPreview(FramePixels frame);

        void onStatus(String text);

        /** Once a second: URL, SDP, fps, bitrate and viewers of every output. */
        void onOutputs(List<OutputInfo> outputs);

        /** Always called once when the worker ends. @param error null when stopped normally */
        void onStopped(String error);
    }

    private final String name;
    private final StreamSimProperties props;
    private final DeviceService devices;
    private final SessionManager manager;
    private volatile Worker worker;

    SenderSession(String name, StreamSimProperties props, DeviceService devices, SessionManager manager) {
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

    /** @throws IllegalStateException when already running or a TCP port is taken */
    public synchronized void start(SenderConfig config, Listener listener) {
        if (isRunning()) {
            throw new IllegalStateException(name + " is already running");
        }
        if (config.outputs().isEmpty()) {
            throw new IllegalStateException("Add at least one output.");
        }
        java.util.Map<Integer, String> binds = OutputConfig.bindHosts(config.outputs());
        manager.claimTcp(name, config.outputs().stream().map(o -> o.tcpUse(binds.getOrDefault(o.port(), o.host())))
                .filter(java.util.Objects::nonNull).collect(Collectors.toList()));
        try {
            worker = new Worker(config, listener);
            worker.start();
        } catch (RuntimeException e) {
            manager.releaseTcpPorts(name);
            throw e;
        }
    }

    /** Asynchronous: {@link Listener#onStopped} fires when everything is released. */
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
        private final SenderConfig cfg;
        private final Listener listener;
        private volatile boolean cancelled;

        Worker(SenderConfig cfg, Listener listener) {
            super("sender-" + name);
            setDaemon(true);
            this.cfg = cfg;
            this.listener = listener;
        }

        void cancel() {
            cancelled = true;
        }

        @Override
        public void run() {
            String error = null;
            OutputGroup group = null;
            FFmpegFrameGrabber grabber = null;
            try {
                group = new OutputGroup(cfg.outputs(), new OutputContext(props, devices, cfg.filePath(), manager.servers(),
                        OutputConfig.bindHosts(cfg.outputs())));
                if (!group.hasFrameSinks()) {
                    listener.onStatus("Starting...");
                    group.openFileOutputs();
                    idleLoop(group);
                } else {
                    listener.onStatus("Opening source...");
                    grabber = openGrabber();
                    int w = even(cfg.width() > 0 ? cfg.width() : grabber.getImageWidth());
                    int h = even(cfg.height() > 0 ? cfg.height() : grabber.getImageHeight());
                    int fps = Math.max(1, cfg.fps());
                    listener.onStatus("Starting " + cfg.outputs().size() + " output(s) at " + w + "x" + h + " ...");
                    group.openAll(w, h, fps);
                    listener.onStatus("Streaming " + w + "x" + h + " to " + cfg.outputs().size() + " output(s)");
                    grabLoop(grabber, sourceFps(grabber, fps), group);
                }
            } catch (Throwable t) {
                log.error("Sender {} failed", name, t);
                error = describe(t);
            } finally {
                if (group != null) {
                    group.close();
                }
                closeQuietly(grabber);
                manager.releaseTcpPorts(name);
                listener.onStatus(error == null ? "Stopped" : "Stopped: " + error);
                listener.onStopped(error);
            }
        }

        /** Only the HTTP file output is active: nothing to capture, just keep it up and report. */
        private void idleLoop(OutputGroup group) {
            listener.onStatus("Serving the file (no encoding)");
            long at = System.nanoTime();
            while (!cancelled) {
                sleepInterruptibly(1000);
                long now = System.nanoTime();
                listener.onOutputs(group.sample((now - at) / 1e9));
                at = now;
            }
        }

        /**
         * Grabs frames until cancelled: loops / ends files, paces files in real time, feeds all outputs,
         * emits a ~10 fps preview and the output list every second.
         */
        private void grabLoop(FFmpegFrameGrabber grabber, double sourceFps, OutputGroup group) throws Exception {
            boolean isFile = cfg.source() == SourceType.FILE;
            long frameIntervalNs = (long) (1_000_000_000L / sourceFps);
            long nextDue = System.nanoTime();
            long lastPreview = 0;
            long statsAt = System.nanoTime();

            while (!cancelled) {
                Frame frame = grabber.grabImage();
                if (frame == null || frame.image == null) {
                    if (isFile && cfg.loopFile() && !cancelled) {
                        try {
                            grabber.setTimestamp(0);
                        } catch (Exception e) {
                            grabber.restart();
                        }
                        nextDue = System.nanoTime();
                        continue;
                    }
                    if (isFile) {
                        break;                               // end of file
                    }
                    continue;                                // device hiccup
                }
                if (isFile) {                                // files decode faster than real time
                    nextDue += frameIntervalNs;
                    long wait = nextDue - System.nanoTime();
                    if (wait > 0) {
                        LockSupport.parkNanos(wait);
                    } else if (wait < -500_000_000L) {
                        nextDue = System.nanoTime();
                    }
                }
                long now = System.nanoTime();
                int alive = group.accept(frame, now, msg -> {
                    log.warn(msg);
                    listener.onStatus(msg);
                });
                if (alive == 0) {
                    throw new IOException("All outputs stopped working (see the output list)");
                }

                if (now - lastPreview > 100_000_000L) {
                    lastPreview = now;
                    FramePixels px = FramePixels.from(frame, 960);
                    if (px != null) {
                        listener.onPreview(px);
                    }
                }
                if (now - statsAt >= 1_000_000_000L) {
                    listener.onOutputs(group.sample((now - statsAt) / 1e9));
                    statsAt = now;
                }
            }
        }

        private double sourceFps(FFmpegFrameGrabber grabber, int configuredFps) {
            if (cfg.source() == SourceType.FILE && grabber.getFrameRate() > 1) {
                return grabber.getFrameRate();
            }
            return configuredFps;
        }

        private void sleepInterruptibly(long ms) {
            long end = System.currentTimeMillis() + ms;
            while (!cancelled && System.currentTimeMillis() < end) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }

        /** Tries with framerate/size hints first, then without (some devices reject unsupported modes). */
        private FFmpegFrameGrabber openGrabber() throws Exception {
            Exception first = null;
            for (boolean hints : new boolean[]{true, false}) {
                FFmpegFrameGrabber g = CaptureSourceFactory.create(cfg, hints);
                try {
                    g.start();
                    return g;
                } catch (Exception e) {
                    if (first == null) {
                        first = e;
                    }
                    try {
                        g.release();
                    } catch (Exception ignored) {
                    }
                    if (cfg.source() == SourceType.FILE) {
                        break;                      // hints do not apply to files
                    }
                }
            }
            throw new IOException("Cannot open " + cfg.source() + " source: " + first.getMessage(), first);
        }
    }

    private static void closeQuietly(FFmpegFrameGrabber g) {
        if (g != null) {
            try {
                g.stop();
                g.release();
            } catch (Exception ignored) {
            }
        }
    }

    private static int even(int v) {
        return Math.max(2, v & ~1);
    }

    private static String describe(Throwable t) {
        String m = t.getMessage();
        return m == null || m.isBlank() ? t.getClass().getSimpleName() : m;
    }
}
