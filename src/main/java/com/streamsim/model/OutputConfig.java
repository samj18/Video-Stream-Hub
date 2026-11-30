package com.streamsim.model;

/**
 * One output of a sender (or of a receiver that re-sends what it receives).
 *
 * @param host        RTSP / WebRTC / HTTP / HLS: local address to bind (0.0.0.0 = all); RTP / UDP: destination IP (unicast or multicast)
 * @param port        RTSP / WebRTC / HTTP / HLS: TCP port to listen on; RTP / UDP: destination UDP port
 * @param rtspPath    RTSP mount point, e.g. "live"
 * @param encoder     video encoder (RTSP / RTP: H.264 only; ignored by HTTP and WebRTC)
 * @param bitrateKbps target bitrate (ignored by HTTP and WebRTC)
 */
public record OutputConfig(
        OutputProtocol protocol,
        String host,
        int port,
        String rtspPath,
        VideoEncoder encoder,
        int bitrateKbps) {

    /** True when this output opens a TCP listening port on this PC (so it can clash with other outputs). */
    public boolean listensOnTcp() {
        return switch (protocol) {
            case RTSP, WEBRTC, HTTP, HLS -> true;
            case RTP, UDP -> false;
        };
    }

    /** Short name for status lines, e.g. "RTSP :8554". */
    public String label() {
        return protocol.name() + " :" + port;
    }
}
