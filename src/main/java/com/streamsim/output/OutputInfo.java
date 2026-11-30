package com.streamsim.output;

/**
 * Live state of one output, sampled about once a second.
 *
 * @param url     what a viewer opens (rtsp://..., http://.../hls/index.m3u8, udp://@:port ...), may be null until ready
 * @param sdp     RTP outputs only: the SDP to open in VLC (available after the first frame), else null
 * @param encoder "libx264", "WebRTC", "HTTP Range" ...
 * @param error   null while the output works; the reason once it failed (the other outputs keep running)
 */
public record OutputInfo(String label, String url, String sdp, double fps, double kbps, int clients,
                         String encoder, String error) {
}
