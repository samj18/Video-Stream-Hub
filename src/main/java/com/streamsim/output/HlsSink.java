package com.streamsim.output;

import com.streamsim.model.OutputConfig;
import com.streamsim.web.HttpMediaServer;
import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.bytedeco.javacv.Frame;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** HLS: 2 s MPEG-TS segments + playlist written to a temp directory and served over HTTP at /path/index.m3u8. */
final class HlsSink implements OutputSink {

    private final OutputConfig cfg;
    private final OutputContext ctx;
    private Path dir;
    private HttpMediaServer http;
    private HttpMediaServer.Mount mount;
    private FFmpegFrameRecorder recorder;
    private String encoderName = "?";
    private String url;
    private int width;
    private int height;
    private long frames;
    private long lastFrames;
    private long lastBytes;

    HlsSink(OutputConfig cfg, OutputContext ctx) {
        this.cfg = cfg;
        this.ctx = ctx;
    }

    @Override
    public void open(int w, int h, int fps) throws Exception {
        width = w;
        height = h;
        dir = Files.createTempDirectory("streamsim-hls-");
        Map<String, String> mux = new LinkedHashMap<>();
        mux.put("hls_time", "2");
        mux.put("hls_list_size", "6");
        mux.put("hls_flags", "delete_segments+independent_segments");
        mux.put("hls_segment_type", "mpegts");
        mux.put("hls_segment_filename", dir.resolve("seg%05d.ts").toString());
        Encoders.EncoderChoice enc = Encoders.open(
                () -> new FFmpegFrameRecorder(dir.resolve("index.m3u8").toString(), w, h, 0), "hls",
                cfg.encoder(), fps, cfg.bitrateKbps(), mux);
        recorder = enc.recorder();
        encoderName = enc.name();
        http = ctx.servers().http(InetAddress.getByName(ctx.bindFor(cfg)), cfg.port());   // shared with other outputs on this port
        try {
            mount = http.mountHls(cfg.path(), dir);
        } catch (RuntimeException e) {
            ctx.servers().release(http);
            http = null;
            throw e;
        }
        url = "http://" + ctx.shownHost(cfg.host()) + ":" + cfg.port() + "/" + cfg.path() + "/index.m3u8";
    }

    @Override
    public void accept(Frame frame, long now) throws Exception {
        recorder.record(frame);
        frames++;
    }

    @Override
    public OutputInfo info(double secs) {
        long b = mount == null ? 0 : mount.bytesServed();
        OutputInfo i = new OutputInfo(cfg.label(), url, null, (frames - lastFrames) / secs,
                (b - lastBytes) * 8 / 1000.0 / secs, mount == null ? 0 : mount.activeRequests(),
                encoderName + " " + width + "x" + height + " (HLS)", null);
        lastFrames = frames;
        lastBytes = b;
        return i;
    }

    @Override
    public void close() {
        Encoders.stop(recorder);
        if (http != null) {
            http.unmount(mount);
            ctx.servers().release(http);
            http = null;
        }
        Encoders.deleteTree(dir);
    }
}
