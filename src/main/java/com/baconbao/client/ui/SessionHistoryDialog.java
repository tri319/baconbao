package com.baconbao.client.ui;

import com.baconbao.common.protocol.DbQueryPayloadCodec;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AuditQueryRequest;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AuditQueryResponse;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AuditRecord;
import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.TcpCodec;
import com.baconbao.common.protocol.TcpPacket;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;

/**
 * Dialog displaying session and audit history queried directly from SQL Server via Relay
 * ({@link PacketType#AUDIT_QUERY_REQ} / {@link PacketType#AUDIT_QUERY_RES}) with Host ID filtering.
 */
public class SessionHistoryDialog extends JDialog {

    private static final int CONNECT_TIMEOUT_MS = 3_000;
    private static final String[] COLUMNS = {
        "Thời gian (UTC)", "Session ID", "Host ID", "Role", "Peer / IP", "Mode", "Permission", "Sự kiện", "Chi tiết"
    };

    private final String relayIp;
    private final int relayTcpPort;

    private final JTextField hostFilterField = new JTextField(16);
    private final JComboBox<Integer> limitCombo = new JComboBox<>(new Integer[] {50, 100, 250, 500});
    private final JButton refreshButton = new JButton("Làm mới");
    private final JLabel statusLabel = new JLabel("Sẵn sàng truy vấn SQL Server.");
    private final DefaultTableModel tableModel = new DefaultTableModel(COLUMNS, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTable historyTable = new JTable(tableModel);

    public SessionHistoryDialog(Frame owner, String relayIp, int relayTcpPort, String adminLabel) {
        super(owner, buildTitle(adminLabel), false);
        this.relayIp = relayIp;
        this.relayTcpPort = relayTcpPort;
        initUi();
        refreshHistory();
    }

    private static String buildTitle(String adminLabel) {
        if (adminLabel == null || adminLabel.isBlank()) {
            return "Lịch sử phiên & Audit (SQL Server)";
        }
        return "Lịch sử phiên & Audit (SQL Server) — " + adminLabel;
    }

    private void initUi() {
        setLayout(new BorderLayout(8, 8));
        setMinimumSize(new Dimension(920, 480));
        setSize(980, 540);
        setLocationRelativeTo(getOwner());

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        topBar.setBorder(BorderFactory.createEmptyBorder(6, 10, 0, 10));
        topBar.add(new JLabel("Lọc theo Host ID:"));
        hostFilterField.addActionListener(e -> refreshHistory());
        topBar.add(hostFilterField);
        topBar.add(new JLabel("Số bản ghi:"));
        limitCombo.setSelectedItem(100);
        topBar.add(limitCombo);
        refreshButton.addActionListener(e -> refreshHistory());
        topBar.add(refreshButton);
        add(topBar, BorderLayout.NORTH);

        historyTable.setAutoCreateRowSorter(true);
        historyTable.setFillsViewportHeight(true);
        historyTable.setRowHeight(24);
        configureColumnWidths();

        JScrollPane scrollPane = new JScrollPane(historyTable);
        scrollPane.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));
        add(scrollPane, BorderLayout.CENTER);

        JPanel bottomBar = new JPanel(new BorderLayout(8, 8));
        bottomBar.setBorder(BorderFactory.createEmptyBorder(0, 12, 10, 12));
        bottomBar.add(statusLabel, BorderLayout.WEST);

        JButton closeButton = new JButton("Đóng");
        closeButton.addActionListener(e -> dispose());
        JPanel closeWrap = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        closeWrap.add(closeButton);
        bottomBar.add(closeWrap, BorderLayout.EAST);
        add(bottomBar, BorderLayout.SOUTH);
    }

    private void configureColumnWidths() {
        int[] widths = {145, 75, 95, 65, 130, 75, 95, 130, 220};
        for (int i = 0; i < widths.length && i < historyTable.getColumnModel().getColumnCount(); i++) {
            historyTable.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
    }

    public void refreshHistory() {
        String filter = hostFilterField.getText().trim();
        Integer selectedLimit = (Integer) limitCombo.getSelectedItem();
        int limit = selectedLimit == null ? 100 : selectedLimit;

        refreshButton.setEnabled(false);
        statusLabel.setForeground(new Color(200, 200, 200));
        statusLabel.setText("Đang truy vấn SQL Server qua Relay (" + relayIp + ":" + relayTcpPort + ")...");

        Thread queryThread = new Thread(() -> {
            try {
                AuditQueryResponse res = queryHistory(relayIp, relayTcpPort, filter, limit);
                SwingUtilities.invokeLater(() -> applyResponse(res));
            } catch (IOException ex) {
                SwingUtilities.invokeLater(() -> {
                    refreshButton.setEnabled(true);
                    statusLabel.setForeground(new Color(235, 110, 95));
                    statusLabel.setText("Không thể truy vấn Relay: " + ex.getMessage());
                });
            }
        }, "BaconBao-AuditQuery");
        queryThread.setDaemon(true);
        queryThread.start();
    }

    private void applyResponse(AuditQueryResponse res) {
        refreshButton.setEnabled(true);
        tableModel.setRowCount(0);
        for (AuditRecord rec : res.records()) {
            tableModel.addRow(new Object[] {
                rec.eventTime(),
                rec.sessionId(),
                rec.hostId(),
                rec.role(),
                rec.peerInfo(),
                rec.mode(),
                rec.permission(),
                rec.eventType(),
                rec.details()
            });
        }
        statusLabel.setForeground(res.dbAvailable() ? new Color(95, 200, 125) : new Color(240, 180, 80));
        statusLabel.setText(res.message());
    }

    /**
     * Sends {@link PacketType#AUDIT_QUERY_REQ} to the Relay Server and decodes {@link PacketType#AUDIT_QUERY_RES}.
     */
    public static AuditQueryResponse queryHistory(
            String relayIp,
            int relayTcpPort,
            String hostIdFilter,
            int limit) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(relayIp, relayTcpPort), CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(5_000);
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));

            byte[] reqBytes = DbQueryPayloadCodec.encodeAuditQueryRequest(new AuditQueryRequest(hostIdFilter, limit));
            TcpCodec.write(out, new TcpPacket(PacketType.AUDIT_QUERY_REQ, reqBytes));
            TcpPacket response = TcpCodec.read(in);
            try {
                TcpCodec.write(out, new TcpPacket(PacketType.EXIT));
            } catch (IOException ignored) {
            }
            if (response.getType() != PacketType.AUDIT_QUERY_RES) {
                throw new IOException("Unexpected response packet: " + response.getType());
            }
            return DbQueryPayloadCodec.decodeAuditQueryResponse(response.getPayload());
        }
    }
}
