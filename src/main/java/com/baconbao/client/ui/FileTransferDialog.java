package com.baconbao.client.ui;

import com.baconbao.common.util.FileTransferManager.TransferListener;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Frame;
import java.nio.file.Path;
import java.util.Locale;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;

/**
 * Displays live file transfer progress, throughput ({@code MB/s}), and SHA-256 verification status.
 */
public class FileTransferDialog extends JDialog implements TransferListener {

    private final JLabel fileLabel = new JLabel("No active transfer");
    private final JLabel speedLabel = new JLabel("0.00 MB/s");
    private final JProgressBar progressBar = new JProgressBar(0, 100);
    private final JLabel statusLabel = new JLabel("Waiting...");
    private final JButton closeButton = new JButton("Close");

    public FileTransferDialog(Frame owner) {
        super(owner, "File Transfer (64KB Chunks + SHA-256)", false);
        setSize(460, 190);
        setMinimumSize(new Dimension(420, 180));
        setLocationRelativeTo(owner);

        JPanel root = new JPanel(new BorderLayout(10, 10));
        root.setBorder(BorderFactory.createEmptyBorder(14, 16, 12, 16));

        JPanel top = new JPanel(new BorderLayout(8, 4));
        fileLabel.setFont(fileLabel.getFont().deriveFont(Font.BOLD, 13f));
        speedLabel.setFont(new Font(Font.MONOSPACED, Font.BOLD, 12));
        top.add(fileLabel, BorderLayout.CENTER);
        top.add(speedLabel, BorderLayout.EAST);
        root.add(top, BorderLayout.NORTH);

        progressBar.setStringPainted(true);
        root.add(progressBar, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout(8, 0));
        statusLabel.setFont(statusLabel.getFont().deriveFont(Font.BOLD));
        bottom.add(statusLabel, BorderLayout.CENTER);

        JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        closeButton.addActionListener(e -> setVisible(false));
        btnPanel.add(closeButton);
        bottom.add(btnPanel, BorderLayout.EAST);

        root.add(bottom, BorderLayout.SOUTH);
        setContentPane(root);
    }

    @Override
    public void onTransferStarted(int transferId, String fileName, long totalBytes, boolean upload) {
        SwingUtilities.invokeLater(() -> {
            String direction = upload ? "Uploading: " : "Downloading: ";
            fileLabel.setText(direction + fileName + " (" + formatSize(totalBytes) + ")");
            speedLabel.setText("0.00 MB/s");
            progressBar.setValue(0);
            progressBar.setString("0%");
            statusLabel.setForeground(new Color(144, 202, 249));
            statusLabel.setText(upload ? "Waiting for peer acceptance..." : "Receiving chunks...");
            if (!isVisible()) {
                setVisible(true);
            }
        });
    }

    @Override
    public void onTransferProgress(
            int transferId,
            String fileName,
            boolean upload,
            long transferredBytes,
            long totalBytes,
            double speedMBps) {
        SwingUtilities.invokeLater(() -> {
            int pct = (totalBytes <= 0) ? 100 : (int) Math.min(100, (transferredBytes * 100L) / totalBytes);
            progressBar.setValue(pct);
            progressBar.setString(pct + "%");
            speedLabel.setText(String.format(Locale.ROOT, "%.2f MB/s", speedMBps));
            statusLabel.setText(upload ? "Sending encrypted chunks..." : "Receiving & writing .part...");
        });
    }

    @Override
    public void onTransferCompleted(
            int transferId,
            String fileName,
            boolean upload,
            boolean verifiedOk,
            Path savedPath,
            String message) {
        SwingUtilities.invokeLater(() -> {
            if (verifiedOk) {
                progressBar.setValue(100);
                progressBar.setString("100%");
                statusLabel.setForeground(new Color(102, 187, 106));
                statusLabel.setText(savedPath != null
                        ? "SHA-256 Verified ✓  ->  " + savedPath.getFileName()
                        : "SHA-256 Verified ✓");
            } else {
                statusLabel.setForeground(new Color(239, 83, 80));
                statusLabel.setText("Failed: " + message);
            }
            if (!isVisible()) {
                setVisible(true);
            }
        });
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024.0));
    }
}
