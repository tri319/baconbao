package com.baconbao.client.ui;

import com.baconbao.common.protocol.DbQueryPayloadCodec;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AdminLoginRequest;
import com.baconbao.common.protocol.DbQueryPayloadCodec.AdminLoginResponse;
import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.TcpCodec;
import com.baconbao.common.protocol.TcpPacket;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Optional;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

/**
 * Modal dialog that authenticates an Admin user against the Relay's SQL Server {@code dbo.Users}
 * table using {@link PacketType#ADMIN_LOGIN_REQ} / {@link PacketType#ADMIN_LOGIN_RES}.
 */
public class AdminLoginDialog extends JDialog {

    private static final int CONNECT_TIMEOUT_MS = 3_000;

    private final String relayIp;
    private final int relayTcpPort;

    private final JTextField usernameField = new JTextField("admin", 18);
    private final JPasswordField passwordField = new JPasswordField(18);
    private final JLabel statusLabel = new JLabel("Nhập tài khoản Admin để xác thực qua SQL Server.");
    private final JButton loginButton = new JButton("Đăng nhập");
    private final JButton cancelButton = new JButton("Đóng");

    private AdminLoginResponse authenticatedAdmin;

    public AdminLoginDialog(Frame owner, String relayIp, int relayTcpPort) {
        super(owner, "Đăng nhập Admin (SQL Server)", true);
        this.relayIp = relayIp;
        this.relayTcpPort = relayTcpPort;
        initUi();
    }

    private void initUi() {
        setLayout(new BorderLayout(10, 10));
        setResizable(false);

        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(14, 16, 6, 16));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(4, 6, 4, 6);
        gbc.anchor = GridBagConstraints.WEST;

        gbc.gridx = 0;
        gbc.gridy = 0;
        form.add(new JLabel("Relay Server:"), gbc);
        gbc.gridx = 1;
        form.add(new JLabel(relayIp + ":" + relayTcpPort), gbc);

        gbc.gridx = 0;
        gbc.gridy = 1;
        form.add(new JLabel("Username:"), gbc);
        gbc.gridx = 1;
        form.add(usernameField, gbc);

        gbc.gridx = 0;
        gbc.gridy = 2;
        form.add(new JLabel("Password:"), gbc);
        gbc.gridx = 1;
        form.add(passwordField, gbc);

        gbc.gridx = 0;
        gbc.gridy = 3;
        gbc.gridwidth = 2;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        form.add(statusLabel, gbc);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        loginButton.addActionListener(e -> submitLogin());
        cancelButton.addActionListener(e -> dispose());
        actions.add(cancelButton);
        actions.add(loginButton);

        getRootPane().setDefaultButton(loginButton);
        add(form, BorderLayout.CENTER);
        add(actions, BorderLayout.SOUTH);
        pack();
        setLocationRelativeTo(getOwner());
    }

    private void submitLogin() {
        String username = usernameField.getText().trim();
        String password = new String(passwordField.getPassword());
        if (username.isEmpty() || password.isEmpty()) {
            statusLabel.setForeground(new Color(235, 110, 95));
            statusLabel.setText("Vui lòng nhập đầy đủ username và password.");
            return;
        }

        setBusy(true, "Đang xác thực qua Relay Server...");
        Thread worker = new Thread(() -> {
            try {
                AdminLoginResponse response = authenticate(relayIp, relayTcpPort, username, password);
                SwingUtilities.invokeLater(() -> {
                    setBusy(false, response.message());
                    if (response.authenticated()) {
                        this.authenticatedAdmin = response;
                        statusLabel.setForeground(new Color(95, 200, 125));
                        dispose();
                    } else {
                        statusLabel.setForeground(new Color(235, 110, 95));
                    }
                });
            } catch (IOException ex) {
                SwingUtilities.invokeLater(() -> {
                    setBusy(false, "Lỗi kết nối Relay: " + ex.getMessage());
                    statusLabel.setForeground(new Color(235, 110, 95));
                });
            }
        }, "BaconBao-AdminLogin");
        worker.setDaemon(true);
        worker.start();
    }

    private void setBusy(boolean busy, String status) {
        usernameField.setEnabled(!busy);
        passwordField.setEnabled(!busy);
        loginButton.setEnabled(!busy);
        statusLabel.setForeground(new Color(200, 200, 200));
        statusLabel.setText(status);
    }

    public Optional<AdminLoginResponse> getAuthenticatedAdmin() {
        return Optional.ofNullable(authenticatedAdmin);
    }

    /**
     * Sends {@link PacketType#ADMIN_LOGIN_REQ} to the Relay Server and waits for {@link PacketType#ADMIN_LOGIN_RES}.
     */
    public static AdminLoginResponse authenticate(
            String relayIp,
            int relayTcpPort,
            String username,
            String password) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(relayIp, relayTcpPort), CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(5_000);
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));

            byte[] reqBytes = DbQueryPayloadCodec.encodeAdminLoginRequest(new AdminLoginRequest(username, password));
            TcpCodec.write(out, new TcpPacket(PacketType.ADMIN_LOGIN_REQ, reqBytes));
            TcpPacket response = TcpCodec.read(in);
            try {
                TcpCodec.write(out, new TcpPacket(PacketType.EXIT));
            } catch (IOException ignored) {
            }
            if (response.getType() != PacketType.ADMIN_LOGIN_RES) {
                throw new IOException("Unexpected response packet: " + response.getType());
            }
            return DbQueryPayloadCodec.decodeAdminLoginResponse(response.getPayload());
        }
    }
}
