package com.streamsim.model;

public enum OutputProtocol {
    RTSP("RTSP server (clients connect to me)"),
    RTP("RTP push (I send to IP:port)"),
    UDP("UDP direct URL (MPEG-TS, udp://ip:port)"),
    HLS("HLS (http://ip:port/path/index.m3u8)"),
    WEBRTC("WebRTC (browser viewer, WHEP)"),
    HTTP("HTTP file server (Range requests)");

    private final String label;

    OutputProtocol(String label) {
        this.label = label;
    }

    /** True when the output has a URL path (the others just send to an IP and port). */
    public boolean usesPath() {
        return this == RTSP || this == WEBRTC || this == HLS || this == HTTP;
    }

    /** The path suggested for a new output; {@code rtspDefault} comes from the application settings. */
    public static String defaultPath(OutputProtocol p, String rtspDefault) {
        return switch (p) {
            case RTSP -> rtspDefault;
            case WEBRTC -> "webrtc";
            case HLS -> "hls";
            case HTTP -> "video";
            default -> "";
        };
    }

    @Override
    public String toString() {
        return label;
    }
}
