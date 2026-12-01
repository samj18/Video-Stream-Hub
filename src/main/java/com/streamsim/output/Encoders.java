package com.streamsim.output;

import com.streamsim.model.VideoEncoder;
import org.bytedeco.ffmpeg.global.avutil;
import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** Encoder selection and small helpers shared by the encoded outputs. */
final class Encoders {

    private static final Logger log = LoggerFactory.getLogger(Encoders.class);

    private Encoders() {
    }

    record EncoderChoice(FFmpegFrameRecorder recorder, String name) {
    }

    @FunctionalInterface
    interface RecorderFactory {
        FFmpegFrameRecorder create() throws IOException;
    }

    /** "Best available": hardware first (less CPU, lower delay), then software. A missing GPU just falls through. */
    private static final List<String> AUTO_H264 = List.of("h264_nvenc", "h264_qsv", "h264_amf", "h264_videotoolbox",
            "libx264", "libopenh264", "h264_mf");

    /**
     * Opens the recorder with the chosen encoder. AUTO tries the GPU encoders first, then x264 and the other H.264 encoders the FFmpeg
     * build has; an explicit choice is tried alone so a missing GPU / codec gives a clear error.
     *
     * @param format     muxer: "h264" (raw Annex-B for RTP), "mpegts" or "hls"
     * @param muxOptions muxer options (hls_time ...)
     */
    static EncoderChoice open(RecorderFactory factory, String format, VideoEncoder wanted, int fps, int kbps,
                              Map<String, String> muxOptions) throws IOException {
        VideoEncoder choice = wanted == null ? VideoEncoder.AUTO : wanted;
        if (format.equals("h264") && choice.codec() == VideoEncoder.Codec.H265) {
            throw new IOException("RTSP / RTP can only carry H.264 - choose an H.264 encoder (H.265 works with UDP and HLS)");
        }
        List<String> candidates = choice.ffmpegName() == null ? AUTO_H264 : List.of(choice.ffmpegName());
        Exception last = null;
        for (String codec : candidates) {
            FFmpegFrameRecorder r = factory.create();
            try {
                r.setFormat(format);
                r.setVideoCodecName(codec);
                r.setPixelFormat(avutil.AV_PIX_FMT_YUV420P);
                r.setFrameRate(fps);
                r.setVideoBitrate(Math.max(100, kbps) * 1000);
                r.setGopSize(fps);                                    // one IDR per second -> fast join / HLS cuts
                r.setOption("flush_packets", "1");                    // hand every frame to us immediately
                muxOptions.forEach(r::setOption);
                switch (codec) {
                    case "libx264" -> {
                        r.setVideoOption("preset", "ultrafast");
                        r.setVideoOption("tune", "zerolatency");
                        r.setVideoOption("profile", "baseline");      // plays everywhere (VLC, browsers, phones)
                    }
                    case "libx265" -> {
                        r.setVideoOption("preset", "ultrafast");
                        r.setVideoOption("tune", "zerolatency");
                        r.setVideoOption("x265-params", "repeat-headers=1:keyint=" + fps + ":min-keyint=" + fps);
                    }
                    case "h264_nvenc", "hevc_nvenc" -> r.setVideoOption("zerolatency", "1");
                    default -> {
                    }
                }
                r.start();
                log.info("Using encoder {} ({})", codec, format);
                return new EncoderChoice(r, codec);
            } catch (Exception e) {
                last = e;
                log.debug("Encoder {} not available: {}", codec, e.toString());
                try {
                    r.release();
                } catch (Exception ignored) {
                }
            }
        }
        throw new IOException((choice.ffmpegName() == null
                ? "No H.264 encoder available in this FFmpeg build"
                : "Encoder '" + choice.ffmpegName() + "' is not available here (missing in this FFmpeg build, or no matching GPU)"
                + " - choose another encoder") + " (" + (last == null ? "n/a" : last.getMessage()) + ")", last);
    }

    static void stop(FFmpegFrameRecorder r) {
        if (r != null) {
            try {
                r.stop();
                r.release();
            } catch (Exception ignored) {
            }
        }
    }

    static void deleteTree(Path dir) {
        if (dir == null) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) walk.sorted(Comparator.reverseOrder())::iterator) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
    }

    /** Encoders want even dimensions. */
    static int even(int v) {
        return Math.max(2, v & ~1);
    }

    /** Collects what the encoder writes for ONE frame; flush_packets=1 makes each frame arrive complete. */
    static final class AuCollector extends OutputStream {
        private byte[] buf = new byte[1 << 18];
        private int len;

        @Override
        public synchronized void write(int b) {
            ensure(1);
            buf[len++] = (byte) b;
        }

        @Override
        public synchronized void write(byte[] b, int off, int n) {
            ensure(n);
            System.arraycopy(b, off, buf, len, n);
            len += n;
        }

        private void ensure(int extra) {
            if (len + extra > buf.length) {
                buf = Arrays.copyOf(buf, Math.max(buf.length * 2, len + extra));
            }
        }

        synchronized byte[] take() {
            if (len == 0) {
                return null;
            }
            byte[] out = Arrays.copyOf(buf, len);
            len = 0;
            return out;
        }
    }
}
