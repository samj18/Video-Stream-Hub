package com.streamsim.model;

/**
 * One claim on a TCP listening port of this PC. Several claims may share a port when they are the same kind of
 * server on the same address and have different paths (rtsp://ip:8554/cam1 and rtsp://ip:8554/cam2).
 *
 * @param kind RTSP, HTTP (WebRTC / HLS / HTTP file share one web server) or LISTEN (exclusive)
 * @param path the URL path that tells the streams apart (without slashes at the ends); "" for LISTEN
 */
public record TcpUse(int port, String kind, String host, String path) {
    public static final String RTSP = "RTSP";
    public static final String HTTP = "HTTP";
    public static final String LISTEN = "LISTEN";
}
