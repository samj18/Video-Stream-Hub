package com.streamsim.output;

import com.streamsim.capture.DeviceService;
import com.streamsim.config.StreamSimProperties;

/**
 * What every output needs from the app. {@code filePath} is the sender's video file (HTTP Range output only);
 * {@code servers} lets outputs share one RTSP / HTTP server per port.
 */
public record OutputContext(StreamSimProperties props, DeviceService devices, String filePath, ServerHub servers,
                            java.util.Map<Integer, String> binds) {

    /** The IP the RTSP / web server of this output is opened on (shared ports use one IP, see OutputConfig.bindHosts). */
    public String bindFor(com.streamsim.model.OutputConfig c) {
        return binds.getOrDefault(c.port(), c.host());
    }


    /** The address to show to viewers: a concrete local IP when the output binds to 0.0.0.0. */
    public String shownHost(String bindHost) {
        return "0.0.0.0".equals(bindHost) ? devices.primaryAddress() : bindHost;
    }
}
