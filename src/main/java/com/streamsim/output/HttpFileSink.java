package com.streamsim.output;

import com.streamsim.model.OutputConfig;
import com.streamsim.web.HttpMediaServer;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;

import org.bytedeco.javacv.Frame;

/** The sender's video file served as is (no re-encoding) with HTTP Range support at /path (default /video). */
final class HttpFileSink implements OutputSink {

    private final OutputConfig cfg;
    private final OutputContext ctx;
    private HttpMediaServer http;
    private HttpMediaServer.Mount mount;
    private String url;
    private long lastBytes;

    HttpFileSink(OutputConfig cfg, OutputContext ctx) {
        this.cfg = cfg;
        this.ctx = ctx;
    }

    @Override
    public boolean needsFrames() {
        return false;
    }

    @Override
    public void open(int w, int h, int fps) throws Exception {
        String f = ctx.filePath();
        if (f == null || f.isBlank() || f.matches("(?i)^[a-z][a-z0-9+.-]*://.*")) {
            throw new IOException("HTTP output serves a local video file: choose Source = Video file and browse to a file.");
        }
        Path file = Path.of(f.trim());
        if (!Files.isRegularFile(file)) {
            throw new IOException("HTTP output needs a local file (not a URL): " + file);
        }
        http = ctx.servers().http(InetAddress.getByName(ctx.bindFor(cfg)), cfg.port());   // shared with other outputs on this port
        try {
            mount = http.mountFile(cfg.path(), file);
        } catch (RuntimeException e) {
            ctx.servers().release(http);
            http = null;
            throw e;
        }
        url = "http://" + ctx.shownHost(cfg.host()) + ":" + cfg.port() + "/" + cfg.path();
    }

    @Override
    public void accept(Frame frame, long now) {
        // nothing to do: the file is served byte for byte
    }

    @Override
    public OutputInfo info(double secs) {
        long b = mount == null ? 0 : mount.bytesServed();
        OutputInfo i = new OutputInfo(cfg.label(), url, null, 0, (b - lastBytes) * 8 / 1000.0 / secs,
                mount == null ? 0 : mount.activeRequests(), "HTTP Range", null);
        lastBytes = b;
        return i;
    }

    @Override
    public void close() {
        if (http != null) {
            http.unmount(mount);
            ctx.servers().release(http);
            http = null;
        }
    }
}
