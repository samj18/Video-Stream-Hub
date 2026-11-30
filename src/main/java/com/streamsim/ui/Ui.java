package com.streamsim.ui;

import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Spinner;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.GridPane;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/** Small helpers shared by the panes. */
final class Ui {

    static final String CSS = Ui.class.getResource("/app.css").toExternalForm();
    static final Pattern SIZE = Pattern.compile("(\\d+)\\s*[xX]\\s*(\\d+)");

    private static final AtomicInteger PANES = new AtomicInteger();

    private Ui() {
    }

    /**
     * Default-port shift for each new tab (0, 10, 20 ...): the second sender suggests 8564 instead of 8554,
     * so two senders can run side by side without the user touching a port.
     */
    static int nextPortOffset() {
        return PANES.getAndIncrement() * 10;
    }

    static Label section(String title) {
        Label l = new Label(title);
        l.getStyleClass().add("section-title");
        return l;
    }

    /** Shows / hides a node and, inside a GridPane, the label in column 0 of the same row. */
    static void setVisible(Node n, boolean visible) {
        n.setVisible(visible);
        n.setManaged(visible);
        if (n.getParent() instanceof GridPane grid) {
            Integer row = GridPane.getRowIndex(n);
            for (Node sibling : grid.getChildren()) {
                Integer sr = GridPane.getRowIndex(sibling);
                if (sibling != n && sibling instanceof Label && (sr == null ? 0 : sr) == (row == null ? 0 : row)
                        && (GridPane.getColumnIndex(sibling) == null || GridPane.getColumnIndex(sibling) == 0)) {
                    sibling.setVisible(visible);
                    sibling.setManaged(visible);
                }
            }
        }
    }

    /** Reads an editable combo box (typed text included). */
    static String text(ComboBox<String> box) {
        String t = box.isEditable() ? box.getEditor().getText() : box.getValue();
        return t == null ? "" : t.trim();
    }

    /** Commits typed text of an editable spinner and returns its value. */
    static int value(Spinner<Integer> spinner) {
        if (spinner.isEditable()) {
            try {
                int typed = Integer.parseInt(spinner.getEditor().getText().trim());
                spinner.getValueFactory().setValue(typed);
            } catch (NumberFormatException ignored) {
                // keep the previous value
            }
        }
        return spinner.getValue();
    }

    static void copy(String s) {
        if (s == null || s.isBlank()) {
            return;
        }
        ClipboardContent c = new ClipboardContent();
        c.putString(s);
        Clipboard.getSystemClipboard().setContent(c);
    }

    static void alert(String message) {
        Alert a = new Alert(Alert.AlertType.WARNING, message);
        a.setHeaderText(null);
        a.getDialogPane().getStylesheets().add(CSS);
        a.show();
    }

    static String formatTime(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s >= 3600 ? String.format("%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
                : String.format("%02d:%02d", s / 60, s % 60);
    }
}
