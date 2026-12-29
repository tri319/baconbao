package com.dieukhientuxa.giaodien;

import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ButtonVariant;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ModernButton;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ModernTextField;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.SurfaceCard;
import com.dieukhientuxa.tienich.TienIchMang;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.datatransfer.DataFlavor;
import java.awt.dnd.DnDConstants;
import java.awt.dnd.DropTarget;
import java.awt.dnd.DropTargetAdapter;
import java.awt.dnd.DropTargetDragEvent;
import java.awt.dnd.DropTargetDropEvent;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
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
public final class NganTroChuyenTruyenTep extends SurfaceCard {

    private static final DateTimeFormatter CHAT_TIME = DateTimeFormatter.ofPattern("HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private final Consumer<String> onSendChat;
    private final Consumer<Path> onSendFile;
    private final Runnable onSyncClipboard;
    private final Path downloadDir;

    private final ModernButton sendFileBtn = new ModernButton(
            "Gửi tệp", BieuTuongVector.of(BieuTuongVector.Kind.SEND), ButtonVariant.ACCENT);
    private final ModernButton openFolderBtn = new ModernButton(
            "Tệp nhận", BieuTuongVector.of(BieuTuongVector.Kind.FOLDER), ButtonVariant.SECONDARY);
    private final ModernButton syncClipBtn = new ModernButton(
            "Clipboard", BieuTuongVector.of(BieuTuongVector.Kind.COPY), ButtonVariant.SECONDARY);
    private final ModernButton voiceCallBtn = new ModernButton(
            "Đàm thoại", BieuTuongVector.of(BieuTuongVector.Kind.MIC), ButtonVariant.SECONDARY);
    private final JPanel btnRow = new JPanel(new GridLayout(1, 3, 6, 6));
    private Runnable onToggleVoice;

    private final JLabel headingLabel = new JLabel();
    private final JLabel transferStatusLabel = new JLabel("Kéo-thả tệp vào đây để gửi (SHA-256)");
    private boolean sessionActive = false;
    private boolean fileTransferEnabled = false;
    private boolean darkStudio = false;
    private static final int MAX_CHAT_CHARS = 120_000;
    private final CleanProgressBar progressBar = new CleanProgressBar();

    private final JTextArea chatHistoryArea = new JTextArea();
    private JScrollPane chatScroll;
    private final ModernTextField chatInputField = new ModernTextField("", "Nhập tin nhắn trao đổi...", 14, ChuDeGiaoDien.FONT_BODY);
    private final ModernButton sendChatBtn = new ModernButton(
            "Gửi", BieuTuongVector.of(BieuTuongVector.Kind.CHAT), ButtonVariant.PRIMARY);

    public NganTroChuyenTruyenTep(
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
        installFileDropTarget();
        setSessionActive(false);
    }

    private void installFileDropTarget() {
        attachDropTarget(this);
        attachDropTarget(chatScroll);
        attachDropTarget(chatHistoryArea);
        attachDropTarget(chatInputField);
    }

    private void attachDropTarget(Component component) {
        if (component == null) {
            return;
        }
        new DropTarget(component, DnDConstants.ACTION_COPY, new DropTargetAdapter() {
            private boolean canAccept(DropTargetDragEvent dtde) {
                return fileTransferEnabled
                        && onSendFile != null
                        && dtde.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
            }

            @Override
            public void dragEnter(DropTargetDragEvent dtde) {
                if (canAccept(dtde)) {
                    dtde.acceptDrag(DnDConstants.ACTION_COPY);
                } else {
                    dtde.rejectDrag();
                }
            }

            @Override
            public void dragOver(DropTargetDragEvent dtde) {
                if (canAccept(dtde)) {
                    dtde.acceptDrag(DnDConstants.ACTION_COPY);
                } else {
                    dtde.rejectDrag();
                }
            }

            @Override
            @SuppressWarnings("unchecked")
            public void drop(DropTargetDropEvent dtde) {
                try {
                    if (!fileTransferEnabled || onSendFile == null || !dtde.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                        dtde.rejectDrop();
                        return;
                    }
                    dtde.acceptDrop(DnDConstants.ACTION_COPY);
                    Object data = dtde.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                    int sentCount = 0;
                    int skippedCount = 0;
                    if (data instanceof List<?> list) {
                        for (Object item : list) {
                            if (item instanceof File f) {
                                Path p = f.toPath();
                                if (Files.isRegularFile(p)) {
                                    onSendFile.accept(p);
                                    sentCount++;
                                } else {
                                    skippedCount++;
                                }
                            } else {
                                skippedCount++;
                            }
                        }
                    }
                    if (skippedCount > 0) {
                        appendSystemNotice(sentCount == 0
                                ? "Chỉ hỗ trợ kéo-thả tệp tin (chưa hỗ trợ kéo-thả thư mục)."
                                : "Đã bỏ qua " + skippedCount + " thư mục/mục không phải tệp tin.");
                    }
                    dtde.dropComplete(true);
                } catch (Exception ex) {
                    dtde.dropComplete(false);
                }
            }
        }, true);
    }

    private void buildContents(String title) {
        JPanel topPanel = new JPanel();
        topPanel.setOpaque(false);
        topPanel.setLayout(new BoxLayout(topPanel, BoxLayout.Y_AXIS));

        headingLabel.setText(title);
        headingLabel.setFont(ChuDeGiaoDien.FONT_SECTION);
        headingLabel.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        headingLabel.setAlignmentX(LEFT_ALIGNMENT);
        topPanel.add(headingLabel);
        topPanel.add(Box.createVerticalStrut(12));

        // File, Clipboard & VoIP buttons in clean symmetrical grid
        btnRow.setOpaque(false);
        btnRow.setAlignmentX(LEFT_ALIGNMENT);
        btnRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 84));

        sendFileBtn.setBorder(BorderFactory.createEmptyBorder(7, 8, 7, 8));
        openFolderBtn.setBorder(BorderFactory.createEmptyBorder(7, 8, 7, 8));
        syncClipBtn.setBorder(BorderFactory.createEmptyBorder(7, 8, 7, 8));
        voiceCallBtn.setBorder(BorderFactory.createEmptyBorder(7, 8, 7, 8));
        voiceCallBtn.setToolTipText("Bật/tắt Đàm thoại giọng nói 2 chiều (AES-256-GCM)");

        sendFileBtn.addActionListener(e -> chooseAndSendFile());
        openFolderBtn.addActionListener(e -> openDownloadDirectory());
        syncClipBtn.addActionListener(e -> {
            if (onSyncClipboard != null) {
                onSyncClipboard.run();
            }
        });
        voiceCallBtn.addActionListener(e -> {
            if (onToggleVoice != null) {
                onToggleVoice.run();
            }
        });

        btnRow.add(sendFileBtn);
        btnRow.add(openFolderBtn);
        btnRow.add(syncClipBtn);
        topPanel.add(btnRow);
        topPanel.add(Box.createVerticalStrut(10));

        transferStatusLabel.setFont(ChuDeGiaoDien.FONT_SMALL);
        transferStatusLabel.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        transferStatusLabel.setToolTipText(transferStatusLabel.getText());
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
        chatHistoryArea.setFont(ChuDeGiaoDien.FONT_BODY);
        chatHistoryArea.setBackground(ChuDeGiaoDien.BG_INPUT);
        chatHistoryArea.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        chatHistoryArea.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        chatScroll = new JScrollPane(chatHistoryArea);
        chatScroll.setBorder(BorderFactory.createLineBorder(ChuDeGiaoDien.BORDER_SUBTLE));
        chatScroll.getViewport().setBackground(ChuDeGiaoDien.BG_INPUT);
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

    public void setDarkStudioTheme(boolean dark) {
        this.darkStudio = dark;
        if (dark) {
            setSurfaceColors(ChuDeGiaoDien.STUDIO_CARD, ChuDeGiaoDien.STUDIO_BORDER);
            headingLabel.setForeground(ChuDeGiaoDien.STUDIO_TEXT_PRIMARY);
            transferStatusLabel.setForeground(ChuDeGiaoDien.STUDIO_TEXT_SECONDARY);
            sendFileBtn.setVariant(ButtonVariant.SECONDARY);
            chatHistoryArea.setBackground(ChuDeGiaoDien.STUDIO_BG);
            chatHistoryArea.setForeground(ChuDeGiaoDien.STUDIO_TEXT_PRIMARY);
            if (chatScroll != null) {
                chatScroll.setBorder(BorderFactory.createLineBorder(ChuDeGiaoDien.STUDIO_BORDER));
                chatScroll.getViewport().setBackground(ChuDeGiaoDien.STUDIO_BG);
            }
        } else {
            setSurfaceColors(ChuDeGiaoDien.BG_CARD, ChuDeGiaoDien.BORDER_SUBTLE);
            headingLabel.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
            transferStatusLabel.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
            sendFileBtn.setVariant(ButtonVariant.ACCENT);
            chatHistoryArea.setBackground(ChuDeGiaoDien.BG_INPUT);
            chatHistoryArea.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
            if (chatScroll != null) {
                chatScroll.setBorder(BorderFactory.createLineBorder(ChuDeGiaoDien.BORDER_SUBTLE));
                chatScroll.getViewport().setBackground(ChuDeGiaoDien.BG_INPUT);
            }
        }
        sendFileBtn.setDarkTheme(dark);
        openFolderBtn.setDarkTheme(dark);
        syncClipBtn.setDarkTheme(dark);
        voiceCallBtn.setDarkTheme(dark);
        sendChatBtn.setDarkTheme(dark);
        chatInputField.setDarkTheme(dark);
        progressBar.setDarkStudio(dark);
        repaint();
    }

    public void configureVoiceControl(Runnable onToggleVoice) {
        this.onToggleVoice = onToggleVoice;
        btnRow.removeAll();
        if (onToggleVoice != null) {
            btnRow.setLayout(new GridLayout(2, 2, 6, 6));
            btnRow.add(sendFileBtn);
            btnRow.add(openFolderBtn);
            btnRow.add(syncClipBtn);
            btnRow.add(voiceCallBtn);
        } else {
            btnRow.setLayout(new GridLayout(1, 3, 6, 6));
            btnRow.add(sendFileBtn);
            btnRow.add(openFolderBtn);
            btnRow.add(syncClipBtn);
        }
        btnRow.revalidate();
        btnRow.repaint();
    }

    public void updateVoiceButtonState(boolean active) {
        voiceCallBtn.setVariant(active ? ButtonVariant.ACCENT : ButtonVariant.SECONDARY);
        voiceCallBtn.setText(active ? "Đang gọi" : "Đàm thoại");
    }

    public void setSessionActive(boolean active) {
        setSessionCapabilities(active, active, active, active);
    }

    public void setSessionCapabilities(boolean canChat, boolean canFile, boolean canClipboard, boolean canVoice) {
        this.sessionActive = canChat;
        this.fileTransferEnabled = canFile;
        sendFileBtn.setEnabled(canFile);
        syncClipBtn.setEnabled(canClipboard);
        voiceCallBtn.setEnabled(canVoice);
        if (!canVoice) {
            updateVoiceButtonState(false);
        }
        chatInputField.setEditable(canChat);
        sendChatBtn.setEnabled(canChat);
    }

    public void appendChatMessage(String sender, String message, long timestampMs, boolean local) {
        String ts = CHAT_TIME.format(Instant.ofEpochMilli(timestampMs));
        String line = "[" + ts + "] " + sender + ":\n" + message + "\n\n";
        appendBoundedChatText(line);
    }

    public void appendSystemNotice(String notice) {
        String ts = CHAT_TIME.format(Instant.now());
        appendBoundedChatText("[" + ts + "] Hệ thống: " + notice + "\n\n");
    }

    private void appendBoundedChatText(String text) {
        chatHistoryArea.append(text);
        int len = chatHistoryArea.getDocument().getLength();
        if (len > MAX_CHAT_CHARS) {
            try {
                chatHistoryArea.getDocument().remove(0, len - (MAX_CHAT_CHARS - 20_000));
            } catch (Exception ignored) {
            }
        }
        chatHistoryArea.setCaretPosition(chatHistoryArea.getDocument().getLength());
    }

    public void updateTransferProgress(String fileName, long doneBytes, long totalBytes, boolean outgoing) {
        double ratio = totalBytes > 0 ? Math.min(1.0, (double) doneBytes / totalBytes) : 1.0;
        int pct = (int) Math.round(ratio * 100.0);
        progressBar.setProgress(ratio, true);
        String dir = outgoing ? "Đang gửi " : "Đang nhận ";
        String text = dir + fileName + " — " + pct + "% (" + TienIchMang.formatBytes(doneBytes) + ")";
        transferStatusLabel.setForeground(darkStudio ? ChuDeGiaoDien.STUDIO_TEXT_PRIMARY : ChuDeGiaoDien.TEXT_PRIMARY);
        transferStatusLabel.setText(text);
        transferStatusLabel.setToolTipText(text);
    }

    public void completeTransfer(String summary, boolean success) {
        progressBar.setProgress(success ? 1.0 : 0.0, success);
        Color okColor = darkStudio ? ChuDeGiaoDien.STATUS_LIVE_DARK : ChuDeGiaoDien.STATUS_LIVE;
        transferStatusLabel.setForeground(success ? okColor : ChuDeGiaoDien.STATUS_DANGER);
        transferStatusLabel.setText(summary);
        transferStatusLabel.setToolTipText(summary);
        appendSystemNotice(summary);
    }

    private void submitChat() {
        if (!sessionActive) {
            return;
        }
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
        if (!fileTransferEnabled || onSendFile == null) {
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Chọn tệp tin gửi qua kênh TCP");
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            Path selected = chooser.getSelectedFile().toPath();
            if (Files.isRegularFile(selected)) {
                onSendFile.accept(selected);
            } else {
                appendSystemNotice("Vui lòng chọn một tệp tin hợp lệ (không phải thư mục).");
            }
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
        private boolean dark = false;

        CleanProgressBar() {
            setOpaque(false);
            setPreferredSize(new Dimension(240, 6));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 6));
        }

        void setDarkStudio(boolean dark) {
            this.dark = dark;
            repaint();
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
                ChuDeGiaoDien.enableAntialiasing(g2);
                int w = getWidth();
                int h = getHeight();
                g2.setColor(dark ? ChuDeGiaoDien.STUDIO_RAISED : ChuDeGiaoDien.BG_ELEVATED);
                g2.fillRoundRect(0, 0, w, h, 4, 4);
                int fillW = (int) Math.round(w * ratio);
                if (fillW > 0) {
                    g2.setColor(ok ? ChuDeGiaoDien.ACCENT : ChuDeGiaoDien.STATUS_DANGER);
                    g2.fillRoundRect(0, 0, fillW, h, 4, 4);
                }
            } finally {
                g2.dispose();
            }
        }
    }
}
