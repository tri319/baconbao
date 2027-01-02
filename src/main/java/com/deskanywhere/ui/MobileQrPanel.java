package com.deskanywhere.ui;

import com.deskanywhere.host.HostServer;
import com.deskanywhere.ui.UiTheme.ButtonVariant;
import com.deskanywhere.ui.UiTheme.ModernButton;
import com.deskanywhere.ui.UiTheme.ModernTextField;
import com.deskanywhere.ui.UiTheme.StatusBadge;
import com.deskanywhere.ui.UiTheme.SurfaceCard;
import com.deskanywhere.util.NetworkUtils;
import com.deskanywhere.util.QrCodeHelper;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.image.BufferedImage;
import java.net.URI;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ImageIcon;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingConstants;

/**
 * Friendly, easy-to-follow screen for connecting a Mobile Phone over Wi-Fi / Hotspot via QR Code.
 */
public final class MobileQrPanel extends JPanel {

    private final HostServer hostServer;
    private final Runnable onStartServerRequested;
    private final Runnable onToggleInternetTunnel;

    private final StatusBadge mobileStatusBadge = new StatusBadge("Chưa bật kết nối", UiTheme.TEXT_MUTED);
    private final JComboBox<String> lanIpCombo = new JComboBox<>();
    private final ModernTextField webPortField = new ModernTextField("8080", "8080", 5, UiTheme.FONT_MONO);
    private final JCheckBox embedPinCheck = new JCheckBox("Tự động điền sẵn mật khẩu PIN khi quét mã QR", true);
    private final JLabel qrImageHolder = new JLabel("", SwingConstants.CENTER);
    private final ModernTextField urlReadoutField = new ModernTextField("", "", 26, UiTheme.FONT_MONO);

    private final JLabel activePhoneLabel = new JLabel("Đang chờ điện thoại quét mã QR...");
    private final ModernButton startGatewayBtn = new ModernButton(
            "Bật kết nối", VectorIcons.of(VectorIcons.Kind.PHONE), ButtonVariant.PRIMARY);
    private final ModernButton internet4gBtn = new ModernButton(
            "Bật QR 4G / Khác mạng", VectorIcons.of(VectorIcons.Kind.GLOBE), ButtonVariant.ACCENT);
    private final ModernButton kickMobileBtn = new ModernButton(
            "Ngắt ĐT", VectorIcons.of(VectorIcons.Kind.DISCONNECT), ButtonVariant.DANGER);

    public MobileQrPanel(HostServer hostServer, Runnable onStartServerRequested, Runnable onToggleInternetTunnel) {
        super(new BorderLayout(0, 16));
        this.hostServer = hostServer;
        this.onStartServerRequested = onStartServerRequested;
        this.onToggleInternetTunnel = onToggleInternetTunnel;
        setOpaque(false);

        List<String> ips = NetworkUtils.discoverLocalIpv4Addresses();
        for (String ip : ips) {
            lanIpCombo.addItem(ip);
        }
        UiTheme.styleComboBox(lanIpCombo, UiTheme.FONT_MONO);
        UiTheme.styleCheckBox(embedPinCheck);
        urlReadoutField.setEditable(false);

        buildUi();
        refreshQrAndState();
    }

    private void buildUi() {
        JPanel header = new JPanel(new BorderLayout(12, 0));
        header.setOpaque(false);
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        JLabel h1 = new JLabel("Điều khiển máy tính bằng Điện thoại");
        h1.setFont(UiTheme.FONT_TITLE);
        h1.setForeground(UiTheme.TEXT_PRIMARY);
        JLabel sub = new JLabel("Không cần cài ứng dụng — Mở Camera điện thoại quét mã QR bên dưới để điều khiển chuột, bàn phím và nhắn tin");
        sub.setFont(UiTheme.FONT_BODY);
        sub.setForeground(UiTheme.TEXT_SECONDARY);
        titles.add(h1);
        titles.add(Box.createVerticalStrut(4));
        titles.add(sub);
        header.add(titles, BorderLayout.CENTER);
        header.add(mobileStatusBadge, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);

        JPanel grid = new JPanel(new GridLayout(1, 2, 18, 0));
        grid.setOpaque(false);

        // Left Card: Clear QR Code + URL
        SurfaceCard qrCard = new SurfaceCard(new BorderLayout(0, 14));
        JLabel qrTitle = new JLabel("1. Đưa Camera điện thoại vào mã QR này");
        qrTitle.setFont(UiTheme.FONT_SECTION);
        qrTitle.setForeground(UiTheme.TEXT_PRIMARY);
        qrCard.add(qrTitle, BorderLayout.NORTH);

        JPanel qrCenter = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 8));
        qrCenter.setOpaque(false);
        SurfaceCard qrFrame = new SurfaceCard(new BorderLayout(), 12, 12);
        qrFrame.setSurfaceColors(Color.WHITE, UiTheme.BORDER_HAIRLINE);
        qrImageHolder.setPreferredSize(new Dimension(224, 224));
        qrFrame.add(qrImageHolder, BorderLayout.CENTER);
        qrCenter.add(qrFrame);
        qrCard.add(qrCenter, BorderLayout.CENTER);

        JPanel qrBottom = new JPanel();
        qrBottom.setOpaque(false);
        qrBottom.setLayout(new BoxLayout(qrBottom, BoxLayout.Y_AXIS));

        embedPinCheck.setAlignmentX(LEFT_ALIGNMENT);
        embedPinCheck.addActionListener(e -> refreshQrAndState());
        qrBottom.add(embedPinCheck);
        qrBottom.add(Box.createVerticalStrut(10));

        urlReadoutField.setAlignmentX(LEFT_ALIGNMENT);
        urlReadoutField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        qrBottom.add(urlReadoutField);
        qrBottom.add(Box.createVerticalStrut(10));

        JPanel linkBtns = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        linkBtns.setOpaque(false);
        linkBtns.setAlignmentX(LEFT_ALIGNMENT);

        ModernButton copyUrlBtn = new ModernButton("Sao chép đường dẫn", VectorIcons.of(VectorIcons.Kind.COPY), ButtonVariant.SECONDARY);
        copyUrlBtn.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(urlReadoutField.getText()), null));
        linkBtns.add(copyUrlBtn);

        ModernButton testBrowserBtn = new ModernButton("Mở thử trên máy này", VectorIcons.of(VectorIcons.Kind.CONNECT), ButtonVariant.SECONDARY);
        testBrowserBtn.addActionListener(e -> openInLocalBrowser());
        linkBtns.add(testBrowserBtn);

        qrBottom.add(linkBtns);
        qrCard.add(qrBottom, BorderLayout.SOUTH);
        grid.add(qrCard);

        // Right Card: Simple steps & status
        SurfaceCard controlCard = new SurfaceCard(new BorderLayout(0, 16));
        JPanel rightBox = new JPanel();
        rightBox.setOpaque(false);
        rightBox.setLayout(new BoxLayout(rightBox, BoxLayout.Y_AXIS));

        JLabel cfgTitle = new JLabel("2. Trạng thái & Hướng dẫn sử dụng");
        cfgTitle.setFont(UiTheme.FONT_SECTION);
        cfgTitle.setForeground(UiTheme.TEXT_PRIMARY);
        cfgTitle.setAlignmentX(LEFT_ALIGNMENT);
        rightBox.add(cfgTitle);
        rightBox.add(Box.createVerticalStrut(16));

        SurfaceCard phoneBox = new SurfaceCard(new BorderLayout(0, 6), 10, 14);
        phoneBox.setSurfaceColors(UiTheme.BG_INPUT, UiTheme.BORDER_SUBTLE);
        phoneBox.setAlignmentX(LEFT_ALIGNMENT);
        phoneBox.setMaximumSize(new Dimension(Integer.MAX_VALUE, 84));
        JLabel phoneTitle = new JLabel("Điện thoại đang kết nối");
        phoneTitle.setFont(UiTheme.FONT_SMALL);
        phoneTitle.setForeground(UiTheme.TEXT_MUTED);
        activePhoneLabel.setFont(UiTheme.FONT_BODY_MEDIUM);
        activePhoneLabel.setForeground(UiTheme.TEXT_PRIMARY);
        phoneBox.add(phoneTitle, BorderLayout.NORTH);
        phoneBox.add(activePhoneLabel, BorderLayout.CENTER);
        rightBox.add(phoneBox);
        rightBox.add(Box.createVerticalStrut(18));

        JPanel netRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        netRow.setOpaque(false);
        netRow.setAlignmentX(LEFT_ALIGNMENT);
        JLabel ipLbl = new JLabel("IP mạng:");
        ipLbl.setFont(UiTheme.FONT_BODY);
        ipLbl.setForeground(UiTheme.TEXT_SECONDARY);
        netRow.add(ipLbl);
        lanIpCombo.setPreferredSize(new Dimension(196, 38));
        lanIpCombo.addActionListener(e -> refreshQrAndState());
        netRow.add(lanIpCombo);

        JLabel portLbl = new JLabel(" Cổng:");
        portLbl.setFont(UiTheme.FONT_BODY);
        portLbl.setForeground(UiTheme.TEXT_SECONDARY);
        netRow.add(portLbl);
        webPortField.setPreferredSize(new Dimension(68, 38));
        netRow.add(webPortField);
        rightBox.add(netRow);
        rightBox.add(Box.createVerticalStrut(20));

        JLabel guideTitle = new JLabel("Cách dùng dễ nhất:");
        guideTitle.setFont(UiTheme.FONT_BODY_MEDIUM);
        guideTitle.setForeground(UiTheme.TEXT_PRIMARY);
        guideTitle.setAlignmentX(LEFT_ALIGNMENT);
        rightBox.add(guideTitle);
        rightBox.add(Box.createVerticalStrut(8));

        rightBox.add(createStepLabel("• Bước 1: Dùng chung Wi-Fi, HOẶC bấm nút \"Bật QR 4G / Khác mạng\" bên dưới nếu Điện thoại dùng 4G/5G khác mạng với Máy tính."));
        rightBox.add(Box.createVerticalStrut(8));
        rightBox.add(createStepLabel("• Bước 2: Mở Camera trên iPhone hoặc Android quét mã QR bên trái (nếu trình duyệt hỏi \"Enter site\", bấm chọn để mở giao diện điều khiển)."));
        rightBox.add(Box.createVerticalStrut(8));
        rightBox.add(createStepLabel("• Bước 3: Vuốt ngón tay trên màn hình điện thoại như bàn di chuột (Trackpad), chạm để nhấp chuột, mở Bàn phím để gõ tiếng Việt."));

        controlCard.add(rightBox, BorderLayout.NORTH);

        JPanel actionRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        actionRow.setOpaque(false);
        startGatewayBtn.addActionListener(e -> {
            if (hostServer != null) {
                try {
                    int wp = Integer.parseInt(webPortField.getText().trim());
                    hostServer.setMobileWebPort(wp);
                } catch (NumberFormatException ignored) {
                }
            }
            if (onStartServerRequested != null) {
                onStartServerRequested.run();
            }
            refreshQrAndState();
        });
        actionRow.add(startGatewayBtn);

        internet4gBtn.addActionListener(e -> {
            if (onToggleInternetTunnel != null) {
                onToggleInternetTunnel.run();
            }
        });
        actionRow.add(internet4gBtn);

        kickMobileBtn.setEnabled(false);
        kickMobileBtn.addActionListener(e -> {
            if (hostServer != null) {
                hostServer.getMobileGateway().disconnectActiveMobile("Máy tính đã ngắt phiên điện thoại");
            }
        });
        actionRow.add(kickMobileBtn);

        ModernButton refreshIpBtn = new ModernButton("Tải lại IP", VectorIcons.of(VectorIcons.Kind.REFRESH), ButtonVariant.SECONDARY);
        refreshIpBtn.addActionListener(e -> reloadLanIps());
        actionRow.add(refreshIpBtn);

        controlCard.add(actionRow, BorderLayout.SOUTH);
        grid.add(controlCard);

        add(grid, BorderLayout.CENTER);
    }

    private static JLabel createStepLabel(String text) {
        JLabel lbl = new JLabel("<html><div style='width:350px; line-height:1.45;'>" + text + "</div></html>");
        lbl.setFont(UiTheme.FONT_BODY);
        lbl.setForeground(UiTheme.TEXT_SECONDARY);
        lbl.setAlignmentX(LEFT_ALIGNMENT);
        return lbl;
    }

    private void reloadLanIps() {
        lanIpCombo.removeAllItems();
        for (String ip : NetworkUtils.discoverLocalIpv4Addresses()) {
            lanIpCombo.addItem(ip);
        }
        refreshQrAndState();
    }

    public void refreshQrAndState() {
        String ip = (String) lanIpCombo.getSelectedItem();
        if (ip == null || ip.isBlank()) {
            ip = "127.0.0.1";
        }
        int port = hostServer != null ? hostServer.getMobileGateway().getListenPort() : 8080;
        webPortField.setText(String.valueOf(port));

        String publicHttps = (hostServer != null) ? hostServer.getInternetTunnel().getCurrentHttpsUrl() : "";
        boolean tunnelActive = publicHttps != null && !publicHttps.isBlank();

        String url;
        if (tunnelActive) {
            url = publicHttps;
            internet4gBtn.setText("Tắt QR 4G");
            internet4gBtn.setVariant(ButtonVariant.DANGER);
        } else {
            url = "http://" + ip + ":" + port;
            internet4gBtn.setText("Bật QR 4G / Khác mạng");
            internet4gBtn.setVariant(ButtonVariant.ACCENT);
        }
        if (embedPinCheck.isSelected() && hostServer != null) {
            url += "/?pin=" + hostServer.getSecurityPin();
        }
        urlReadoutField.setText(url);

        BufferedImage qr = QrCodeHelper.generateQrImage(url, 224);
        qrImageHolder.setIcon(new ImageIcon(qr));

        if (hostServer != null && hostServer.getMobileGateway().isRunning()) {
            startGatewayBtn.setText("Đang mở :" + port);
            startGatewayBtn.setVariant(ButtonVariant.SECONDARY);
            if (hostServer.getMobileGateway().hasActiveMobileClient()) {
                String phone = hostServer.getMobileGateway().getActiveMobileName();
                mobileStatusBadge.updateStatus("Đang kết nối: " + phone, UiTheme.STATUS_LIVE);
                activePhoneLabel.setText(phone + " (" + hostServer.getPermissionMode().getDisplayName() + ")");
                activePhoneLabel.setForeground(UiTheme.STATUS_LIVE);
                kickMobileBtn.setEnabled(true);
            } else if (tunnelActive) {
                mobileStatusBadge.updateStatus("Sẵn sàng quét qua 4G / Internet", UiTheme.STATUS_LIVE);
                activePhoneLabel.setText("Chế độ Xuyên mạng đang BẬT — Điện thoại dùng 4G/Wi-Fi bất kỳ đều quét QR được");
                activePhoneLabel.setForeground(UiTheme.ACCENT);
                kickMobileBtn.setEnabled(false);
            } else {
                mobileStatusBadge.updateStatus("Sẵn sàng quét mã QR (Chung Wi-Fi)", UiTheme.STATUS_LIVE);
                activePhoneLabel.setText("Sẵn sàng (Chung Wi-Fi) — Nếu khác mạng hãy bấm \"Bật QR 4G / Khác mạng\"");
                activePhoneLabel.setForeground(UiTheme.TEXT_PRIMARY);
                kickMobileBtn.setEnabled(false);
            }
        } else {
            mobileStatusBadge.updateStatus("Đang tạm tắt", UiTheme.TEXT_MUTED);
            startGatewayBtn.setText("Bật kết nối");
            startGatewayBtn.setVariant(ButtonVariant.PRIMARY);
            activePhoneLabel.setText("Nhấn nút Bật kết nối Điện thoại bên dưới để bắt đầu");
            activePhoneLabel.setForeground(UiTheme.TEXT_SECONDARY);
            kickMobileBtn.setEnabled(false);
        }
    }

    private void openInLocalBrowser() {
        try {
            if (hostServer != null && !hostServer.isRunning() && onStartServerRequested != null) {
                onStartServerRequested.run();
                refreshQrAndState();
            }
            Desktop.getDesktop().browse(URI.create(urlReadoutField.getText()));
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Không thể mở trình duyệt: " + ex.getMessage());
        }
    }
}
