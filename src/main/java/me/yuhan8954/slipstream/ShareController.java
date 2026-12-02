package me.yuhan8954.slipstream;

import com.sun.net.httpserver.HttpExchange;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.net.URI;
import java.util.concurrent.ExecutionException;

/** Desktop file picker, QR dialog, and lifecycle for one active share. */
final class ShareController implements AutoCloseable {
    private volatile ShareSession local;
    private ShareSession active;

    void handleLocal(HttpExchange exchange) throws IOException {
        ShareSession session = local;
        if (session == null) {
            try (exchange) {
                exchange.sendResponseHeaders(404, -1);
            }
            return;
        }
        session.handle(exchange);
    }

    void show(Component parent, String existingAddress, boolean internet) {
        if (internet && JOptionPane.showConfirmDialog(parent,
                "Internet sharing uses a third-party Cloudflare Quick Tunnel.\n"
                        + "Anyone with the secret link can download the selected file.\n"
                        + "The tunnel provider terminates public HTTPS. Continue?",
                "Internet sharing", JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) {
            return;
        }

        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Select a file to send to your phone");
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        if (chooser.showOpenDialog(parent) != JFileChooser.APPROVE_OPTION) return;

        ShareSession session;
        try {
            session = begin(chooser.getSelectedFile().toPath(), internet);
        } catch (IOException exception) {
            JOptionPane.showMessageDialog(parent, exception.getMessage(),
                    "Cannot share file", JOptionPane.ERROR_MESSAGE);
            return;
        }

        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(parent),
                internet ? "Internet Share" : "Local Share", Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);

        JLabel status = new JLabel(internet ? "Starting cloudflared..." : "Preparing QR code...",
                SwingConstants.CENTER);
        JLabel qr = new JLabel("", SwingConstants.CENTER);
        qr.setPreferredSize(new Dimension(320, 320));
        JTextField url = new JTextField(42);
        url.setEditable(false);
        JButton copy = new JButton("Copy Link");
        copy.setEnabled(false);
        copy.addActionListener(event -> Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(url.getText()), null));
        JButton stop = new JButton("Stop Sharing");
        stop.addActionListener(event -> dialog.dispose());

        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        JTextField name = new JTextField(session.filename());
        name.setEditable(false);
        JPanel top = new JPanel(new GridLayout(2, 1, 4, 4));
        top.add(name);
        top.add(status);
        panel.add(top, BorderLayout.NORTH);
        panel.add(qr, BorderLayout.CENTER);
        JPanel bottom = new JPanel(new BorderLayout(4, 4));
        bottom.add(url, BorderLayout.NORTH);
        JPanel buttons = new JPanel();
        buttons.add(copy);
        buttons.add(stop);
        bottom.add(buttons, BorderLayout.SOUTH);
        panel.add(bottom, BorderLayout.SOUTH);
        dialog.setContentPane(panel);
        dialog.pack();
        dialog.setLocationRelativeTo(parent);

        Timer timer = new Timer(500, event -> {
            if (session.isClosed()) {
                status.setText("Share expired or disconnected.");
                qr.setIcon(null);
                url.setText("");
                copy.setEnabled(false);
                ((Timer) event.getSource()).stop();
            }
        });
        timer.start();

        SwingWorker<URI, Void> worker = new SwingWorker<>() {
            @Override
            protected URI doInBackground() throws Exception {
                return internet ? session.startInternet() : session.localUrl(existingAddress);
            }

            @Override
            protected void done() {
                if (!dialog.isDisplayable()) return;
                try {
                    String link = get().toASCIIString();
                    if (session.isClosed()) throw new IOException("Share has closed.");
                    qr.setIcon(new ImageIcon(QrPopupViewer.createQrImage(link, 320, 320)));
                    url.setText(link);
                    url.setCaretPosition(0);
                    copy.setEnabled(true);
                    status.setText("Scan to download. Expires 15 minutes after selection.");
                } catch (Exception exception) {
                    timer.stop();
                    session.close();
                    Throwable cause = exception instanceof ExecutionException
                            ? exception.getCause() : exception;
                    status.setText("Could not start share. See error below.");
                    JOptionPane.showMessageDialog(dialog, cause.toString(),
                            "Sharing failed", JOptionPane.ERROR_MESSAGE);
                    dialog.dispose();
                }
            }
        };

        try {
            worker.execute();
            dialog.setVisible(true);
        } finally {
            timer.stop();
            close();
        }
    }

    private synchronized ShareSession begin(java.nio.file.Path path, boolean internet) throws IOException {
        close();
        active = new ShareSession(path);
        if (!internet) local = active;
        return active;
    }

    @Override
    public synchronized void close() {
        local = null;
        if (active != null) {
            active.close();
            active = null;
        }
    }
}
