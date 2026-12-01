package com.streamsim.ui;

import com.streamsim.capture.DeviceService;
import com.streamsim.config.StreamSimProperties;
import com.streamsim.model.OutputConfig;
import com.streamsim.model.OutputProtocol;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** A list of outputs with "+ Add output": every output is one way of sending the same video. */
final class OutputsEditor extends VBox {

    private final DeviceService devices;
    private final StreamSimProperties props;
    private final List<OutputProtocol> allowed;
    private final VBox rows = new VBox(8);
    private final List<OutputRow> list = new ArrayList<>();
    private final Button addBtn = new Button("+ Add output");

    OutputsEditor(DeviceService devices, StreamSimProperties props, List<OutputProtocol> allowed) {
        super(8);
        this.devices = devices;
        this.props = props;
        this.allowed = allowed;
        addBtn.setOnAction(e -> addOutput(nextSuggestion()));
        getChildren().addAll(rows, addBtn);
    }

    /** Suggests a protocol that is not used yet, so "+ Add output" gives a useful second row. */
    private OutputProtocol nextSuggestion() {
        Set<OutputProtocol> used = new HashSet<>();
        for (OutputRow r : list) {
            used.add(r.protocol());
        }
        for (OutputProtocol p : allowed) {
            if (!used.contains(p)) {
                return p;
            }
        }
        return allowed.get(0);
    }

    void addOutput(OutputProtocol p) {
        OutputRow[] holder = new OutputRow[1];
        OutputRow row = new OutputRow(devices, props, allowed, p, () -> {
            list.remove(holder[0]);
            rows.getChildren().remove(holder[0]);
        });
        holder[0] = row;
        list.add(row);
        rows.getChildren().add(row);
    }

    boolean isEmpty() {
        return list.isEmpty();
    }

    /** @throws IllegalArgumentException with a message for the user when an output is not valid */
    List<OutputConfig> read(boolean httpAllowed) {
        List<OutputConfig> out = new ArrayList<>();
        for (OutputRow r : list) {
            OutputConfig c = r.read();
            if (c.protocol() == OutputProtocol.HTTP && !httpAllowed) {
                throw new IllegalArgumentException("The HTTP output serves a video file as is: set Source = Video file "
                        + "and browse to a local file, or remove the HTTP output.");
            }
            out.add(c);
        }
        return out;
    }

    void setLocked(boolean locked) {
        for (OutputRow r : list) {
            r.setLocked(locked);
        }
        addBtn.setDisable(locked);
    }

    void refreshAddresses(List<String> addrs) {
        for (OutputRow r : list) {
            r.refreshAddresses(addrs);
        }
    }

    static Label title(String text) {
        return Ui.section(text);
    }
}
