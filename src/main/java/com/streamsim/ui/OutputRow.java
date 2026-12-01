package com.streamsim.ui;

import com.streamsim.capture.DeviceService;
import com.streamsim.config.StreamSimProperties;
import com.streamsim.model.OutputConfig;
import com.streamsim.model.OutputProtocol;
import com.streamsim.model.VideoEncoder;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;

/** One output: protocol, address, port and (where it applies) URL path, encoder and bitrate. */
final class OutputRow extends VBox {

    private final DeviceService devices;
    private final StreamSimProperties props;

    private final ComboBox<OutputProtocol> protoBox = new ComboBox<>();
    private final Label hostLabel = new Label("Bind IP:");
    private final ComboBox<String> hostBox = new ComboBox<>();
    private final Spinner<Integer> portSpin = new Spinner<>();
    private final TextField pathField = new TextField();
    private final Label pathLabel = new Label("Path:");
    private final ComboBox<VideoEncoder> encoderBox = new ComboBox<>();
    private final Label encoderLabel = new Label("Encoder:");
    private final Spinner<Integer> bitrateSpin = new Spinner<>();
    private final Label bitrateLabel = new Label("kbps:");
    private final Button removeBtn = new Button("Remove");

    OutputRow(DeviceService devices, StreamSimProperties props,
              List<OutputProtocol> allowed, OutputProtocol initial, Runnable onRemove) {
        super(8);
        this.devices = devices;
        this.props = props;
        getStyleClass().add("output-card");

        protoBox.setItems(FXCollections.observableArrayList(allowed));
        protoBox.setPrefWidth(250);
        hostBox.setEditable(true);
        hostBox.setPrefWidth(160);
        portSpin.setEditable(true);
        portSpin.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(1, 65535, props.rtspPort()));
        portSpin.setPrefWidth(95);
        pathField.setPromptText("path");
        pathField.setPrefWidth(130);
        encoderBox.setPrefWidth(250);
        bitrateSpin.setEditable(true);
        bitrateSpin.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(100, 50_000, props.bitrateKbps(), 100));
        bitrateSpin.setPrefWidth(95);
        removeBtn.setOnAction(e -> onRemove.run());

        protoBox.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(protoBox, Priority.ALWAYS);
        Label protocolLabel = new Label("Protocol:");
        HBox line1 = new HBox(8,protocolLabel, protoBox, removeBtn);
        line1.setAlignment(Pos.CENTER_LEFT);
        Label portLabel = new Label("Port:");
        for (Label l : new Label[]{hostLabel, portLabel, pathLabel, encoderLabel, bitrateLabel}) {
            l.setMinWidth(Region.USE_PREF_SIZE);   // never shrink to "P..." when the panel is narrow
        }
        // FlowPane: when the panel is narrow the fields wrap to the next line instead of being squeezed
        FlowPane line2 = new FlowPane(8, 6, hostLabel, hostBox, portLabel, portSpin, pathLabel, pathField);
        line2.setAlignment(Pos.CENTER_LEFT);
        FlowPane line3 = new FlowPane(8, 6, encoderLabel, encoderBox, bitrateLabel, bitrateSpin);
        line3.setAlignment(Pos.CENTER_LEFT);
        getChildren().addAll(line1, line2, line3);

        protoBox.setValue(initial);
        protoBox.setOnAction(e -> onProtocolChanged());
        onProtocolChanged();
    }

    OutputProtocol protocol() {
        return protoBox.getValue();
    }

    /** The port currently shown (committing any typed text). */
    int port() {
        return Ui.value(portSpin);
    }

    private void onProtocolChanged() {
        OutputProtocol p = protoBox.getValue();
        switch (p) {
            case RTSP -> {
                hostLabel.setText("Bind IP:");
                hostBox.setItems(FXCollections.observableArrayList(devices.localAddresses()));
                hostBox.setValue("0.0.0.0");
            }
            case RTP, UDP -> {
                hostLabel.setText("Destination IP:");
                hostBox.setItems(FXCollections.observableArrayList(props.rtpDestination(), "239.255.0.1"));
                hostBox.setValue(props.rtpDestination());
            }
            case WEBRTC, HTTP, HLS -> {
                hostLabel.setText("Bind IP:");
                hostBox.setItems(FXCollections.observableArrayList(devices.localAddresses()));
                hostBox.setValue("0.0.0.0");
            }
        }
        int base = switch (p) {
            case RTSP -> props.rtspPort();
            case RTP, UDP -> props.rtpPort();
            case WEBRTC, HTTP, HLS -> props.httpPort();
        };
        portSpin.getValueFactory().setValue(base);                       // always the same default: edit it if you need another
        pathField.setText(OutputProtocol.defaultPath(p, props.rtspPath()));

        VideoEncoder keep = encoderBox.getValue() == null ? VideoEncoder.AUTO : encoderBox.getValue();
        List<VideoEncoder> items = new ArrayList<>();
        for (VideoEncoder e : VideoEncoder.values()) {
            if (e.supports(p)) {
                items.add(e);
            }
        }
        encoderBox.setItems(FXCollections.observableArrayList(items));
        encoderBox.setValue(items.contains(keep) ? keep : VideoEncoder.AUTO);

        boolean hasPath = p.usesPath();
        boolean encodes = p != OutputProtocol.HTTP && p != OutputProtocol.WEBRTC;   // HTTP = file as is, WebRTC = libwebrtc
        for (javafx.scene.Node n : new javafx.scene.Node[]{pathLabel, pathField}) {
            n.setVisible(hasPath);
            n.setManaged(hasPath);
        }
        for (javafx.scene.Node n : new javafx.scene.Node[]{encoderLabel, encoderBox, bitrateLabel, bitrateSpin}) {
            n.setVisible(encodes);
            n.setManaged(encodes);
        }
    }

    /** Keeps the typed / selected address when the list of local addresses changes (Wi-Fi up, VPN, DHCP ...). */
    void refreshAddresses(List<String> addrs) {
        OutputProtocol p = protoBox.getValue();
        boolean bindsLocally = p == OutputProtocol.RTSP || p == OutputProtocol.WEBRTC
                || p == OutputProtocol.HTTP || p == OutputProtocol.HLS;
        if (!bindsLocally || hostBox.isShowing()) {
            return;
        }
        String current = Ui.text(hostBox);
        hostBox.setItems(FXCollections.observableArrayList(addrs));
        hostBox.setValue(current.isEmpty() ? "0.0.0.0" : current);
    }

    void setLocked(boolean locked) {
        setDisable(locked);
    }

    OutputConfig read() {
        String host = Ui.text(hostBox);
        if (host.isEmpty()) {
            throw new IllegalArgumentException("Enter an IP address for the " + protoBox.getValue().name() + " output.");
        }
        OutputProtocol p = protoBox.getValue();
        String path = "";
        if (p.usesPath()) {
            path = OutputConfig.cleanPath(pathField.getText());
            String error = OutputConfig.pathError(p, path);
            if (error != null) {
                throw new IllegalArgumentException(error);
            }
        }
        return new OutputConfig(p, host, port(), path,
                encoderBox.getValue() == null ? VideoEncoder.AUTO : encoderBox.getValue(), Ui.value(bitrateSpin));
    }
}
