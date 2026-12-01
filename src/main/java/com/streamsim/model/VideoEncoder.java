package com.streamsim.model;

/**
 * Encoders the user can pick. {@code ffmpegName} null = best available: the first working H.264 encoder, GPU encoders
 * (NVENC, Quick Sync, AMF, VideoToolbox: little CPU, low delay) before the CPU ones (x264).
 * RTSP / RTP can only carry H.264 (the RTP packetizer is RFC 6184); UDP (MPEG-TS) and HLS also take H.265.
 */
public enum VideoEncoder {
    AUTO("Best available H.264 (GPU if present, else CPU)", null, Codec.H264),
    X264("H.264 - x264 (software, most compatible)", "libx264", Codec.H264),
    NVENC_H264("H.264 - NVIDIA NVENC (GPU)", "h264_nvenc", Codec.H264),
    QSV_H264("H.264 - Intel Quick Sync (GPU)", "h264_qsv", Codec.H264),
    AMF_H264("H.264 - AMD AMF (GPU)", "h264_amf", Codec.H264),
    VIDEOTOOLBOX_H264("H.264 - Apple VideoToolbox", "h264_videotoolbox", Codec.H264),
    X265("H.265 / HEVC - x265 (software)", "libx265", Codec.H265),
    NVENC_H265("H.265 / HEVC - NVIDIA NVENC (GPU)", "hevc_nvenc", Codec.H265);

    public enum Codec { H264, H265 }

    private final String label;
    private final String ffmpegName;
    private final Codec codec;

    VideoEncoder(String label, String ffmpegName, Codec codec) {
        this.label = label;
        this.ffmpegName = ffmpegName;
        this.codec = codec;
    }

    public String ffmpegName() {
        return ffmpegName;
    }

    public Codec codec() {
        return codec;
    }

    /** True when this encoder can be used with the given output protocol. */
    public boolean supports(OutputProtocol p) {
        return codec == Codec.H264 || p == OutputProtocol.UDP || p == OutputProtocol.HLS;
    }

    @Override
    public String toString() {
        return label;
    }
}
