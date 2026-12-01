package com.streamsim.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * One tiny HTTP server (JDK built-in, no extra dependency) on one IP and port. Any number of streams can be
 * mounted on it, each under its own single-name path, so one address serves several different URLs:
 * <ul>
 *   <li><b>file</b> at {@code /<path>}: a video file with HTTP Range support (206 partial content)</li>
 *   <li><b>HLS</b> at {@code /<path>/index.m3u8} (+ segments), viewer page at {@code /<path>/}</li>
 *   <li><b>WebRTC</b>: WHEP {@code POST /<path>/whep}, viewer page at {@code /<path>}</li>
 * </ul>
 * {@code /} lists what is mounted (or shows the page directly when there is exactly one WebRTC / HLS stream).
 */
public final class HttpMediaServer implements AutoCloseable {

    /** One mounted stream with its own traffic counters. */
    public static final class Mount {
        enum Kind { FILE, HLS, WEBRTC }

        final Kind kind;
        final String path;
        final Path file;
        final Path dir;
        final WebRtcAnswerer answerer;
        private final AtomicLong bytes = new AtomicLong();
        private final AtomicInteger active = new AtomicInteger();
        private final RangeFileResponder ranges = new RangeFileResponder(bytes);

        private Mount(Kind kind, String path, Path file, Path dir, WebRtcAnswerer answerer) {
            this.kind = kind;
            this.path = path;
            this.file = file;
            this.dir = dir;
            this.answerer = answerer;
        }

        public long bytesServed() {
            return bytes.get();
        }

        public int activeRequests() {
            return active.get();
        }

        public int viewers() {
            return answerer == null ? 0 : answerer.viewerCount();
        }
    }

    private final HttpServer server;
    private final ExecutorService pool;
    private final Map<String, Mount> mounts = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    public HttpMediaServer(InetAddress bind, int port) throws IOException {
        this.server = HttpServer.create(new InetSocketAddress(bind, port), 64);
        this.pool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "http-media");
            t.setDaemon(true);
            return t;
        });
        this.server.setExecutor(pool);
        this.server.createContext("/", this::route);
    }

    /** Serves this file at /path with Range support. */
    public Mount mountFile(String path, Path f) {
        return add(new Mount(Mount.Kind.FILE, path, f, null, null));
    }

    /** Serves the HLS playlist and segments written into this directory at /path/. */
    public Mount mountHls(String path, Path dir) {
        return add(new Mount(Mount.Kind.HLS, path, null, dir, null));
    }

    /** Enables the WHEP endpoint /path/whep and the browser viewer page at /path. */
    public Mount mountWebRtc(String path, WebRtcAnswerer answerer) {
        return add(new Mount(Mount.Kind.WEBRTC, path, null, null, answerer));
    }

    private Mount add(Mount m) {
        if (!m.path.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("Not a valid path: " + m.path);
        }
        if (mounts.putIfAbsent(m.path, m) != null) {
            throw new IllegalStateException("URL path /" + m.path + " is already published on this port");
        }
        return m;
    }

    public void unmount(Mount m) {
        mounts.remove(m.path, m);
    }

    public boolean isEmpty() {
        return mounts.isEmpty();
    }

    public void start() {
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
        pool.shutdownNow();
    }

    // ---------------------------------------------------------------------------------------------

    private void route(HttpExchange ex) throws IOException {
        Mount counted = null;
        try {
            // CORS: lets a page from another origin use the file (<video>, fetch with Range) and WHEP
            var h = ex.getResponseHeaders();
            h.set("Access-Control-Allow-Origin", "*");
            h.set("Access-Control-Allow-Methods", "GET, HEAD, POST, DELETE, OPTIONS");
            h.set("Access-Control-Allow-Headers", "Range, If-Range, Content-Type");
            h.set("Access-Control-Expose-Headers", "Content-Range, Content-Length, Accept-Ranges, Location");
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();

            if (method.equals("OPTIONS")) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            if (path.equals("/") || path.equals("/index.html")) {
                rootPage(ex, method);
                return;
            }
            String rest = path.substring(1);
            int slash = rest.indexOf('/');
            String seg = slash < 0 ? rest : rest.substring(0, slash);
            String tail = slash < 0 ? "" : rest.substring(slash + 1);
            Mount m = mounts.get(seg);
            if (m == null) {
                text(ex, 404, "Not found: /" + seg);
                return;
            }
            counted = m;
            m.active.incrementAndGet();
            switch (m.kind) {
                case FILE -> {
                    if (tail.isEmpty()) {
                        if (!Files.isReadable(m.file)) {
                            text(ex, 404, "File not found: " + m.file);
                        } else {
                            m.ranges.serve(ex, m.file);
                        }
                    } else if (tail.equals("player")) {
                        html(ex, method, Pages.file(m.path));
                    } else {
                        text(ex, 404, "Not found");
                    }
                }
                case HLS -> {
                    if (tail.isEmpty() || tail.equals("index.html")) {
                        html(ex, method, Pages.hls(m.path));
                    } else {
                        hls(ex, method, m, tail);
                    }
                }
                case WEBRTC -> {
                    if (tail.isEmpty() || tail.equals("index.html")) {
                        html(ex, method, Pages.webrtc(m.path));
                    } else if (tail.equals("whep") || tail.startsWith("whep/")) {
                        whep(ex, method, m, tail);
                    } else {
                        text(ex, 404, "Not found");
                    }
                }
            }
        } catch (RuntimeException e) {
            try {
                text(ex, 500, "Internal error: " + e);
            } catch (IOException ignored) {
            }
        } finally {
            if (counted != null) {
                counted.active.decrementAndGet();
            }
            ex.close();
        }
    }

    /** "/": the page itself when only one WebRTC / HLS stream is mounted, otherwise a list of everything. */
    private void rootPage(HttpExchange ex, String method) throws IOException {
        List<Mount> all = new ArrayList<>(mounts.values());
        if (all.isEmpty()) {
            text(ex, 404, "Nothing is being published");
            return;
        }
        if (all.size() == 1 && all.get(0).kind == Mount.Kind.WEBRTC) {
            html(ex, method, Pages.webrtc(all.get(0).path));
        } else if (all.size() == 1 && all.get(0).kind == Mount.Kind.HLS) {
            html(ex, method, Pages.hls(all.get(0).path));
        } else {
            all.sort((a, b) -> a.path.compareTo(b.path));
            List<Pages.MountView> view = new ArrayList<>();
            for (Mount m : all) {
                view.add(new Pages.MountView(m.path, m.kind.name()));
            }
            html(ex, method, Pages.directory(view));
        }
    }

    private static void html(HttpExchange ex, String method, String page) throws IOException {
        byte[] b = page.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        ex.sendResponseHeaders(200, method.equals("HEAD") ? -1 : b.length);
        if (!method.equals("HEAD")) {
            ex.getResponseBody().write(b);
        }
    }

    /** HLS: playlist + .ts / .m4s segments from the working directory; never cached (the playlist changes every segment). */
    private void hls(HttpExchange ex, String method, Mount m, String name) throws IOException {
        if (!method.equals("GET") && !method.equals("HEAD")) {
            ex.getResponseHeaders().set("Allow", "GET, HEAD, OPTIONS");
            ex.sendResponseHeaders(405, -1);
            return;
        }
        // only plain file names inside the HLS directory (no path traversal)
        if (name.isEmpty() || name.contains("/") || name.contains("\\") || name.contains("..")) {
            text(ex, 404, "Not found");
            return;
        }
        Path f = m.dir.resolve(name);
        if (!Files.isRegularFile(f)) {
            text(ex, 404, "Not ready yet: " + name);
            return;
        }
        String lower = name.toLowerCase();
        String type = lower.endsWith(".m3u8") ? "application/vnd.apple.mpegurl"
                : lower.endsWith(".ts") ? "video/mp2t"
                : lower.endsWith(".m4s") || lower.endsWith(".mp4") ? "video/mp4" : "application/octet-stream";
        byte[] data;
        try {
            data = Files.readAllBytes(f);
        } catch (IOException e) {                    // segment deleted while we were reading it
            text(ex, 404, "Gone: " + name);
            return;
        }
        var h = ex.getResponseHeaders();
        h.set("Content-Type", type);
        h.set("Cache-Control", "no-cache, no-store");
        ex.sendResponseHeaders(200, method.equals("HEAD") ? -1 : data.length);
        if (!method.equals("HEAD")) {
            ex.getResponseBody().write(data);
            m.bytes.addAndGet(data.length);
        }
    }

    /** WHEP (WebRTC-HTTP Egress Protocol): POST an SDP offer, get 201 + SDP answer. */
    private void whep(HttpExchange ex, String method, Mount m, String tail) throws IOException {
        if (method.equals("DELETE")) {            // viewer left; the peer is cleaned up by its connection state
            ex.sendResponseHeaders(200, -1);
            return;
        }
        if (!method.equals("POST") || !tail.equals("whep")) {
            ex.getResponseHeaders().set("Allow", "POST, DELETE, OPTIONS");
            ex.sendResponseHeaders(405, -1);
            return;
        }
        String offer = new String(ex.getRequestBody().readNBytes(256 * 1024), StandardCharsets.UTF_8);
        if (offer.isBlank() || !offer.startsWith("v=0")) {
            text(ex, 400, "Body must be an SDP offer (Content-Type: application/sdp)");
            return;
        }
        try {
            String answer = m.answerer.answer(offer);
            byte[] body = answer.getBytes(StandardCharsets.UTF_8);
            var h = ex.getResponseHeaders();
            h.set("Content-Type", "application/sdp");
            String host = ex.getRequestHeaders().getFirst("Host");
            String id = "/" + m.path + "/whep/" + Long.toHexString(random.nextLong() & 0xFFFFFFFFFFFFL);
            h.set("Location", host == null ? id : "http://" + host + id);
            ex.sendResponseHeaders(201, body.length);
            ex.getResponseBody().write(body);
        } catch (Exception e) {
            text(ex, 500, "WebRTC negotiation failed: " + e.getMessage());
        }
    }

    private static void text(HttpExchange ex, int code, String msg) throws IOException {
        byte[] b = msg.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        ex.sendResponseHeaders(code, b.length);
        ex.getResponseBody().write(b);
    }
}
