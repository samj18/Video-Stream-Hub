package com.streamsim.service;

import com.streamsim.capture.DeviceService;
import com.streamsim.config.StreamSimProperties;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private final Map<Integer, String> tcpPorts = new HashMap<>();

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
     * Reserves TCP ports for a session, all or nothing.
     *
     * @throws IllegalStateException when a port is used twice in this request or by another running session
     */
    synchronized void claimTcpPorts(String owner, Collection<Integer> ports) {
        Set<Integer> seen = new HashSet<>();
        for (int p : ports) {
            if (!seen.add(p)) {
                throw new IllegalStateException("Two outputs of " + owner + " use TCP port " + p
                        + ". Give each output its own port.");
            }
            String other = tcpPorts.get(p);
            if (other != null && !other.equals(owner)) {
                throw new IllegalStateException("TCP port " + p + " is already used by " + other
                        + ". Choose another port.");
            }
        }
        for (int p : seen) {
            tcpPorts.put(p, owner);
        }
    }

    synchronized void releaseTcpPorts(String owner) {
        tcpPorts.values().removeIf(owner::equals);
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
    }
}
