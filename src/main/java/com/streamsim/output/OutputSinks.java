package com.streamsim.output;

import com.streamsim.model.OutputConfig;

/** Creates the sink for an output configuration. */
public final class OutputSinks {

    private OutputSinks() {
    }

    public static OutputSink create(OutputConfig cfg, OutputContext ctx) {
        return switch (cfg.protocol()) {
            case RTSP, RTP -> new RtpSink(cfg, ctx);
            case UDP -> new TsUdpSink(cfg);
            case HLS -> new HlsSink(cfg, ctx);
            case WEBRTC -> new WebRtcSink(cfg, ctx);
            case HTTP -> new HttpFileSink(cfg, ctx);
        };
    }
}
