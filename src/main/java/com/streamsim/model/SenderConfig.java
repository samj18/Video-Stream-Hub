package com.streamsim.model;

import java.util.List;

/**
 * Everything needed to start one sender: ONE source, any number of outputs.
 *
 * @param device      webcam name (Windows dshow), /dev/videoN (Linux), "N - name" (macOS) or the desktop input
 * @param captureSize optional capture size "WxH" (webcam mode / desktop region), empty = device default
 * @param filePath    video file or URL (SourceType.FILE only)
 * @param loopFile    restart the file when it ends
 * @param width       encoded width of all outputs, 0 = same as source
 * @param height      encoded height of all outputs, 0 = same as source
 * @param fps         capture / encode frame rate
 * @param outputs     the outputs that share this one source (the camera / file is opened once)
 */
public record SenderConfig(
        SourceType source,
        String device,
        String captureSize,
        String filePath,
        boolean loopFile,
        int width,
        int height,
        int fps,
        List<OutputConfig> outputs) {
}
