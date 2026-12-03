package com.streamsim.service;

import com.streamsim.capture.DeviceService;
import com.streamsim.config.StreamSimProperties;
import com.streamsim.model.TcpUse;
import com.streamsim.output.ServerHub;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Creates the sender and receiver sessions (any number of each) and keeps them from fighting over TCP ports:
 * two outputs of this app can not both listen on 8080, so the second Start gets a clear message instead of
 * a cryptic "address already in use".
 */
@Service
public class SessionManager {

    private final StreamSimProperties props;
    private final DeviceService devices;
    private final List<SenderSession> senders = new CopyOnWriteArrayList<>();
    private final List<ReceiverSession> receivers = new CopyOnWriteArrayList<>();
    private final Map<Integer, PortUse> tcpPorts = new HashMap<>();
    private final ServerHub servers = new ServerHub();

    /** Who uses a TCP port: one kind of server on one IP, with the path each user publishes. */
    private static final class PortUse {
        final String kind;
        String host;
        final Map<String, String> paths = new HashMap<>();     // path -> owner

        PortUse(String kind, String host) {
            this.kind = kind;
            this.host = host;
        }

        String describe() {
            return switch (kind) {
                case TcpUse.RTSP -> "an RTSP server";
                case TcpUse.HTTP -> "a web server (WebRTC / HLS / HTTP file)";
                default -> "the RTSP listener";
            };
        }
    }

    public SessionManager(StreamSimProperties props, DeviceService devices) {
        this.props = props;
        this.devices = devices;
    }

    public SenderSession newSender(String name) {
        SenderSession s = new SenderSession(name, props, devices, this);
        senders.add(s);
        return s;
    }

    public ReceiverSession newReceiver(String name) {
        ReceiverSession r = new ReceiverSession(name, props, devices, this);
        receivers.add(r);
        return r;
    }

    /** Stops the session (if running) and forgets it. */
    public void remove(SenderSession s) {
        s.stop();
        senders.remove(s);
    }

    public void remove(ReceiverSession r) {
        r.stop();
        receivers.remove(r);
    }

    /**
     * Reserves TCP ports for a session, all or nothing. A port can be shared by several outputs when they are the same
     * kind of server on the same IP and use different paths (rtsp://ip:8554/cam1 and /cam2); everything else clashes.
     *
     * @throws IllegalStateException with a message for the user when two claims clash
     */
    synchronized void claimTcp(String owner, Collection<TcpUse> uses) {
        Map<Integer, PortUse> next = new HashMap<>();
        for (Map.Entry<Integer, PortUse> e : tcpPorts.entrySet()) {       // everybody else's claims
            PortUse copy = new PortUse(e.getValue().kind, e.getValue().host);
            e.getValue().paths.forEach((path, who) -> {
                if (!who.equals(owner)) {
                    copy.paths.put(path, who);
                }
            });
            if (!copy.paths.isEmpty()) {
                next.put(e.getKey(), copy);
            }
        }
        for (TcpUse u : uses) {
            PortUse pu = next.get(u.port());
            if (pu == null) {
                pu = new PortUse(u.kind(), u.host());
                next.put(u.port(), pu);
            } else if (!pu.kind.equals(u.kind()) || TcpUse.LISTEN.equals(u.kind())) {
                throw new IllegalStateException("TCP port " + u.port() + " is already used by " + pu.describe() + " ("
                        + String.join(", ", new java.util.TreeSet<>(pu.paths.values())) + "). Choose another port.");
            } else if (!pu.host.equals(u.host()) && !"0.0.0.0".equals(pu.host)) {
                // an already open 0.0.0.0 server also answers on any single IP; a narrower one cannot be widened
                if ("0.0.0.0".equals(u.host()) && pu.paths.values().stream().allMatch(owner::equals)) {
                    pu.host = u.host();                           // opened by this very request: just open it wide
                } else {
                    String who = String.join(", ", new java.util.TreeSet<>(pu.paths.values()));
                    throw new IllegalStateException("TCP port " + u.port() + " is already open only on " + pu.host + " by " + who
                            + ". Set the Bind IP of this output to " + pu.host + " as well, stop " + who
                            + ", or choose another port.");
                }
            }
            String other = pu.paths.putIfAbsent(u.path(), owner);
            if (other != null) {
                String url = u.path().isEmpty() ? "" : " and path \"" + u.path() + "\"";
                throw new IllegalStateException(other.equals(owner)
                        ? "Two outputs of " + owner + " use port " + u.port() + url + ". Give each output its own path (or port)."
                        : "Port " + u.port() + url + " is already used by " + other + ". Change the path (or the port).");
            }
        }
        tcpPorts.clear();
        tcpPorts.putAll(next);
    }

    synchronized void releaseTcpPorts(String owner) {
        for (PortUse pu : tcpPorts.values()) {
            pu.paths.values().removeIf(owner::equals);
        }
        tcpPorts.values().removeIf(pu -> pu.paths.isEmpty());
    }

    /** The RTSP / HTTP servers shared by all senders and receivers. */
    public ServerHub servers() {
        return servers;
    }

    @PreDestroy
    void shutdown() {
        for (SenderSession s : senders) {
            s.stop();
        }
        for (ReceiverSession r : receivers) {
            r.stop();
        }
        for (SenderSession s : senders) {
            s.join(3000);
        }
        for (ReceiverSession r : receivers) {
            r.join(3000);
        }
        servers.close();
    }
}
