package com.streamsim.output;

import org.bytedeco.javacv.Frame;

/**
 * One way of sending video out (RTSP, RTP, UDP, HLS, WebRTC, HTTP file). A sink is created from its
 * {@link com.streamsim.model.OutputConfig}, opened once the frame size is known, then fed every frame
 * from the single worker thread of its session. Implementations need not be thread-safe, except {@link #info}
 * which is only called from the same worker thread as well.
 */
public interface OutputSink extends AutoCloseable {

    /** False for outputs that do not look at frames (HTTP Range serves the file as is). */
    default boolean needsFrames() {
        return true;
    }

    /** Starts servers / the encoder. Frames are {@code width x height}; {@code fps} is the nominal frame rate. */
    void open(int width, int height, int fps) throws Exception;

    /** Encodes / forwards one BGR (or gray) frame. The frame is only valid during the call: do not keep it. */
    void accept(Frame frame, long nowNanos) throws Exception;

    /** Statistics since the previous call. */
    OutputInfo info(double secondsSinceLast);

    /** Releases everything; safe to call when {@link #open} failed half way or was never called. */
    @Override
    void close();
}
