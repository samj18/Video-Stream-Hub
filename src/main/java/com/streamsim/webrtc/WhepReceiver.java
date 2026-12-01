package com.streamsim.webrtc;

import com.streamsim.capture.FramePixels;
import com.streamsim.capture.I420ToArgb;
import dev.onvoid.webrtc.media.video.I420Buffer;
import dev.onvoid.webrtc.media.video.VideoFrameBuffer;
import dev.onvoid.webrtc.client.AudioMode;
import dev.onvoid.webrtc.client.MediaKind;
import dev.onvoid.webrtc.client.Whep;
import dev.onvoid.webrtc.client.WebRtc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * WebRTC receiver (WHEP client). The only receive-side class that touches webrtc-java, so the native
 * library is loaded only when the user actually picks the WebRTC receive mode.
 *
 * <p>Low latency: the webrtc callback thread only <i>copies</i> the decoded planes (about a millisecond) and returns
 * the buffer to the decoder at once. Colour conversion and the consumer run on a separate thread that always takes the
 * newest frame: when it is slower than the video, older frames are dropped instead of queued, so the picture never
 * falls behind the live stream.
 */
public final class WhepReceiver implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(WhepReceiver.class);

    public interface Sink {
        void onFrame(FramePixels frame);
    }

    /** A copy of one decoded I420 frame (strides as delivered). */
    private static final class Planes {
        byte[] y;
        byte[] u;
        byte[] v;
        int strideY;
        int strideU;
        int strideV;
        int width;
        int height;
    }

    private final WebRtc rtc;
    private final Whep.Session session;
    private final Sink sink;
    private final int maxWidth;
    private final Object lock = new Object();
    private final Planes[] pool = {new Planes(), new Planes(), new Planes()};   // being written / waiting / being converted
    private Planes ready;
    private Planes busy;
    private Thread worker;
    private volatile boolean closed;
    private volatile long lastUi;

    private WhepReceiver(WebRtc rtc, Whep.Session session, Sink sink, int maxWidth) {
        this.rtc = rtc;
        this.session = session;
        this.sink = sink;
        this.maxWidth = maxWidth;
    }

    /**
     * Blocks until the WHEP exchange is done and the peer is connected (max ~20 s).
     *
     * @param maxWidth frames wider than this are subsampled for the sink (smaller = less CPU: 960 is plenty for a preview)
     */
    public static WhepReceiver connect(String whepUrl, int maxWidth, Sink sink) throws Exception {
        WebRtc rtc = WebRtc.builder()
                .audio(AudioMode.HEADLESS)
                .errorHandler(t -> log.warn("WebRTC error: {}", t.toString()))
                .build();
        try {
            Whep.Session session = Whep.from(URI.create(whepUrl))
                    .receive(MediaKind.VIDEO)
                    .timeout(Duration.ofSeconds(15))
                    .play(rtc)
                    .get(20, TimeUnit.SECONDS);
            WhepReceiver r = new WhepReceiver(rtc, session, sink, maxWidth);
            r.worker = new Thread(r::convertLoop, "whep-convert");
            r.worker.setDaemon(true);
            r.worker.start();
            // Peer#onTrack also delivers tracks that arrived before the handler was added
            session.peer().onTrack(track -> {
                if (track.isVideo()) {
                    track.asVideo().onFrame(frame -> r.handle(frame.buffer));
                }
            });
            return r;
        } catch (Exception | Error e) {
            try {
                rtc.close();
            } catch (Exception ignored) {
            }
            throw e;
        }
    }

    public static WhepReceiver connect(String whepUrl, Sink sink) throws Exception {
        return connect(whepUrl, 1280, sink);
    }

    /**
     * Called on a webrtc-java thread; the frame is only valid inside the handler, so copy it and give it back.
     *
     * <p>Ownership: the library owns {@code buffer} and releases it itself after this callback. For an I420 frame
     * {@code toI420()} returns that SAME object without taking a reference, so releasing it here would release it twice
     * ("NativeI420Buffer is disposed" and the video stops). Only a buffer that {@code toI420()} newly created
     * (a conversion from another pixel format) belongs to us and is released.
     */
    private void handle(VideoFrameBuffer buffer) {
        I420Buffer i420 = null;
        try {
            long now = System.nanoTime();
            if (closed || now - lastUi < 30_000_000L) {      // max ~33 fps to the consumer
                return;
            }
            i420 = buffer.toI420();
            if (i420 == null) {
                return;
            }
            lastUi = now;
            Planes p = freePlanes();
            p.width = i420.getWidth();
            p.height = i420.getHeight();
            p.strideY = i420.getStrideY();
            p.strideU = i420.getStrideU();
            p.strideV = i420.getStrideV();
            p.y = copy(i420.getDataY(), p.y);
            p.u = copy(i420.getDataU(), p.u);
            p.v = copy(i420.getDataV(), p.v);
            synchronized (lock) {
                ready = p;                                   // replaces a frame the worker has not taken yet (dropped)
                lock.notifyAll();
            }
        } catch (RuntimeException e) {
            log.debug("frame dropped: {}", e.toString());
        } finally {
            if (i420 != null && i420 != buffer) {
                try {
                    i420.release();
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    private Planes freePlanes() {
        synchronized (lock) {
            for (Planes p : pool) {
                if (p != ready && p != busy) {
                    return p;
                }
            }
        }
        throw new IllegalStateException("no free frame buffer");      // cannot happen: 3 buffers, at most 2 in use
    }

    private static byte[] copy(ByteBuffer src, byte[] dst) {
        ByteBuffer s = src.duplicate();
        s.rewind();
        int n = s.remaining();
        byte[] out = dst != null && dst.length >= n ? dst : new byte[n];
        s.get(out, 0, n);
        return out;
    }

    /** Converts the newest copied frame and hands it to the sink; frames that pile up meanwhile are skipped. */
    private void convertLoop() {
        while (true) {
            Planes p;
            synchronized (lock) {
                while (ready == null && !closed) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (closed) {
                    return;
                }
                busy = ready;
                ready = null;
                p = busy;
            }
            try {
                sink.onFrame(I420ToArgb.convert(
                        ByteBuffer.wrap(p.y), p.strideY, ByteBuffer.wrap(p.u), p.strideU,
                        ByteBuffer.wrap(p.v), p.strideV, p.width, p.height, maxWidth));
            } catch (RuntimeException e) {
                log.debug("frame dropped: {}", e.toString());
            } finally {
                synchronized (lock) {
                    busy = null;
                }
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        synchronized (lock) {
            lock.notifyAll();
        }
        try {
            session.close();          // sends the WHEP DELETE and closes the peer
        } catch (Exception e) {
            log.debug("session close: {}", e.toString());
        }
        try {
            rtc.close();
        } catch (Exception e) {
            log.debug("webrtc close: {}", e.toString());
        }
        if (worker != null) {
            try {
                worker.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
