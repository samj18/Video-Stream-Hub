package com.streamsim.ui;

import com.streamsim.capture.DeviceService;
import com.streamsim.capture.FramePixels;
import com.streamsim.config.StreamSimProperties;
import com.streamsim.model.OutputConfig;
import com.streamsim.model.OutputProtocol;
import com.streamsim.model.SenderConfig;
import com.streamsim.model.SourceType;
import com.streamsim.output.OutputInfo;
import com.streamsim.service.SenderSession;
import com.streamsim.service.SessionManager;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Separator;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;

/** One sender tab: one video source on the left, any number of outputs below it, preview + URLs on the right. */
final class SenderPane extends BorderPane {

    private static final String SAME_AS_SOURCE = "Same as source";

    private final SenderSession session;
    private final SessionManager manager;
    private final DeviceService devices;

    private final ComboBox<SourceType> sourceBox = new ComboBox<>(FXCollections.observableArrayList(SourceType.values()));
    private final ComboBox<String> deviceBox = new ComboBox<>();
    private final Button refreshBtn = new Button("Refresh");
    private final TextField captureSizeField = new TextField();
    private final TextField fileField = new TextField();
    private final Button browseBtn = new Button("Browse...");
    private final CheckBox loopBox = new CheckBox("Loop");
    private final ComboBox<String> resBox = new ComboBox<>();
    private final Spinner<Integer> fpsSpin = new Spinner<>();
    private final OutputsEditor outputs;
    private final Button startBtn = new Button("Start streaming");
    private final Button stopBtn = new Button("Stop");
    private final Label status = new Label("Idle");
    private final VideoPane preview = new VideoPane("Preview of the outgoing video");
    private final OutputsInfoView info = new OutputsInfoView(9);

    private Node deviceRow;
    private Node fileRow;
    private Node sizeRow;
    private volatile boolean running;
    private List<String> knownDevices = List.of();

    SenderPane(SenderSession session, SessionManager manager, DeviceService devices, StreamSimProperties props) {
        this.session = session;
        this.manager = manager;
        this.devices = devices;
        this.outputs = new OutputsEditor(devices, props, Arrays.asList(OutputProtocol.values()));

        sourceBox.setValue(SourceType.WEBCAM);
        sourceBox.setOnAction(e -> onSourceChanged());
        deviceBox.setEditable(true);
        deviceBox.setPrefWidth(300);
        deviceBox.setOnShowing(e -> {                         // opening the list always shows fresh data
            if (!running && sourceBox.getValue() != SourceType.FILE) {
                scanDevices(sourceBox.getValue(), false);
            }
        });
        refreshBtn.setOnAction(e -> loadDevices());
        captureSizeField.setPromptText("optional, e.g. 1280x720");
        fileField.setPromptText("C:\\videos\\demo.mp4  (or rtsp://... / http://...)");
        fileField.setPrefWidth(300);
        browseBtn.setOnAction(e -> browseFile());
        loopBox.setSelected(true);
        resBox.setEditable(true);
        resBox.setItems(FXCollections.observableArrayList(SAME_AS_SOURCE, "1920x1080", "1280x720", "854x480", "640x360", "320x240"));
        resBox.setValue("1280x720");
        fpsSpin.setEditable(true);
        fpsSpin.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(1, 60, props.fps()));
        fpsSpin.setPrefWidth(90);
        status.getStyleClass().add("status-label");

        GridPane form = new GridPane();
        form.setHgap(8);
        form.setVgap(8);
        ColumnConstraints labelCol = new ColumnConstraints();
        labelCol.setMinWidth(Region.USE_PREF_SIZE);
        ColumnConstraints fieldCol = new ColumnConstraints();
        fieldCol.setHgrow(Priority.ALWAYS);                // the right column follows the panel width
        form.getColumnConstraints().addAll(labelCol, fieldCol);
        int r = 0;
        form.add(Ui.section("Video source (opened once, shared by all outputs)"), 0, r++, 2, 1);
        form.add(new Label("Source:"), 0, r);
        form.add(sourceBox, 1, r++);
        deviceBox.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(deviceBox, Priority.ALWAYS);
        deviceRow = new HBox(8, deviceBox, refreshBtn);
        form.add(new Label("Device:"), 0, r);
        form.add(deviceRow, 1, r++);
        sizeRow = captureSizeField;
        form.add(new Label("Capture size:"), 0, r);
        form.add(sizeRow, 1, r++);
        HBox.setHgrow(fileField, Priority.ALWAYS);
        fileRow = new HBox(8, fileField, browseBtn, loopBox);
        form.add(new Label("File / URL:"), 0, r);
        form.add(fileRow, 1, r++);
        form.add(Ui.section("Video size and rate (all outputs)"), 0, r++, 2, 1);
        form.add(new Label("Resolution:"), 0, r);
        form.add(resBox, 1, r++);
        form.add(new Label("FPS:"), 0, r);
        form.add(fpsSpin, 1, r++);
        form.add(Ui.section("Outputs (send the same video in several ways at once)"), 0, r++, 2, 1);
        form.add(outputs, 0, r++, 2, 1);

        startBtn.setDefaultButton(true);
        startBtn.setOnAction(e -> start());
        stopBtn.setOnAction(e -> {
            session.stop();
            status.setText("Stopping...");
        });
        stopBtn.setDisable(true);
        form.add(new HBox(10, startBtn, stopBtn), 0, r, 2, 1);

        ScrollPane left = new ScrollPane(form);
        left.setFitToWidth(true);
        left.setMinWidth(320);
        left.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        form.setPadding(new Insets(0, 12, 0, 0));

        VBox right = new VBox(10, preview, new Separator(Orientation.HORIZONTAL), info, status);
        VBox.setVgrow(preview, Priority.ALWAYS);

        // the divider can be dragged and both sides follow the window size
        right.setMinWidth(260);
        SplitPane split = new SplitPane(left, right);
        split.setDividerPositions(0.46);
        SplitPane.setResizableWithParent(left, true);
        SplitPane.setResizableWithParent(right, true);
        setPadding(new Insets(12));
        setCenter(split);
    }

    /** Called once the tab exists: fills the device list and a default output. */
    void initialize() {
        outputs.addOutput(OutputProtocol.RTSP);
        onSourceChanged();
    }

    boolean isRunning() {
        return running;
    }

    /** True when the central hot-plug scan should refresh this pane's webcam list. */
    boolean wantsWebcamScan() {
        return !running && sourceBox.getValue() == SourceType.WEBCAM && !deviceBox.isShowing();
    }

    void close() {
        manager.remove(session);
    }

    // ---------------------------------------------------------------- devices (hot-plug)

    private void onSourceChanged() {
        SourceType s = sourceBox.getValue();
        Ui.setVisible(deviceRow, s != SourceType.FILE);
        Ui.setVisible(sizeRow, s != SourceType.FILE);
        Ui.setVisible(fileRow, s == SourceType.FILE);
        refreshBtn.setVisible(s != SourceType.FILE);
        if (s != SourceType.FILE) {
            loadDevices();
        }
    }

    /** Refresh button / source change: rescans and (re)selects the first device. */
    private void loadDevices() {
        SourceType s = sourceBox.getValue();
        deviceBox.setPromptText(s == SourceType.WEBCAM ? "searching webcams..." : "");
        scanDevices(s, true);
    }

    private void scanDevices(SourceType s, boolean selectFirst) {
        Thread t = new Thread(() -> {
            List<String> items = s == SourceType.WEBCAM ? devices.listWebcams() : devices.listDesktopInputs();
            Platform.runLater(() -> applyDevices(s, items, selectFirst));
        }, "device-scan");
        t.setDaemon(true);
        t.start();
    }

    private void applyDevices(SourceType s, List<String> items, boolean selectFirst) {
        if (sourceBox.getValue() != s) {
            return;                                           // the user switched source while we scanned
        }
        String current = Ui.text(deviceBox);
        knownDevices = items;
        deviceBox.setItems(FXCollections.observableArrayList(items));
        if (!selectFirst && !current.isEmpty()) {
            deviceBox.setValue(current);                      // hot-plug rescan: never change what the user picked
        } else if (!items.isEmpty()) {
            deviceBox.setValue(items.get(0));                 // first scan, or a webcam appeared and nothing was chosen
        } else {
            deviceBox.setValue("");
            deviceBox.setPromptText(s == SourceType.WEBCAM ? "no webcam found - type the device name" : "");
        }
    }

    /** From the central hot-plug watcher (FX thread). */
    void applyWebcams(List<String> items) {
        if (wantsWebcamScan() && !items.equals(knownDevices)) {
            applyDevices(SourceType.WEBCAM, items, false);
        }
    }

    /** From the central hot-plug watcher (FX thread). */
    void applyAddresses(List<String> addrs) {
        outputs.refreshAddresses(addrs);
    }

    // ---------------------------------------------------------------- start / stop

    private void start() {
        SenderConfig cfg;
        try {
            cfg = readConfig();
        } catch (IllegalArgumentException ex) {
            Ui.alert(ex.getMessage());
            return;
        }
        info.clear();
        setRunning(true);
        preview.clear();
        try {
            session.start(cfg, new SenderSession.Listener() {
                @Override
                public void onPreview(FramePixels frame) {
                    preview.show(frame);
                }

                @Override
                public void onStatus(String text) {
                    Platform.runLater(() -> status.setText(text));
                }

                @Override
                public void onOutputs(List<OutputInfo> list) {
                    Platform.runLater(() -> info.update(list));
                }

                @Override
                public void onStopped(String error) {
                    Platform.runLater(() -> {
                        setRunning(false);
                        preview.clear();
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

    private SenderConfig readConfig() {
        SourceType src = sourceBox.getValue();
        String file = fileField.getText() == null ? "" : fileField.getText().trim();
        if (src == SourceType.FILE && file.isEmpty()) {
            throw new IllegalArgumentException("Choose a video file or enter a URL.");
        }
        int w = 0;
        int h = 0;
        String res = Ui.text(resBox);
        if (!res.isEmpty() && !res.equalsIgnoreCase(SAME_AS_SOURCE)) {
            Matcher m = Ui.SIZE.matcher(res);
            if (!m.matches()) {
                throw new IllegalArgumentException("Resolution must look like 1280x720 or '" + SAME_AS_SOURCE + "'.");
            }
            w = Integer.parseInt(m.group(1));
            h = Integer.parseInt(m.group(2));
        }
        String cap = captureSizeField.getText() == null ? "" : captureSizeField.getText().trim();
        if (!cap.isEmpty() && !Ui.SIZE.matcher(cap).matches()) {
            throw new IllegalArgumentException("Capture size must look like 1280x720.");
        }
        boolean localFile = src == SourceType.FILE && !file.matches("(?i)^[a-z][a-z0-9+.-]*://.*");
        List<OutputConfig> outs = outputs.read(localFile);
        if (outs.isEmpty()) {
            throw new IllegalArgumentException("Add at least one output (+ Add output).");
        }
        return new SenderConfig(src, Ui.text(deviceBox), cap, file, loopBox.isSelected(), w, h,
                Ui.value(fpsSpin), outs);
    }

    private void setRunning(boolean value) {
        running = value;
        for (Node n : new Node[]{sourceBox, deviceBox, refreshBtn, captureSizeField, fileField, browseBtn, loopBox,
                resBox, fpsSpin}) {
            n.setDisable(value);
        }
        outputs.setLocked(value);
        startBtn.setDisable(value);
        stopBtn.setDisable(!value);
    }

    private void browseFile() {
        FileChooser fc = new FileChooser();
        fc.setTitle("Choose a video file");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Video", "*.mp4", "*.mkv", "*.avi", "*.mov", "*.ts", "*.webm", "*.flv"));
        File f = fc.showOpenDialog(fileField.getScene().getWindow());
        if (f != null) {
            fileField.setText(f.getAbsolutePath());
        }
    }
}
