package com.streamsim.model;

/**
 * @param url           RTSP url, or generic url / sdp path
 * @param listenAddress RTP: local address (0.0.0.0 or a multicast group such as 239.255.0.1)
 * @param port          RTP: local UDP port
 * @param rtspTcp       RTSP: use TCP interleaved transport instead of UDP
 * @param rtspListen    RTSP: do not pull; act as the RTSP server and wait for a sender (e.g. ffmpeg -f rtsp) to
 *                      push to {@code url}
 * @param autoReconnect retry when the stream is not available yet / drops
 * @param relay         outputs that re-send the received video (decoded, re-encoded); empty = just display
 */
public record ReceiveConfig(
        ReceiveProtocol protocol,
        String url,
        String listenAddress,
        int port,
        boolean rtspTcp,
        boolean rtspListen,
        boolean autoReconnect,
        java.util.List<OutputConfig> relay) {
}

