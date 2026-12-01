package com.streamsim.model;

/**
 * One output of a sender (or of a receiver that re-sends what it receives).
 *
 * @param host        RTSP / WebRTC / HTTP / HLS: local address to bind (0.0.0.0 = all); RTP / UDP: destination IP (unicast or multicast)
 * @param port        RTSP / WebRTC / HTTP / HLS: TCP port to listen on; RTP / UDP: destination UDP port
 * @param path        URL path on that port: RTSP rtsp://ip:port/path, WebRTC http://ip:port/path, HLS http://ip:port/path/index.m3u8,
 *                    HTTP file http://ip:port/path ("" for RTP / UDP)
 * @param encoder     video encoder (RTSP / RTP: H.264 only; ignored by HTTP and WebRTC)
 * @param bitrateKbps target bitrate (ignored by HTTP and WebRTC)
 */
public record OutputConfig(
        OutputProtocol protocol,
        String host,
        int port,
        String path,
        VideoEncoder encoder,
        int bitrateKbps) {

    /** True when this output opens a TCP listening port on this PC (so it can clash with other outputs). */
    public boolean listensOnTcp() {
        return switch (protocol) {
            case RTSP, WEBRTC, HTTP, HLS -> true;
            case RTP, UDP -> false;
        };
    }

    /** The claim this output puts on a TCP port, or null for RTP / UDP (they only send). */
    public TcpUse tcpUse() {
        return switch (protocol) {
            case RTSP -> new TcpUse(port, TcpUse.RTSP, host, path);
            case WEBRTC, HLS, HTTP -> new TcpUse(port, TcpUse.HTTP, host, path);
            case RTP, UDP -> null;
        };
    }

    /** Trims blanks and slashes at both ends ("/live/" becomes "live"). */
    public static String cleanPath(String raw) {
        String p = raw == null ? "" : raw.trim();
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    /** @return a message for the user when the path is not usable for this protocol, else null */
    public static String pathError(OutputProtocol protocol, String path) {
        if (path.isEmpty()) {
            return "Enter a path for the " + protocol.name() + " output (for example "
                    + OutputProtocol.defaultPath(protocol, "live") + ").";
        }
        if (protocol == OutputProtocol.RTSP) {
            return path.matches("[A-Za-z0-9._~-]+(/[A-Za-z0-9._~-]+)*") ? null
                    : "The RTSP path may only contain letters, digits and . _ ~ - (and / between parts): " + path;
        }
        return path.matches("[A-Za-z0-9._-]{1,64}") ? null
                : "The " + protocol.name() + " path is a single name of letters, digits and . _ - : " + path;
    }

    /** Short name for status lines, e.g. "RTSP :8554". */
    public String label() {
        return protocol.name() + " :" + port;
    }
}
