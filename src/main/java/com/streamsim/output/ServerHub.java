package com.streamsim.output;

import com.streamsim.net.RtspServer;
import com.streamsim.web.HttpMediaServer;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/**
 * Shares listening servers between outputs: every output that wants an RTSP / HTTP server on the same port
 * gets the SAME server and only adds its own path, so one address can publish several different URLs
 * (rtsp://ip:8554/cam1, rtsp://ip:8554/cam2, http://ip:8080/hls/index.m3u8 ...). A server is opened for its first user
 * and closed after its last one released it. One hub serves the whole application, all senders and receivers.
 */
public final class ServerHub implements AutoCloseable {

    private static final class Shared<T extends AutoCloseable> {
        final T server;
        int users;

        Shared(T server) {
            this.server = server;
        }
    }

    private final Map<String, Shared<RtspServer>> rtsp = new HashMap<>();
    private final Map<String, Shared<HttpMediaServer>> http = new HashMap<>();

    /** One server per TCP port: a second output on the port joins it (the port claim has checked the IPs fit). */
    private static String key(InetAddress bind, int port) {
        return String.valueOf(port);
    }

    /** The RTSP server on this address, opened if needed. Give it back with {@link #release(RtspServer)}. */
    public synchronized RtspServer rtsp(InetAddress bind, int port) throws IOException {
        Shared<RtspServer> s = rtsp.get(key(bind, port));
        if (s == null) {
            RtspServer server = new RtspServer(bind, port);
            server.start();
            s = new Shared<>(server);
            rtsp.put(key(bind, port), s);
        }
        s.users++;
        return s.server;
    }

    public synchronized void release(RtspServer server) {
        release(rtsp, server);
    }

    /** The HTTP server on this address, opened if needed. Give it back with {@link #release(HttpMediaServer)}. */
    public synchronized HttpMediaServer http(InetAddress bind, int port) throws IOException {
        Shared<HttpMediaServer> s = http.get(key(bind, port));
        if (s == null) {
            HttpMediaServer server = new HttpMediaServer(bind, port);
            server.start();
            s = new Shared<>(server);
            http.put(key(bind, port), s);
        }
        s.users++;
        return s.server;
    }

    public synchronized void release(HttpMediaServer server) {
        release(http, server);
    }

    private static <T extends AutoCloseable> void release(Map<String, Shared<T>> map, T server) {
        for (Map.Entry<String, Shared<T>> e : new ArrayList<>(map.entrySet())) {
            Shared<T> s = e.getValue();
            if (s.server == server) {
                if (--s.users <= 0) {
                    map.remove(e.getKey());
                    try {
                        server.close();
                    } catch (Exception ignored) {
                    }
                }
                return;
            }
        }
    }

    @Override
    public synchronized void close() {
        for (Shared<RtspServer> s : rtsp.values()) {
            s.server.close();
        }
        for (Shared<HttpMediaServer> s : http.values()) {
            s.server.close();
        }
        rtsp.clear();
        http.clear();
    }
}
