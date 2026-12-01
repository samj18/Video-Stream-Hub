package com.streamsim.ui;

import com.streamsim.capture.DeviceService;
import com.streamsim.capture.FramePixels;
import com.streamsim.config.StreamSimProperties;
import com.streamsim.model.OutputConfig;
import com.streamsim.model.OutputProtocol;
import com.streamsim.model.ReceiveConfig;
import com.streamsim.model.ReceiveProtocol;
import com.streamsim.output.OutputInfo;
import com.streamsim.service.ReceiverSession;
import com.streamsim.service.SessionManager;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Separator;
import javafx.scene.control.Slider;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;

/**
 * One receiver tab: input on the left/centre (with the seek bar for HTTP files), and an optional
 * "Re-send" panel on the right that forwards the received video over any other protocol.
 */
final class ReceiverPane extends BorderPane {

    private final ReceiverSession session;
    private final SessionManager manager;

    private final ComboBox<ReceiveProtocol> protoBox = new ComboBox<>(FXCollections.observableArrayList(ReceiveProtocol.values()));
    private final TextField rtspUrlField = new TextField("rtsp://127.0.0.1:8554/live");
    private final CheckBox tcpBox = new CheckBox("Use TCP transport (more reliable through firewalls / Wi-Fi)");
    private final CheckBox listenRtspBox = new CheckBox("Wait for a sender to push to this URL (Stream Hub acts as the RTSP server)");
    private final Label listenHint = new Label();
    private final ComboBox<String> listenBox = new ComboBox<>();
    private final Spinner<Integer> listenPortSpin = new Spinner<>();
    private final TextField genericUrlField = new TextField();
    private final TextField httpUrlField = new TextField("http://127.0.0.1:8080/video");
    private final TextField hlsUrlField = new TextField("http://127.0.0.1:8080/hls/index.m3u8");
    private final TextField udpUrlField = new TextField("udp://@:5004");
    private final TextField whepUrlField = new TextField("http://127.0.0.1:8080/webrtc/whep");
    private final CheckBox reconnectBox = new CheckBox("Auto-reconnect");
    private final Button startBtn = new Button("Start receiving");
    private final Button stopBtn = new Button("Stop");
    private final Label status = new Label("Idle");
    private final VideoPane view = new VideoPane("Received video appears here");

    // player bar (only visible for seekable streams, i.e. a file served over HTTP)
    private final Button playPauseBtn = new Button("Pause");
    private final Button backBtn = new Button("-10 s");
    private final Button fwdBtn = new Button("+10 s");
    private final Slider seekSlider = new Slider(0, 1, 0);
    private final Label timeLabel = new Label("00:00 / 00:00");
    private boolean seekDragging;
    private Node playerBar;

    // re-send
    private final CheckBox relayBox = new CheckBox("Re-send received video");
    private final OutputsEditor relayEditor;
    private final OutputsInfoView relayInfo = new OutputsInfoView(7);
    private Node relayBody;
    private ScrollPane relayScroll;
    private SplitPane split;

    private Node rtspRows;
    private Node rtpRows;
    private Node genericRows;
    private Node httpRows;
    private Node hlsRows;
    private Node udpRows;
    private Node whepRows;
    private volatile boolean running;

    ReceiverPane(ReceiverSession session, SessionManager manager, DeviceService devices, StreamSimProperties props) {
        this.session = session;
        this.manager = manager;
        // HTTP Range output serves a *file*; a receiver has none, so it is not offered here
        List<OutputProtocol> allowed = new ArrayList<>();
        for (OutputProtocol p : OutputProtocol.values()) {
            if (p != OutputProtocol.HTTP) {
                allowed.add(p);
            }
        }
        this.relayEditor = new OutputsEditor(devices, props, allowed);

        protoBox.setValue(ReceiveProtocol.RTSP);
        protoBox.setOnAction(e -> onProtocolChanged());
        rtspUrlField.setPrefWidth(380);
        listenBox.setEditable(true);
        listenBox.setItems(FXCollections.observableArrayList("0.0.0.0", "239.255.0.1"));
        listenBox.setValue("0.0.0.0");
        listenPortSpin.setEditable(true);
        listenPortSpin.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(1, 65535, props.rtpPort()));
        listenPortSpin.setPrefWidth(110);
        genericUrlField.setPromptText("http://ip:8080/video  |  udp://@:1234  |  C:\\path\\stream.sdp");
        genericUrlField.setPrefWidth(380);
        for (TextField f : new TextField[]{httpUrlField, hlsUrlField, udpUrlField, whepUrlField}) {
            f.setPrefWidth(380);
        }
        reconnectBox.setSelected(true);
        status.getStyleClass().add("status-label");

        startBtn.setDefaultButton(true);
        startBtn.setOnAction(e -> start());
        stopBtn.setDisable(true);
        stopBtn.setOnAction(e -> {
            session.stop();
            status.setText("Stopping...");
        });

        listenHint.setWrapText(true);
        listenRtspBox.setOnAction(e -> onRtspListenChanged());
        rtspUrlField.textProperty().addListener((o, a, b) -> onRtspListenChanged());
        GridPane rtspGrid = new GridPane();
        rtspGrid.setHgap(8);
        rtspGrid.setVgap(8);
        rtspGrid.add(new Label("RTSP URL:"), 0, 0);
        rtspGrid.add(rtspUrlField, 1, 0);
        rtspGrid.add(tcpBox, 1, 1);
        GridPane.setHgrow(rtspUrlField, Priority.ALWAYS);
        rtspUrlField.setMaxWidth(Double.MAX_VALUE);
        listenRtspBox.setWrapText(true);
        rtspGrid.add(listenRtspBox, 1, 2);
        rtspGrid.add(listenHint, 1, 3);
        rtspRows = rtspGrid;
        GridPane rtp = new GridPane();
        rtp.setHgap(8);
        rtp.setVgap(8);
        rtp.add(new Label("Listen IP:"), 0, 0);
        rtp.add(listenBox, 1, 0);
        rtp.add(new Label("Listen port:"), 0, 1);
        rtp.add(listenPortSpin, 1, 1);
        rtp.add(new Label("H.264 over RTP, payload type 96 (what the sender's RTP output and VLC send)."), 1, 2);
        rtpRows = rtp;
        genericRows = grid(new Label("URL / file:"), genericUrlField, null);
        httpRows = grid(new Label("HTTP URL:"), httpUrlField,
                new Label("Seekable when the sender serves a file (sender output HTTP Range): Pause and +/-10 s appear below the video."));
        hlsRows = grid(new Label("HLS URL:"), hlsUrlField,
                new Label("The .m3u8 playlist, e.g. from a sender's HLS output. Live HLS has a few seconds of delay by design."));
        udpRows = grid(new Label("UDP URL:"), udpUrlField,
                new Label("udp://@:5004 = listen on port 5004 (any sender); multicast: udp://@239.255.0.1:5004. MPEG-TS, H.264 or H.265."));
        whepRows = grid(new Label("WHEP URL:"), whepUrlField,
                new Label("Connects to a WebRTC sender that offers WHEP, e.g. a sender's WebRTC output at http://ip:8080/webrtc/whep (<path>/whep)."));

        // buttons never shrink below their text; the row wraps to a second line when the window is narrow
        for (Button b : new Button[]{startBtn, stopBtn, playPauseBtn, backBtn, fwdBtn}) {
            b.setMinWidth(Region.USE_PREF_SIZE);
        }
        FlowPane top = new FlowPane(10, 8, new Label("Protocol:"), protoBox, reconnectBox, relayBox, startBtn, stopBtn);
        top.setAlignment(Pos.CENTER_LEFT);
        VBox header = new VBox(10, top, rtspRows, rtpRows, httpRows, hlsRows, udpRows, whepRows, genericRows,
                new Separator(Orientation.HORIZONTAL));
        buildPlayerBar();
        VBox.setVgrow(view, Priority.ALWAYS);
        VBox centre = new VBox(10, header, view, playerBar, status);
        centre.setPadding(new Insets(0, 12, 0, 0));

        // ---- re-send panel
        relayBox.setOnAction(e -> {
            Ui.setVisible(relayBody, relayBox.isSelected());
            if (relayBox.isSelected() && relayEditor.isEmpty()) {
                relayEditor.addOutput(OutputProtocol.RTSP);
            }
            showRelayPanel(relayBox.isSelected());
        });
        VBox body = new VBox(10, Ui.section("Outputs (what this receiver sends out)"), relayEditor,
                new Label("The video is decoded, then encoded again for each output."), relayInfo);
        relayBody = body;
        Ui.setVisible(relayBody, false);
        relayScroll = new ScrollPane(body);
        relayScroll.setFitToWidth(true);
        relayScroll.setMinWidth(300);
        relayScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);

        // the re-send panel only takes space while "Re-send" is ticked; the divider can be dragged
        centre.setMinWidth(320);
        split = new SplitPane(centre);
        setPadding(new Insets(12));
        setCenter(split);
    }

    private void showRelayPanel(boolean show) {
        if (show && !split.getItems().contains(relayScroll)) {
            split.getItems().add(relayScroll);
            split.setDividerPositions(0.62);
        } else if (!show) {
            split.getItems().remove(relayScroll);
        }
    }

    private static GridPane grid(Label caption, Node field, Node note) {
        GridPane g = new GridPane();
        g.setHgap(8);
        g.setVgap(8);
        g.add(caption, 0, 0);
        g.add(field, 1, 0);
        GridPane.setHgrow(field, Priority.ALWAYS);              // the URL box follows the panel width
        if (field instanceof Region r) {
            r.setMaxWidth(Double.MAX_VALUE);
        }
        if (note != null) {
            if (note instanceof Label l) {
                l.setWrapText(true);
            }
            g.add(note, 1, 1);
        }
        return g;
    }

    void initialize() {
        onRtspListenChanged();
        onProtocolChanged();
    }

    boolean isRunning() {
        return running;
    }

    void close() {
        manager.remove(session);
    }

    /** From the central hot-plug watcher (FX thread). */
    void applyAddresses(List<String> addrs) {
        relayEditor.refreshAddresses(addrs);
    }

    // ---------------------------------------------------------------- player bar

    private void buildPlayerBar() {
        HBox.setHgrow(seekSlider, Priority.ALWAYS);
        seekSlider.setMaxWidth(Double.MAX_VALUE);
        seekSlider.setOnMousePressed(e -> seekDragging = true);
        seekSlider.setOnMouseReleased(e -> {
            seekDragging = false;
            session.seekTo((long) seekSlider.getValue());
        });
        seekSlider.valueProperty().addListener((o, a, b) -> {
            if (seekDragging) {
                timeLabel.setText(Ui.formatTime(b.longValue()) + " / " + Ui.formatTime((long) seekSlider.getMax()));
            }
        });
        playPauseBtn.setOnAction(e -> {
            boolean pause = !session.isPaused();
            session.setPaused(pause);
            playPauseBtn.setText(pause ? "Play" : "Pause");
        });
        backBtn.setOnAction(e -> session.seekBy(-10_000));
        fwdBtn.setOnAction(e -> session.seekBy(10_000));
        timeLabel.setMinWidth(110);
        HBox bar = new HBox(8, playPauseBtn, backBtn, seekSlider, fwdBtn, timeLabel);
        bar.setAlignment(Pos.CENTER_LEFT);
        playerBar = bar;
        Ui.setVisible(playerBar, false);
    }

    /** Called on the FX thread for seekable streams (position in ms). */
    private void showPosition(long posMs, long durMs) {
        if (!playerBar.isVisible()) {
            Ui.setVisible(playerBar, true);
        }
        if (!seekDragging) {
            seekSlider.setMax(durMs);
            seekSlider.setValue(Math.min(posMs, durMs));
            timeLabel.setText(Ui.formatTime(posMs) + " / " + Ui.formatTime(durMs));
        }
    }

    private void resetPlayerBar() {
        Ui.setVisible(playerBar, false);
        seekDragging = false;
        seekSlider.setValue(0);
        playPauseBtn.setText("Pause");
        timeLabel.setText("00:00 / 00:00");
    }

    // ---------------------------------------------------------------- start / stop

    /** Shows what the sender must run, and that the pull-only TCP option does not apply while listening. */
    private void onRtspListenChanged() {
        boolean listen = listenRtspBox.isSelected();
        tcpBox.setDisable(listen);
        String url = rtspUrlField.getText() == null ? "" : rtspUrlField.getText().trim();
        listenHint.setVisible(listen);
        listenHint.setManaged(listen);
        listenHint.setText("Start this receiver first, then run on the sending side. \n"
//                + ", for example:\n"
//                + "ffmpeg -f dshow -i video=\"Integrated Camera\" -an -c:v libx264 -preset ultrafast -tune zerolatency"
//                + " -pix_fmt yuv420p -f rtsp -rtsp_transport tcp " + url + "\n"
//                + "The host in the URL is the address this PC listens on (127.0.0.1 = this PC only; use 0.0.0.0 or the PC's IP "
//                + "to accept other PCs). One sender at a time; VLC cannot pull from here - tick Re-send to share it."
        );
    }

    private void onProtocolChanged() {
        ReceiveProtocol p = protoBox.getValue();
        Ui.setVisible(httpRows, p == ReceiveProtocol.HTTP);
        Ui.setVisible(hlsRows, p == ReceiveProtocol.HLS);
        Ui.setVisible(udpRows, p == ReceiveProtocol.UDP);
        Ui.setVisible(whepRows, p == ReceiveProtocol.WEBRTC);
        Ui.setVisible(rtspRows, p == ReceiveProtocol.RTSP);
        Ui.setVisible(rtpRows, p == ReceiveProtocol.RTP);
        Ui.setVisible(genericRows, p == ReceiveProtocol.URL);
    }

    private void start() {
        ReceiveProtocol p = protoBox.getValue();
        String url = switch (p) {
            case RTSP -> rtspUrlField.getText();
            case HTTP -> httpUrlField.getText();
            case HLS -> hlsUrlField.getText();
            case UDP -> udpUrlField.getText();
            case WEBRTC -> whepUrlField.getText();
            default -> genericUrlField.getText();
        };
        if (p != ReceiveProtocol.RTP && (url == null || url.isBlank())) {
            Ui.alert("Enter the stream URL.");
            return;
        }
        String listen = Ui.text(listenBox);
        if (p == ReceiveProtocol.RTP && listen.isEmpty()) {
            Ui.alert("Enter the local IP to listen on (0.0.0.0 = any).");
            return;
        }
        List<OutputConfig> relay = List.of();
        if (relayBox.isSelected()) {
            try {
                relay = relayEditor.read(false);
            } catch (IllegalArgumentException ex) {
                Ui.alert(ex.getMessage());
                return;
            }
            if (relay.isEmpty()) {
                Ui.alert("Add at least one output, or untick \"Re-send\".");
                return;
            }
        }
        ReceiveConfig cfg = new ReceiveConfig(p, url == null ? "" : url, listen, Ui.value(listenPortSpin),
                tcpBox.isSelected(), p == ReceiveProtocol.RTSP && listenRtspBox.isSelected(),
                reconnectBox.isSelected(), relay);
        setRunning(true);
        view.clear();
        resetPlayerBar();
        relayInfo.clear();
        try {
            session.start(cfg, new ReceiverSession.Listener() {
                @Override
                public void onFrame(FramePixels frame) {
                    view.show(frame);
                }

                @Override
                public void onStatus(String text) {
                    Platform.runLater(() -> status.setText(text));
                }

                @Override
                public void onOutputs(List<OutputInfo> list) {
                    Platform.runLater(() -> relayInfo.update(list));
                }

                @Override
                public void onPosition(long positionUs, long durationUs) {
                    Platform.runLater(() -> showPosition(positionUs / 1000, durationUs / 1000));
                }

                @Override
                public void onStopped(String error) {
                    Platform.runLater(() -> {
                        resetPlayerBar();
                        setRunning(false);
                        view.clear();
                        if (error != null) {
                            Ui.alert(session.name() + " stopped:\n" + error);
                        }
                    });
                }
            });
        } catch (RuntimeException ex) {
            setRunning(false);
            Ui.alert(ex.getMessage());
        }
    }

    private void setRunning(boolean value) {
        running = value;
        startBtn.setDisable(value);
        stopBtn.setDisable(!value);
        protoBox.setDisable(value);
        listenRtspBox.setDisable(value);
        relayBox.setDisable(value);
        relayEditor.setLocked(value);
    }
}
