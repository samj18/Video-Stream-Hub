package com.streamsim.ui;

import com.streamsim.output.OutputInfo;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ChoiceDialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Live list of outputs (URL, fps, bitrate, viewers) with "Copy URLs" and, for RTP outputs, the SDP. */
final class OutputsInfoView extends VBox {

    private final TextArea lines = new TextArea();
    private final TextArea sdpArea = new TextArea();
    private final Button copyBtn = new Button("Copy URLs");
    private final Button saveSdpBtn = new Button("Save SDP file...");
    private final Label sdpLabel = new Label("SDP for VLC (RTP outputs):");
    private List<OutputInfo> last = List.of();

    OutputsInfoView(int rows) {
        super(8);
        lines.setEditable(false);
        lines.setPrefRowCount(rows);
        lines.setStyle("-fx-font-family: monospace;");
        lines.setPromptText("URLs and live statistics of the outputs appear here after Start");
        sdpArea.setEditable(false);
        sdpArea.setPrefRowCount(7);
        sdpArea.setStyle("-fx-font-family: monospace;");
        copyBtn.setOnAction(e -> Ui.copy(urls()));
        saveSdpBtn.setOnAction(e -> saveSdp());
        HBox buttons = new HBox(8, copyBtn, saveSdpBtn);
        getChildren().addAll(lines, buttons, sdpLabel, sdpArea);
        setPadding(new Insets(0));
        showSdp(false);
    }

    private void showSdp(boolean visible) {
        for (javafx.scene.Node n : new javafx.scene.Node[]{sdpLabel, sdpArea, saveSdpBtn}) {
            n.setVisible(visible);
            n.setManaged(visible);
        }
    }

    void clear() {
        last = List.of();
        lines.clear();
        sdpArea.clear();
        showSdp(false);
    }

    /** Call on the FX thread. */
    void update(List<OutputInfo> infos) {
        last = infos;
        StringBuilder sb = new StringBuilder();
        StringBuilder sdps = new StringBuilder();
        for (OutputInfo i : infos) {
            if (i.error() != null) {
                sb.append(String.format(Locale.ROOT, "%-14s FAILED: %s%n", i.label(), i.error()));
                continue;
            }
            sb.append(String.format(Locale.ROOT, "%-14s %s%n", i.label(), i.url() == null ? "starting..." : i.url()));
            sb.append(String.format(Locale.ROOT, "               %s   %.1f fps   %.0f kbps   %d client(s)%n",
                    i.encoder(), i.fps(), i.kbps(), i.clients()));
            if (i.sdp() != null) {
                if (sdps.length() > 0) {
                    sdps.append("\n");
                }
                sdps.append(i.sdp());
            }
        }
        if (lines.getSelectedText().isEmpty()) {          // do not destroy a selection the user is copying
            lines.setText(sb.toString());
        }
        boolean hasSdp = sdps.length() > 0;
        showSdp(hasSdp);
        if (hasSdp && sdpArea.getSelectedText().isEmpty() && !sdps.toString().equals(sdpArea.getText())) {
            sdpArea.setText(sdps.toString());
        }
    }

    private String urls() {
        StringBuilder sb = new StringBuilder();
        for (OutputInfo i : last) {
            if (i.url() != null && i.error() == null) {
                sb.append(i.url()).append('\n');
            }
        }
        return sb.toString();
    }

    private void saveSdp() {
        List<OutputInfo> withSdp = new ArrayList<>();
        for (OutputInfo i : last) {
            if (i.sdp() != null) {
                withSdp.add(i);
            }
        }
        if (withSdp.isEmpty()) {
            Ui.alert("The SDP is generated once the encoder produced the first frame.");
            return;
        }
        OutputInfo chosen = withSdp.get(0);
        if (withSdp.size() > 1) {
            List<String> labels = new ArrayList<>();
            for (OutputInfo i : withSdp) {
                labels.add(i.label());
            }
            ChoiceDialog<String> dlg = new ChoiceDialog<>(labels.get(0), labels);
            dlg.setHeaderText(null);
            dlg.setContentText("Save the SDP of:");
            dlg.getDialogPane().getStylesheets().add(Ui.CSS);
            Optional<String> pick = dlg.showAndWait();
            if (pick.isEmpty()) {
                return;
            }
            for (OutputInfo i : withSdp) {
                if (i.label().equals(pick.get())) {
                    chosen = i;
                }
            }
        }
        FileChooser fc = new FileChooser();
        fc.setInitialFileName("stream.sdp");
        File f = fc.showSaveDialog(getScene().getWindow());
        if (f != null) {
            try {
                Files.writeString(f.toPath(), chosen.sdp(), StandardCharsets.US_ASCII);
            } catch (IOException e) {
                Ui.alert("Cannot save: " + e.getMessage());
            }
        }
    }
}
