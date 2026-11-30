package com.streamsim.output;

import com.streamsim.model.OutputConfig;
import org.bytedeco.javacv.Frame;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * All outputs that share one source. Opens them together, feeds every frame to each of them and isolates
 * failures: an output that breaks while running is switched off and reported, the others keep going.
 */
public final class OutputGroup implements AutoCloseable {

    private static final class Entry {
        final OutputConfig cfg;
        final OutputSink sink;
        boolean opened;
        String error;

        Entry(OutputConfig cfg, OutputSink sink) {
            this.cfg = cfg;
            this.sink = sink;
        }
    }

    private final List<Entry> entries = new ArrayList<>();

    public OutputGroup(List<OutputConfig> configs, OutputContext ctx) {
        for (OutputConfig c : configs) {
            entries.add(new Entry(c, OutputSinks.create(c, ctx)));
        }
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /** True when at least one output needs decoded frames (everything except the HTTP file output). */
    public boolean hasFrameSinks() {
        return entries.stream().anyMatch(e -> e.sink.needsFrames());
    }

    /** Opens every output for frames of this size. The first failure aborts (the caller closes the group). */
    public void openAll(int w, int h, int fps) throws IOException {
        for (Entry e : entries) {
            try {
                e.sink.open(w, h, fps);
                e.opened = true;
            } catch (Exception ex) {
                String m = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                throw new IOException("Output " + e.cfg.label() + ": " + m, ex);
            }
        }
    }

    /** Opens only the outputs that do not need frames (used when nothing else is being sent). */
    public void openFileOutputs() throws IOException {
        for (Entry e : entries) {
            if (!e.sink.needsFrames()) {
                try {
                    e.sink.open(0, 0, 0);
                    e.opened = true;
                } catch (Exception ex) {
                    String m = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                    throw new IOException("Output " + e.cfg.label() + ": " + m, ex);
                }
            }
        }
    }

    /**
     * Feeds one frame to every working output.
     *
     * @param report called (on this thread) when an output fails and has been switched off
     * @return how many frame-consuming outputs still work
     */
    public int accept(Frame frame, long nowNanos, Consumer<String> report) {
        int alive = 0;
        for (Entry e : entries) {
            if (!e.opened || e.error != null || !e.sink.needsFrames()) {
                continue;
            }
            try {
                e.sink.accept(frame, nowNanos);
                alive++;
            } catch (Exception ex) {
                e.error = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                report.accept("Output " + e.cfg.label() + " stopped: " + e.error);
            }
        }
        return alive;
    }

    public List<OutputInfo> sample(double secs) {
        List<OutputInfo> list = new ArrayList<>();
        for (Entry e : entries) {
            if (e.error != null) {
                list.add(new OutputInfo(e.cfg.label(), null, null, 0, 0, 0, "-", e.error));
            } else if (e.opened) {
                list.add(e.sink.info(Math.max(0.001, secs)));
            } else {
                list.add(new OutputInfo(e.cfg.label(), null, null, 0, 0, 0, "starting...", null));
            }
        }
        return list;
    }

    @Override
    public void close() {
        for (Entry e : entries) {
            try {
                e.sink.close();
            } catch (RuntimeException ignored) {
                // keep closing the others
            }
        }
    }
}
