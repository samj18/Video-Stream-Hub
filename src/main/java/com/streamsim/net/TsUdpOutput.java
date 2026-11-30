package com.streamsim.net;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Sends an MPEG-TS byte stream as UDP datagrams (what {@code udp://ip:port} means in VLC / ffplay).
 * Datagrams carry whole 188-byte TS packets only (7 per datagram = 1316 bytes, the usual MTU-safe size); a
 * trailing partial packet is held back until the next write, so a receiver never sees a split packet.
 */
public final class TsUdpOutput extends OutputStream {

    private static final Logger log = LoggerFactory.getLogger(TsUdpOutput.class);
    static final int TS_PACKET = 188;
    static final int MAX_DATAGRAM = 7 * TS_PACKET;

    private final DatagramSocket socket;
    private final InetAddress dest;
    private final int port;
    private final byte[] buf = new byte[MAX_DATAGRAM * 8];
    private int len;
    private final AtomicLong bytesSent = new AtomicLong();
    private boolean errorLogged;

    public TsUdpOutput(InetAddress dest, int port, int multicastTtl) throws IOException {
        this.dest = dest;
        this.port = port;
        if (dest.isMulticastAddress()) {
            MulticastSocket ms = new MulticastSocket();
            ms.setTimeToLive(multicastTtl);
            this.socket = ms;
        } else {
            this.socket = new DatagramSocket();
        }
    }

    public long bytesSent() {
        return bytesSent.get();
    }

    @Override
    public synchronized void write(int b) throws IOException {
        write(new byte[]{(byte) b}, 0, 1);
    }

    @Override
    public synchronized void write(byte[] b, int off, int n) throws IOException {
        while (n > 0) {
            int chunk = Math.min(n, buf.length - len);
            System.arraycopy(b, off, buf, len, chunk);
            len += chunk;
            off += chunk;
            n -= chunk;
            drain();
        }
    }

    private void drain() {
        int sent = 0;
        while (len - sent >= TS_PACKET) {
            int size = Math.min((len - sent) / TS_PACKET * TS_PACKET, MAX_DATAGRAM);
            try {
                socket.send(new DatagramPacket(buf, sent, size, dest, port));
                bytesSent.addAndGet(size);
            } catch (IOException e) {
                if (!errorLogged) {                    // e.g. ICMP "port unreachable" while nobody listens yet
                    errorLogged = true;
                    log.warn("UDP send to {}:{} failed: {}", dest.getHostAddress(), port, e.toString());
                }
            }
            sent += size;
        }
        if (sent > 0) {
            System.arraycopy(buf, sent, buf, 0, len - sent);
            len -= sent;
        }
    }

    @Override
    public void close() {
        socket.close();
    }
}
