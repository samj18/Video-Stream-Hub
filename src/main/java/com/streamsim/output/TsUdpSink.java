package com.streamsim.output;

import com.streamsim.model.OutputConfig;
import com.streamsim.net.TsUdpOutput;
import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.bytedeco.javacv.Frame;

import java.net.InetAddress;
import java.util.Map;

/** MPEG-TS over UDP datagrams: a "direct URL" stream (udp://@:port) that VLC / ffplay / this app open without an SDP. */
final class TsUdpSink implements OutputSink {

    private final OutputConfig cfg;
    private TsUdpOutput udp;
    private FFmpegFrameRecorder recorder;
    private String encoderName = "?";
    private String url;
    private int width;
    private int height;
    private long frames;
    private long lastFrames;
    private long lastBytes;

    TsUdpSink(OutputConfig cfg) {
        this.cfg = cfg;
    }

    @Override
    public void open(int w, int h, int fps) throws Exception {
        width = w;
        height = h;
        InetAddress dest = InetAddress.getByName(cfg.host());
        udp = new TsUdpOutput(dest, cfg.port(), 16);
        Encoders.EncoderChoice enc = Encoders.open(() -> new FFmpegFrameRecorder(udp, w, h, 0), "mpegts",
                cfg.encoder(), fps, cfg.bitrateKbps(),
                Map.of("mpegts_flags", "resend_headers"));        // PAT/PMT repeated: receivers can join any time
        recorder = enc.recorder();
        encoderName = enc.name();
        url = "udp://" + (dest.isMulticastAddress() ? "@" + cfg.host() : "@") + ":" + cfg.port();
    }

    @Override
    public void accept(Frame frame, long now) throws Exception {
        recorder.record(frame);
        frames++;
    }

    @Override
    public OutputInfo info(double secs) {
        long b = udp == null ? 0 : udp.bytesSent();
        OutputInfo i = new OutputInfo(cfg.label(), url, null, (frames - lastFrames) / secs,
                (b - lastBytes) * 8 / 1000.0 / secs, 1, encoderName + " " + width + "x" + height, null);
        lastFrames = frames;
        lastBytes = b;
        return i;
    }

    @Override
    public void close() {
        Encoders.stop(recorder);
        if (udp != null) {
            udp.close();
        }
    }
}
