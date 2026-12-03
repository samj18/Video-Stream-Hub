package com.streamsim.output;

import com.streamsim.model.OutputConfig;
import com.streamsim.model.OutputProtocol;
import com.streamsim.net.H264RtpStream;
import com.streamsim.net.RtspServer;
import com.streamsim.net.SdpBuilder;
import com.streamsim.net.UdpRtpOutput;
import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.bytedeco.javacv.Frame;

import java.net.InetAddress;
import java.util.Map;

/** H.264 over RTP: either an RTSP server (clients pull) or plain RTP pushed to a destination address. */
final class RtpSink implements OutputSink {

    private final OutputConfig cfg;
    private final OutputContext ctx;
    private final boolean rtspMode;

    private H264RtpStream stream;
    private RtspServer rtsp;
    private UdpRtpOutput udp;
    private FFmpegFrameRecorder recorder;
    private Encoders.AuCollector collector;
    private String encoderName = "?";
    private long clockBase;
    private long rtpBase;
    private volatile String sdp;
    private volatile String url;
    private int width;
    private int height;
    private long lastFrames;
    private long lastBytes;

    RtpSink(OutputConfig cfg, OutputContext ctx) {
        this.cfg = cfg;
        this.ctx = ctx;
        this.rtspMode = cfg.protocol() == OutputProtocol.RTSP;
    }

    @Override
    public void open(int w, int h, int fps) throws Exception {
        width = w;
        height = h;
        stream = new H264RtpStream(ctx.props().rtpMaxPayload());
        collector = new Encoders.AuCollector();
        Encoders.EncoderChoice enc = Encoders.open(() -> new FFmpegFrameRecorder(collector, w, h, 0), "h264",
                cfg.encoder(), fps, cfg.bitrateKbps(), Map.of());
        recorder = enc.recorder();
        encoderName = enc.name();
        if (rtspMode) {
            rtsp = ctx.servers().rtsp(InetAddress.getByName(ctx.bindFor(cfg)), cfg.port());   // shared with other outputs on this port
            try {
                rtsp.addStream(cfg.path(), stream);
            } catch (RuntimeException e) {
                ctx.servers().release(rtsp);
                rtsp = null;
                throw e;
            }
            url = "rtsp://" + ctx.shownHost(cfg.host()) + ":" + cfg.port() + "/" + OutputConfig.cleanPath(cfg.path());
        } else {
            udp = new UdpRtpOutput(InetAddress.getByName(cfg.host()), cfg.port());
            stream.addOutput(udp);
            url = "rtp://" + cfg.host() + ":" + cfg.port() + "  (open the SDP below in VLC)";
        }
        clockBase = System.nanoTime();
        rtpBase = (long) (Math.random() * 0x7FFFFFFFL);
    }

    @Override
    public void accept(Frame frame, long now) throws Exception {
        long ts90k = rtpBase + (now - clockBase) * 9L / 100_000L;
        recorder.record(frame);
        byte[] au = collector.take();
        if (au != null) {
            stream.submitAccessUnit(au, au.length, ts90k);
            if (!rtspMode && sdp == null) {
                sdp = SdpBuilder.forRtpPush(cfg.host(), cfg.port(), SdpBuilder.isMulticast(cfg.host()), stream.fmtp());
            }
        }
    }

    @Override
    public OutputInfo info(double secs) {
        long f = stream == null ? 0 : stream.framesSent();
        long b = stream == null ? 0 : stream.bytesSent();
        OutputInfo i = new OutputInfo(cfg.label(), url, sdp, (f - lastFrames) / secs, (b - lastBytes) * 8 / 1000.0 / secs,
                rtsp != null ? rtsp.clientCount(stream) : 1, encoderName + " " + width + "x" + height, null);
        lastFrames = f;
        lastBytes = b;
        return i;
    }

    @Override
    public void close() {
        if (stream != null) {
            stream.closeAllOutputs();
        }
        if (rtsp != null) {
            rtsp.removeStream(cfg.path());
            ctx.servers().release(rtsp);
            rtsp = null;
        }
        if (udp != null) {
            udp.close();
        }
        Encoders.stop(recorder);
    }
}
