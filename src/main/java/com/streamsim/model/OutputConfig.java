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
        return tcpUse(host);
    }

    /** Same, for the IP the server is really opened on (see {@link #bindHosts}). */
    public TcpUse tcpUse(String bindHost) {
        return switch (protocol) {
            case RTSP -> new TcpUse(port, TcpUse.RTSP, bindHost, path);
            case WEBRTC, HLS, HTTP -> new TcpUse(port, TcpUse.HTTP, bindHost, path);
            case RTP, UDP -> null;
        };
    }

    /**
     * The IP each shared TCP port is opened on. Outputs that share a port share ONE server, so they need one IP:
     * when one asks for 0.0.0.0 (all network cards) and another for a single IP (127.0.0.1), the server opens on
     * 0.0.0.0, which also answers on 127.0.0.1. Ports whose outputs name different single IPs are left out (the
     * port claim then reports the clash). Address shown to the user stays what each output chose.
     */
    public static java.util.Map<Integer, String> bindHosts(java.util.List<OutputConfig> outputs) {
        java.util.Map<Integer, java.util.Set<String>> hosts = new java.util.HashMap<>();
        for (OutputConfig o : outputs) {
            if (o.tcpUse() != null) {
                hosts.computeIfAbsent(o.port(), k -> new java.util.TreeSet<>()).add(o.host());
            }
        }
        java.util.Map<Integer, String> result = new java.util.HashMap<>();
        hosts.forEach((port, set) -> {
            if (set.size() == 1) {
                result.put(port, set.iterator().next());
            } else if (set.contains("0.0.0.0")) {
                result.put(port, "0.0.0.0");
            }
        });
        return result;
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
