package com.streamsim.ui;

import com.streamsim.capture.DeviceService;
import com.streamsim.config.StreamSimProperties;
import com.streamsim.service.ReceiverSession;
import com.streamsim.service.SenderSession;
import com.streamsim.service.SessionManager;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.stage.Stage;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The window: a tab per sender and per receiver ("+ Sender", "+ Receiver"), any number of each.
 * {@code @Lazy} so the controls are created on the FX thread (first getBean in FxApp.start), not during Spring startup.
 */
@Lazy
@Component
public class MainView {

    private final SessionManager manager;
    private final DeviceService devices;
    private final StreamSimProperties props;

    private final TabPane tabs = new TabPane();
    private final List<SenderPane> senders = new ArrayList<>();
    private final List<ReceiverPane> receivers = new ArrayList<>();
    private int senderCount;
    private int receiverCount;

    // hot-plug (FX thread only): what the last scan saw
    private List<String> knownAddresses = List.of();
    private ScheduledExecutorService watcher;

    public MainView(SessionManager manager, DeviceService devices, StreamSimProperties props) {
        this.manager = manager;
        this.devices = devices;
        this.props = props;
    }

    public void show(Stage stage) {
        Button addSender = new Button("+ Sender");
        addSender.setOnAction(e -> addSender());
        Button addReceiver = new Button("+ Receiver");
        addReceiver.setOnAction(e -> addReceiver());
        Label hint = new Label("Each tab is an independent stream. Close a tab to stop and remove it.");
        hint.getStyleClass().add("status-label");
        HBox bar = new HBox(10, addSender, addReceiver, hint);
        bar.setPadding(new Insets(8, 12, 0, 12));
        bar.setAlignment(javafx.geometry.Pos.CENTER_LEFT);

        BorderPane root = new BorderPane();
        root.setTop(bar);
        root.setCenter(tabs);

        addSender();
        addReceiver();
        tabs.getSelectionModel().select(0);

        Scene scene = new Scene(root, 1320, 800);
        scene.getStylesheets().add(Ui.CSS);
        stage.setTitle("Stream Hub");
        stage.setScene(scene);
        stage.setOnCloseRequest(e -> {
            if (watcher != null) {
                watcher.shutdownNow();
            }
            for (SenderPane s : senders) {
                s.close();
            }
            for (ReceiverPane r : receivers) {
                r.close();
            }
        });
        stage.show();
        startHardwareWatcher();
    }

    private void addSender() {
        int n = ++senderCount;
        SenderPane pane = new SenderPane(manager.newSender("Sender " + n), manager, devices, props);
        Tab tab = new Tab("Sender " + n, pane);
        tab.setOnClosed(e -> {
            senders.remove(pane);
            pane.close();
        });
        senders.add(pane);
        tabs.getTabs().add(tab);
        tabs.getSelectionModel().select(tab);
        pane.initialize();
    }

    private void addReceiver() {
        int n = ++receiverCount;
        ReceiverPane pane = new ReceiverPane(manager.newReceiver("Receiver " + n), manager, devices, props);
        Tab tab = new Tab("Receiver " + n, pane);
        tab.setOnClosed(e -> {
            receivers.remove(pane);
            pane.close();
        });
        receivers.add(pane);
        tabs.getTabs().add(tab);
        tabs.getSelectionModel().select(tab);
        pane.initialize();
    }

    /**
     * Notices webcams plugged in and IP addresses that appear (Wi-Fi / VPN / DHCP) after the app started, for
     * every tab at once. Network interfaces are cheap to read (every 3 s); the webcam list needs a small helper
     * process, so it is scanned once for all senders every 5 s, and only while no sender is streaming
     * (a busy camera can fail to enumerate).
     */
    private void startHardwareWatcher() {
        watcher = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "hardware-watch");
            t.setDaemon(true);
            return t;
        });
        watcher.scheduleWithFixedDelay(() -> {
            try {
                List<String> addrs = devices.localAddresses();
                Platform.runLater(() -> {
                    if (!addrs.equals(knownAddresses)) {
                        knownAddresses = addrs;
                        senders.forEach(s -> s.applyAddresses(addrs));
                        receivers.forEach(r -> r.applyAddresses(addrs));
                    }
                });
            } catch (RuntimeException ignored) {
                // never let one failed scan stop the watcher
            }
        }, 3, 3, TimeUnit.SECONDS);
        watcher.scheduleWithFixedDelay(() -> {
            // UI state is read on the FX thread; the (slower) scan itself runs here on the watcher thread
            CompletableFuture<Boolean> wanted = new CompletableFuture<>();
            Platform.runLater(() -> wanted.complete(senders.stream().noneMatch(SenderPane::isRunning)
                    && senders.stream().anyMatch(SenderPane::wantsWebcamScan)));
            try {
                if (!wanted.get(2, TimeUnit.SECONDS)) {
                    return;
                }
                List<String> items = devices.listWebcams();
                Platform.runLater(() -> senders.forEach(s -> s.applyWebcams(items)));
            } catch (Exception ignored) {
                // never let one failed scan stop the watcher
            }
        }, 5, 5, TimeUnit.SECONDS);
    }
}
