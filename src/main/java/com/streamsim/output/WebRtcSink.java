package com.streamsim.output;

import com.streamsim.capture.I420Converter;
import com.streamsim.model.OutputConfig;
import com.streamsim.web.HttpMediaServer;
import com.streamsim.webrtc.WebRtcHub;
import org.bytedeco.javacv.Frame;

import java.net.InetAddress;
import java.nio.ByteBuffer;

/** WebRTC to browsers (WHEP): frames are only converted while somebody is watching; libwebrtc does the encoding. */
final class WebRtcSink implements OutputSink {

    private final OutputConfig cfg;
    private final OutputContext ctx;
    private WebRtcHub hub;
    private HttpMediaServer http;
    private HttpMediaServer.Mount mount;
    private byte[] y;
    private byte[] u;
    private byte[] v;
    private int width;
    private int height;
    private String url;
    private long pushed;
    private long lastPushed;

    WebRtcSink(OutputConfig cfg, OutputContext ctx) {
        this.cfg = cfg;
        this.ctx = ctx;
    }

    @Override
    public void open(int w, int h, int fps) throws Exception {
        width = w;
        height = h;
        y = new byte[w * h];
        u = new byte[w * h / 4];
        v = new byte[w * h / 4];
        hub = new WebRtcHub();                              // loads the native WebRTC library
        http = ctx.servers().http(InetAddress.getByName(ctx.bindFor(cfg)), cfg.port());   // shared with other outputs on this port
        try {
            mount = http.mountWebRtc(cfg.path(), hub);
        } catch (RuntimeException e) {
            ctx.servers().release(http);
            http = null;
            throw e;
        }
        url = "http://" + ctx.shownHost(cfg.host()) + ":" + cfg.port() + "/" + cfg.path();
    }

    @Override
    public void accept(Frame frame, long now) {
        if (hub.viewerCount() == 0 || !(frame.image[0] instanceof ByteBuffer bb)) {
            return;                                         // nobody watching: skip the pixel conversion
        }
        I420Converter.convert(bb, frame.imageWidth, frame.imageHeight, frame.imageStride,
                frame.imageChannels, width, height, y, u, v);
        hub.pushI420(y, u, v, width, height);
        pushed++;
    }

    @Override
    public OutputInfo info(double secs) {
        OutputInfo i = new OutputInfo(cfg.label(), url, null, (pushed - lastPushed) / secs, 0,
                hub == null ? 0 : hub.viewerCount(), "WebRTC " + width + "x" + height, null);
        lastPushed = pushed;
        return i;
    }

    @Override
    public void close() {
        if (http != null) {
            http.unmount(mount);
            ctx.servers().release(http);
            http = null;
        }
        if (hub != null) {
            try {
                hub.close();
            } catch (Exception ignored) {
            }
        }
    }
}
