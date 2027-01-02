package com.deskanywhere.ui;

import com.deskanywhere.ui.UiTheme.ButtonVariant;
import com.deskanywhere.ui.UiTheme.ModernButton;
import com.deskanywhere.ui.UiTheme.ModernTextField;
import com.deskanywhere.ui.UiTheme.SurfaceCard;
import com.deskanywhere.util.NetworkUtils;
import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;

/**
 * Reusable side panel providing bidirectional SHA-256 File Transfer,
 * 1-click Clipboard Synchronization, and Real-Time Chat for both Host and Client.
 */
public final class CollaborationDrawerPanel extends SurfaceCard {

    private static final DateTimeFormatter CHAT_TIME = DateTimeFormatter.ofPattern("HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private final Consumer<String> onSendChat;
    private final Consumer<Path> onSendFile;
    private final Runnable onSyncClipboard;
    private final Path downloadDir;

    private final ModernButton sendFileBtn = new ModernButton(
            "Gửi tệp", VectorIcons.of(VectorIcons.Kind.SEND), ButtonVariant.ACCENT);
    private final ModernButton openFolderBtn = new ModernButton(
            "Tệp nhận", VectorIcons.of(VectorIcons.Kind.FOLDER), ButtonVariant.SECONDARY);
    private final ModernButton syncClipBtn = new ModernButton(
            "Clipboard", VectorIcons.of(VectorIcons.Kind.COPY), ButtonVariant.SECONDARY);

    private final JLabel transferStatusLabel = new JLabel("Chưa có tiến trình truyền tệp");
    private final CleanProgressBar progressBar = new CleanProgressBar();

    private final JTextArea chatHistoryArea = new JTextArea();
    private final ModernTextField chatInputField = new ModernTextField("", "Nhập tin nhắn trao đổi...", 14, UiTheme.FONT_BODY);
    private final ModernButton sendChatBtn = new ModernButton(
            "Gửi", VectorIcons.of(VectorIcons.Kind.CHAT), ButtonVariant.PRIMARY);

    public CollaborationDrawerPanel(
            String title,
            Consumer<String> onSendChat,
            Consumer<Path> onSendFile,
            Runnable onSyncClipboard,
            Path downloadDir) {
        super(new BorderLayout(0, 12), 12, 16);
        this.onSendChat = onSendChat;
        this.onSendFile = onSendFile;
        this.onSyncClipboard = onSyncClipboard;
        this.downloadDir = downloadDir;

        buildContents(title);
        setSessionActive(false);
    }

    private void buildContents(String title) {
        JPanel topPanel = new JPanel();
        topPanel.setOpaque(false);
        topPanel.setLayout(new BoxLayout(topPanel, BoxLayout.Y_AXIS));

        JLabel heading = new JLabel(title);
        heading.setFont(UiTheme.FONT_SECTION);
        heading.setForeground(UiTheme.TEXT_PRIMARY);
        heading.setAlignmentX(LEFT_ALIGNMENT);
        topPanel.add(heading);
        topPanel.add(Box.createVerticalStrut(12));

        // File & Clipboard buttons
        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        btnRow.setOpaque(false);
        btnRow.setAlignmentX(LEFT_ALIGNMENT);

        sendFileBtn.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        openFolderBtn.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        syncClipBtn.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));

        sendFileBtn.addActionListener(e -> chooseAndSendFile());
        openFolderBtn.addActionListener(e -> openDownloadDirectory());
        syncClipBtn.addActionListener(e -> {
            if (onSyncClipboard != null) {
                onSyncClipboard.run();
            }
        });

        btnRow.add(sendFileBtn);
        btnRow.add(openFolderBtn);
        btnRow.add(syncClipBtn);
        topPanel.add(btnRow);
        topPanel.add(Box.createVerticalStrut(10));

        transferStatusLabel.setFont(UiTheme.FONT_SMALL);
        transferStatusLabel.setForeground(UiTheme.TEXT_SECONDARY);
        transferStatusLabel.setAlignmentX(LEFT_ALIGNMENT);
        topPanel.add(transferStatusLabel);
        topPanel.add(Box.createVerticalStrut(6));

        progressBar.setAlignmentX(LEFT_ALIGNMENT);
        topPanel.add(progressBar);

        add(topPanel, BorderLayout.NORTH);

        // Chat log center
        chatHistoryArea.setEditable(false);
        chatHistoryArea.setLineWrap(true);
        chatHistoryArea.setWrapStyleWord(true);
        chatHistoryArea.setFont(UiTheme.FONT_BODY);
        chatHistoryArea.setBackground(UiTheme.BG_INPUT);
        chatHistoryArea.setForeground(UiTheme.TEXT_PRIMARY);
        chatHistoryArea.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JScrollPane chatScroll = new JScrollPane(chatHistoryArea);
        chatScroll.setBorder(BorderFactory.createLineBorder(UiTheme.BORDER_SUBTLE));
        chatScroll.getViewport().setBackground(UiTheme.BG_INPUT);
        add(chatScroll, BorderLayout.CENTER);

        // Chat input bottom
        JPanel chatInputRow = new JPanel(new BorderLayout(8, 0));
        chatInputRow.setOpaque(false);
        chatInputField.addActionListener(e -> submitChat());
        sendChatBtn.addActionListener(e -> submitChat());
        chatInputRow.add(chatInputField, BorderLayout.CENTER);
        chatInputRow.add(sendChatBtn, BorderLayout.EAST);
        add(chatInputRow, BorderLayout.SOUTH);
    }

    public void setSessionActive(boolean active) {
        sendFileBtn.setEnabled(active);
        syncClipBtn.setEnabled(active);
        chatInputField.setEditable(active);
        sendChatBtn.setEnabled(active);
    }

    public void appendChatMessage(String sender, String message, long timestampMs, boolean local) {
        String ts = CHAT_TIME.format(Instant.ofEpochMilli(timestampMs));
        String line = "[" + ts + "] " + sender + ":\n" + message + "\n\n";
        chatHistoryArea.append(line);
        chatHistoryArea.setCaretPosition(chatHistoryArea.getDocument().getLength());
    }

    public void appendSystemNotice(String notice) {
        String ts = CHAT_TIME.format(Instant.now());
        chatHistoryArea.append("[" + ts + "] Hệ thống: " + notice + "\n\n");
        chatHistoryArea.setCaretPosition(chatHistoryArea.getDocument().getLength());
    }

    public void updateTransferProgress(String fileName, long doneBytes, long totalBytes, boolean outgoing) {
        double ratio = totalBytes > 0 ? Math.min(1.0, (double) doneBytes / totalBytes) : 1.0;
        int pct = (int) Math.round(ratio * 100.0);
        progressBar.setProgress(ratio, true);
        String dir = outgoing ? "Đang gửi " : "Đang nhận ";
        transferStatusLabel.setForeground(UiTheme.TEXT_PRIMARY);
        transferStatusLabel.setText(dir + fileName + " — " + pct + "% (" + NetworkUtils.formatBytes(doneBytes) + ")");
    }

    public void completeTransfer(String summary, boolean success) {
        progressBar.setProgress(success ? 1.0 : 0.0, success);
        transferStatusLabel.setForeground(success ? UiTheme.STATUS_LIVE : UiTheme.STATUS_DANGER);
        transferStatusLabel.setText(summary);
        appendSystemNotice(summary);
    }

    private void submitChat() {
        String msg = chatInputField.getText().trim();
        if (msg.isEmpty()) {
            return;
        }
        chatInputField.setText("");
        if (onSendChat != null) {
            onSendChat.accept(msg);
        }
    }

    private void chooseAndSendFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Chọn tệp tin gửi qua kênh TCP");
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION && onSendFile != null) {
            onSendFile.accept(chooser.getSelectedFile().toPath());
        }
    }

    private void openDownloadDirectory() {
        try {
            Files.createDirectories(downloadDir);
            Desktop.getDesktop().open(downloadDir.toFile());
        } catch (Exception ex) {
            appendSystemNotice("Thư mục tệp nhận: " + downloadDir);
        }
    }

    private static final class CleanProgressBar extends JPanel {
        private double ratio = 0.0;
        private boolean ok = true;

        CleanProgressBar() {
            setOpaque(false);
            setPreferredSize(new Dimension(240, 8));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 8));
        }

        void setProgress(double ratio, boolean ok) {
            this.ratio = Math.max(0.0, Math.min(1.0, ratio));
            this.ok = ok;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                UiTheme.enableAntialiasing(g2);
                int w = getWidth();
                int h = getHeight();
                g2.setColor(UiTheme.BG_INPUT);
                g2.fillRoundRect(0, 0, w, h, 6, 6);
                int fillW = (int) Math.round(w * ratio);
                if (fillW > 0) {
                    g2.setColor(ok ? UiTheme.ACCENT : UiTheme.STATUS_DANGER);
                    g2.fillRoundRect(0, 0, fillW, h, 6, 6);
                }
            } finally {
                g2.dispose();
            }
        }
    }
}
