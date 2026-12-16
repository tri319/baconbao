package com.baconbao.host.ui;

import com.baconbao.common.util.AuditLogger;
import com.baconbao.common.util.AuditLogger.AuditEntry;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.io.IOException;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.DefaultTableModel;

/**
 * Dialog displaying recorded session, permission, and file transfer audit events
 * from {@code netpulse_audit.csv}.
 */
public class AuditLogDialog extends JDialog {

    private static final String[] COLUMNS = {
        "Timestamp", "SessionId", "Role", "PeerInfo", "Mode", "Permission", "Event", "Details"
    };

    private final AuditLogger auditLogger;
    private final DefaultTableModel tableModel;

    public AuditLogDialog(Frame owner, AuditLogger auditLogger) {
        super(owner, "Audit Log — " + auditLogger.getCsvPath().getFileName(), false);
        this.auditLogger = auditLogger;
        this.tableModel = new DefaultTableModel(COLUMNS, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };

        setSize(900, 440);
        setMinimumSize(new Dimension(720, 320));
        setLocationRelativeTo(owner);

        JTable table = new JTable(tableModel);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN);

        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        root.add(new JScrollPane(table), BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        JButton refreshButton = new JButton("Làm mới");
        refreshButton.addActionListener(e -> reloadEntries());

        JButton clearButton = new JButton("Xóa log");
        clearButton.addActionListener(e -> clearEntries());

        JButton closeButton = new JButton("Đóng");
        closeButton.addActionListener(e -> setVisible(false));

        footer.add(refreshButton);
        footer.add(clearButton);
        footer.add(closeButton);
        root.add(footer, BorderLayout.SOUTH);

        setContentPane(root);
        reloadEntries();
    }

    public void reloadEntries() {
        tableModel.setRowCount(0);
        try {
            List<AuditEntry> entries = auditLogger.readAll();
            for (int i = entries.size() - 1; i >= 0; i--) {
                AuditEntry e = entries.get(i);
                tableModel.addRow(new Object[]{
                    e.timestamp(),
                    e.sessionId(),
                    e.role(),
                    e.peerInfo(),
                    e.mode(),
                    e.permission(),
                    e.event(),
                    e.details()
                });
            }
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(
                    this,
                    "Unable to read audit log: " + ex.getMessage(),
                    "Audit Log Error",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private void clearEntries() {
        int confirm = JOptionPane.showConfirmDialog(
                this,
                "Clear all audit log rows in " + auditLogger.getCsvPath() + "?",
                "Confirm Clear Audit Log",
                JOptionPane.YES_NO_OPTION);
        if (confirm != JOptionPane.YES_OPTION) {
            return;
        }
        try {
            auditLogger.clear();
            reloadEntries();
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(
                    this,
                    "Unable to clear audit log: " + ex.getMessage(),
                    "Audit Log Error",
                    JOptionPane.ERROR_MESSAGE);
        }
    }
}
