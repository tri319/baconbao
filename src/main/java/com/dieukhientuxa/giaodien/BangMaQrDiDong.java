package com.dieukhientuxa.giaodien;

import com.dieukhientuxa.maychu.MayChuDieuKhien;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ButtonVariant;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.KeycapBadge;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ModernButton;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ModernTextField;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.StatusBadge;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.SurfaceCard;
import com.dieukhientuxa.tienich.TienIchMang;
import com.dieukhientuxa.tienich.BoTaoMaQr;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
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
import javax.swing.JTextArea;
import javax.swing.SwingConstants;
import javax.swing.Timer;

/**
 * Asymmetric, precision-crafted Mobile Phone QR Connection View.
 * Left column houses the camera viewfinder QR passcard; right column houses live mobile session
 * status, interface selection, and dynamically wrapping step rows that never clip text.
 */
public final class BangMaQrDiDong extends JPanel {

    private final MayChuDieuKhien hostServer;
    private final Runnable onStartServerRequested;
    private final Runnable onToggleInternetTunnel;

    private final StatusBadge mobileStatusBadge = new StatusBadge("Đang tạm tắt", ChuDeGiaoDien.TEXT_MUTED);
    private final JComboBox<String> lanIpCombo = new JComboBox<>();
    private final ModernTextField webPortField = new ModernTextField("8080", "8080", 5, ChuDeGiaoDien.FONT_MONO);
    private final JCheckBox embedPinCheck = new JCheckBox("Tự động kèm mã PIN trong mã QR", true);
    private final JLabel qrImageHolder = new JLabel("", SwingConstants.CENTER);
    private final ModernTextField urlReadoutField = new ModernTextField("", "", 22, ChuDeGiaoDien.FONT_MONO);

    private final JLabel activePhoneLabel = new JLabel("Đang chờ điện thoại quét mã QR");
    private final ModernButton startGatewayBtn = new ModernButton(
            "Bật cổng Web", BieuTuongVector.of(BieuTuongVector.Kind.PHONE), ButtonVariant.SECONDARY);
    private final ModernButton internet4gBtn = new ModernButton(
            "Bật QR 4G / Khác mạng", BieuTuongVector.of(BieuTuongVector.Kind.GLOBE), ButtonVariant.PRIMARY);
    private final ModernButton kickMobileBtn = new ModernButton(
            "Ngắt ĐT", BieuTuongVector.of(BieuTuongVector.Kind.DISCONNECT), ButtonVariant.DANGER);
    private int lastSyncedWebPort = -1;
    private boolean tunnelStarting = false;
    private boolean updatingLanCombo = false;
    private Timer copyFeedbackTimer;

    public BangMaQrDiDong(MayChuDieuKhien hostServer, Runnable onStartServerRequested, Runnable onToggleInternetTunnel) {
        super(new BorderLayout(0, 20));
        this.hostServer = hostServer;
        this.onStartServerRequested = onStartServerRequested;
        this.onToggleInternetTunnel = onToggleInternetTunnel;
        setOpaque(false);

        List<String> ips = TienIchMang.discoverLocalIpv4Addresses();
        for (String ip : ips) {
            lanIpCombo.addItem(ip);
        }
        ChuDeGiaoDien.styleComboBox(lanIpCombo, ChuDeGiaoDien.FONT_MONO);
        ChuDeGiaoDien.styleCheckBox(embedPinCheck);
        urlReadoutField.setEditable(false);

        buildUi();
        refreshQrAndState();
    }

    private void buildUi() {
        JPanel header = new JPanel(new BorderLayout(16, 0));
        header.setOpaque(false);
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        JLabel h1 = new JLabel("Điều khiển từ Điện thoại");
        h1.setFont(ChuDeGiaoDien.FONT_TITLE);
        h1.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        h1.setAlignmentX(LEFT_ALIGNMENT);
        JLabel sub = new JLabel("Mở Camera điện thoại quét mã QR để điều khiển chuột, bàn phím, màn hình riêng tư và truyền tệp");
        sub.setFont(ChuDeGiaoDien.FONT_BODY);
        sub.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        sub.setAlignmentX(LEFT_ALIGNMENT);
        titles.add(h1);
        titles.add(Box.createVerticalStrut(4));
        titles.add(sub);
        header.add(titles, BorderLayout.CENTER);
        header.add(mobileStatusBadge, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);

        // Asymmetric split: 326px QR Passcard on left + Fluid configuration & guide card on right
        JPanel split = new JPanel(new BorderLayout(18, 0));
        split.setOpaque(false);

        SurfaceCard qrCard = buildQrPasscard();
        qrCard.setPreferredSize(new Dimension(326, 0));
        split.add(qrCard, BorderLayout.WEST);
        split.add(buildControlAndGuideCard(), BorderLayout.CENTER);

        add(split, BorderLayout.CENTER);
    }

    private SurfaceCard buildQrPasscard() {
        SurfaceCard qrCard = new SurfaceCard(new BorderLayout(0, 14), 12, 20);

        JPanel top = new JPanel(new BorderLayout(12, 0));
        top.setOpaque(false);
        top.add(new ChuDeGiaoDien.IconBadge(
                BieuTuongVector.Kind.PHONE,
                ChuDeGiaoDien.ACCENT_SURFACE,
                ChuDeGiaoDien.ACCENT_BORDER,
                ChuDeGiaoDien.ACCENT
        ), BorderLayout.WEST);

        JPanel tCol = new JPanel();
        tCol.setOpaque(false);
        tCol.setLayout(new BoxLayout(tCol, BoxLayout.Y_AXIS));
        JLabel qrTitle = new JLabel("Mã QR truy cập nhanh");
        qrTitle.setFont(ChuDeGiaoDien.FONT_SECTION);
        qrTitle.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        qrTitle.setAlignmentX(LEFT_ALIGNMENT);
        JLabel qrSub = new JLabel("Quét bằng Camera iPhone hoặc Android");
        qrSub.setFont(ChuDeGiaoDien.FONT_SMALL);
        qrSub.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        qrSub.setAlignmentX(LEFT_ALIGNMENT);
        tCol.add(qrTitle);
        tCol.add(Box.createVerticalStrut(2));
        tCol.add(qrSub);
        top.add(tCol, BorderLayout.CENTER);
        qrCard.add(top, BorderLayout.NORTH);

        // Centered QR stage with subtle viewfinder corner ticks
        JPanel stageWrap = new JPanel(new GridBagLayout());
        stageWrap.setOpaque(false);

        JPanel viewfinderFrame = new JPanel(new BorderLayout()) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                try {
                    ChuDeGiaoDien.enableAntialiasing(g2);
                    int w = getWidth();
                    int h = getHeight();
                    g2.setColor(ChuDeGiaoDien.BG_APP);
                    g2.fillRoundRect(0, 0, w - 1, h - 1, 12, 12);
                    g2.setColor(ChuDeGiaoDien.BORDER_SUBTLE);
                    g2.drawRoundRect(0, 0, w - 1, h - 1, 12, 12);

                    // Subtle camera viewfinder corner ticks
                    g2.setColor(ChuDeGiaoDien.ACCENT);
                    g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    int m = 10;
                    int arm = 12;
                    // Top-left
                    g2.drawLine(m, m, m + arm, m);
                    g2.drawLine(m, m, m, m + arm);
                    // Top-right
                    g2.drawLine(w - 1 - m - arm, m, w - 1 - m, m);
                    g2.drawLine(w - 1 - m, m, w - 1 - m, m + arm);
                    // Bottom-left
                    g2.drawLine(m, h - 1 - m - arm, m, h - 1 - m);
                    g2.drawLine(m, h - 1 - m, m + arm, h - 1 - m);
                    // Bottom-right
                    g2.drawLine(w - 1 - m - arm, h - 1 - m, w - 1 - m, h - 1 - m);
                    g2.drawLine(w - 1 - m, h - 1 - m - arm, w - 1 - m, h - 1 - m);
                } finally {
                    g2.dispose();
                }
                super.paintComponent(g);
            }
        };
        viewfinderFrame.setOpaque(false);
        viewfinderFrame.setBorder(BorderFactory.createEmptyBorder(14, 14, 14, 14));
        qrImageHolder.setPreferredSize(new Dimension(196, 196));
        viewfinderFrame.add(qrImageHolder, BorderLayout.CENTER);
        stageWrap.add(viewfinderFrame);
        qrCard.add(stageWrap, BorderLayout.CENTER);

        JPanel qrBottom = new JPanel();
        qrBottom.setOpaque(false);
        qrBottom.setLayout(new BoxLayout(qrBottom, BoxLayout.Y_AXIS));

        embedPinCheck.setAlignmentX(LEFT_ALIGNMENT);
        embedPinCheck.addActionListener(e -> refreshQrAndState());
        qrBottom.add(embedPinCheck);
        qrBottom.add(Box.createVerticalStrut(10));

        urlReadoutField.setAlignmentX(LEFT_ALIGNMENT);
        urlReadoutField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        qrBottom.add(urlReadoutField);
        qrBottom.add(Box.createVerticalStrut(10));

        JPanel linkBtns = new JPanel(new GridLayout(1, 2, 8, 0));
        linkBtns.setOpaque(false);
        linkBtns.setAlignmentX(LEFT_ALIGNMENT);

        ModernButton copyUrlBtn = new ModernButton("Chép link", BieuTuongVector.of(BieuTuongVector.Kind.COPY), ButtonVariant.SECONDARY);
        copyUrlBtn.setBorder(BorderFactory.createEmptyBorder(7, 8, 7, 8));
        copyUrlBtn.addActionListener(e -> {
            Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(urlReadoutField.getText()), null);
            copyUrlBtn.setText("Đã chép");
            if (copyFeedbackTimer != null) {
                copyFeedbackTimer.stop();
            }
            copyFeedbackTimer = new Timer(1600, ev -> copyUrlBtn.setText("Chép link"));
            copyFeedbackTimer.setRepeats(false);
            copyFeedbackTimer.start();
        });
        linkBtns.add(copyUrlBtn);

        ModernButton testBrowserBtn = new ModernButton("Mở trên PC", BieuTuongVector.of(BieuTuongVector.Kind.CONNECT), ButtonVariant.SECONDARY);
        testBrowserBtn.setBorder(BorderFactory.createEmptyBorder(7, 8, 7, 8));
        testBrowserBtn.setToolTipText("Mở thử giao diện điều khiển di động trên trình duyệt máy tính");
        testBrowserBtn.addActionListener(e -> openInLocalBrowser());
        linkBtns.add(testBrowserBtn);

        qrBottom.add(linkBtns);
        qrCard.add(qrBottom, BorderLayout.SOUTH);
        return qrCard;
    }

    private SurfaceCard buildControlAndGuideCard() {
        SurfaceCard controlCard = new SurfaceCard(new BorderLayout(0, 16), 12, 20);

        JPanel topHeader = new JPanel(new BorderLayout(12, 0));
        topHeader.setOpaque(false);
        topHeader.add(new ChuDeGiaoDien.IconBadge(
                BieuTuongVector.Kind.GLOBE,
                ChuDeGiaoDien.ACCENT_SURFACE,
                ChuDeGiaoDien.ACCENT_BORDER,
                ChuDeGiaoDien.ACCENT
        ), BorderLayout.WEST);

        JPanel thCol = new JPanel();
        thCol.setOpaque(false);
        thCol.setLayout(new BoxLayout(thCol, BoxLayout.Y_AXIS));
        JLabel cfgTitle = new JLabel("Trạng thái & Hướng dẫn di động");
        cfgTitle.setFont(ChuDeGiaoDien.FONT_SECTION);
        cfgTitle.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        cfgTitle.setAlignmentX(LEFT_ALIGNMENT);
        JLabel cfgSub = new JLabel("Chống xung đột: Chỉ cấp quyền cho 1 thiết bị điều khiển tại một thời điểm");
        cfgSub.setFont(ChuDeGiaoDien.FONT_SMALL);
        cfgSub.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        cfgSub.setAlignmentX(LEFT_ALIGNMENT);
        thCol.add(cfgTitle);
        thCol.add(Box.createVerticalStrut(2));
        thCol.add(cfgSub);
        topHeader.add(thCol, BorderLayout.CENTER);
        controlCard.add(topHeader, BorderLayout.NORTH);

        JPanel body = new JPanel(new GridBagLayout());
        body.setOpaque(false);
        GridBagConstraints bc = new GridBagConstraints();
        bc.gridx = 0;
        bc.weightx = 1.0;
        bc.fill = GridBagConstraints.HORIZONTAL;
        bc.anchor = GridBagConstraints.NORTHWEST;

        // 1. Active mobile session status well
        SurfaceCard phoneBox = new SurfaceCard(new BorderLayout(12, 0), 8, 14);
        phoneBox.setSurfaceColors(ChuDeGiaoDien.BG_APP, ChuDeGiaoDien.BORDER_SUBTLE);
        JPanel phoneTextCol = new JPanel();
        phoneTextCol.setOpaque(false);
        phoneTextCol.setLayout(new BoxLayout(phoneTextCol, BoxLayout.Y_AXIS));
        JLabel phoneTitle = new JLabel("Trạng thái phiên di động");
        phoneTitle.setFont(ChuDeGiaoDien.FONT_SMALL);
        phoneTitle.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        phoneTitle.setAlignmentX(LEFT_ALIGNMENT);
        activePhoneLabel.setFont(ChuDeGiaoDien.FONT_BODY_MEDIUM);
        activePhoneLabel.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        activePhoneLabel.setMinimumSize(new Dimension(0, 18));
        activePhoneLabel.setToolTipText(activePhoneLabel.getText());
        activePhoneLabel.setAlignmentX(LEFT_ALIGNMENT);
        phoneTextCol.add(phoneTitle);
        phoneTextCol.add(Box.createVerticalStrut(4));
        phoneTextCol.add(activePhoneLabel);
        phoneBox.add(phoneTextCol, BorderLayout.CENTER);

        kickMobileBtn.setEnabled(false);
        kickMobileBtn.addActionListener(e -> {
            if (hostServer != null) {
                hostServer.getMobileGateway().disconnectActiveMobile("Máy tính đã ngắt phiên điện thoại");
            }
        });
        phoneBox.add(kickMobileBtn, BorderLayout.EAST);

        bc.gridy = 0;
        bc.insets = new Insets(0, 0, 16, 0);
        body.add(phoneBox, bc);

        // 2. Network interface & Web port row
        JPanel netGrid = new JPanel(new GridBagLayout());
        netGrid.setOpaque(false);
        GridBagConstraints nc = new GridBagConstraints();
        nc.fill = GridBagConstraints.HORIZONTAL;
        nc.anchor = GridBagConstraints.WEST;

        nc.gridx = 0;
        nc.gridy = 0;
        nc.weightx = 0.62;
        nc.insets = new Insets(0, 0, 4, 12);
        JLabel ipLbl = new JLabel("Địa chỉ Wi-Fi / LAN máy tính");
        ipLbl.setFont(ChuDeGiaoDien.FONT_SMALL);
        ipLbl.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        netGrid.add(ipLbl, nc);

        nc.gridx = 1;
        nc.weightx = 0.22;
        nc.insets = new Insets(0, 0, 4, 12);
        JLabel portLbl = new JLabel("Cổng Web");
        portLbl.setFont(ChuDeGiaoDien.FONT_SMALL);
        portLbl.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        netGrid.add(portLbl, nc);

        nc.gridx = 2;
        nc.weightx = 0.16;
        nc.insets = new Insets(0, 0, 4, 0);
        netGrid.add(new JLabel(""), nc);

        nc.gridy = 1;
        nc.gridx = 0;
        nc.insets = new Insets(0, 0, 0, 10);
        lanIpCombo.setMinimumSize(new Dimension(110, 36));
        lanIpCombo.setPreferredSize(new Dimension(150, 36));
        lanIpCombo.addActionListener(e -> {
            if (!updatingLanCombo) {
                refreshQrAndState();
            }
        });
        netGrid.add(lanIpCombo, nc);

        nc.gridx = 1;
        nc.insets = new Insets(0, 0, 0, 10);
        webPortField.setPreferredSize(new Dimension(68, 36));
        netGrid.add(webPortField, nc);

        nc.gridx = 2;
        nc.insets = new Insets(0, 0, 0, 0);
        ModernButton refreshIpBtn = new ModernButton("Làm mới", BieuTuongVector.of(BieuTuongVector.Kind.REFRESH), ButtonVariant.SECONDARY);
        refreshIpBtn.setToolTipText("Làm mới danh sách địa chỉ IP Wi-Fi / LAN");
        refreshIpBtn.addActionListener(e -> reloadLanIps());
        netGrid.add(refreshIpBtn, nc);

        bc.gridy = 1;
        bc.insets = new Insets(0, 0, 20, 0);
        body.add(netGrid, bc);

        // 3. Clean auto-wrapping 3-step workflow list (zero fixed-width HTML clipping!)
        JPanel stepsBox = new JPanel();
        stepsBox.setOpaque(false);
        stepsBox.setLayout(new BoxLayout(stepsBox, BoxLayout.Y_AXIS));

        JLabel guideTitle = new JLabel("Quy trình kết nối");
        guideTitle.setFont(ChuDeGiaoDien.FONT_BODY_MEDIUM);
        guideTitle.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        guideTitle.setAlignmentX(LEFT_ALIGNMENT);
        stepsBox.add(guideTitle);
        stepsBox.add(Box.createVerticalStrut(10));

        stepsBox.add(createFluidStepRow("01",
                "Nếu điện thoại dùng chung Wi-Fi với máy tính, quét trực tiếp mã QR bên trái. Nếu dùng 4G/5G khác mạng, bấm nút Bật QR 4G bên dưới trước khi quét"));
        stepsBox.add(Box.createVerticalStrut(10));
        stepsBox.add(createFluidStepRow("02",
                "Mở ứng dụng Camera trên điện thoại và hướng vào mã QR để mở bàn điều khiển trực tiếp trên trình duyệt"));
        stepsBox.add(Box.createVerticalStrut(10));
        stepsBox.add(createFluidStepRow("03",
                "Vuốt màn hình như Trackpad để di chuột, mở Tiện ích để bật Màn hình riêng tư chống nhìn trộm, Bút vẽ Laser hoặc gửi tệp hai chiều"));

        bc.gridy = 2;
        bc.weighty = 1.0;
        bc.insets = new Insets(0, 0, 0, 0);
        body.add(stepsBox, bc);

        controlCard.add(body, BorderLayout.CENTER);

        // Bottom actions: ONE Primary button (4G Tunnel CTA) + quiet local port toggle
        JPanel actionRow = new JPanel(new BorderLayout(10, 0));
        actionRow.setOpaque(false);

        startGatewayBtn.addActionListener(e -> {
            if (hostServer != null) {
                try {
                    int wp = Integer.parseInt(webPortField.getText().trim());
                    if (wp < 1024 || wp > 65535) {
                        JOptionPane.showMessageDialog(this, "Cổng Web phải nằm trong khoảng 1024 - 65535.", "Cổng không hợp lệ", JOptionPane.WARNING_MESSAGE);
                        return;
                    }
                    if (hostServer.isRunning()) {
                        int oldPort = hostServer.getMobileGateway().getListenPort();
                        boolean needRestart = !hostServer.getMobileGateway().isRunning() || oldPort != wp;
                        if (needRestart) {
                            boolean hadTunnel = hostServer.getInternetTunnel().isActive()
                                    || !hostServer.getInternetTunnel().getCurrentDomain().isBlank();
                            hostServer.restartMobileGateway(wp);
                            lastSyncedWebPort = wp;
                            if (hadTunnel && oldPort != wp && onToggleInternetTunnel != null) {
                                onToggleInternetTunnel.run();
                                JOptionPane.showMessageDialog(this,
                                        "Đã đổi cổng Web sang :" + wp + " và tự tắt kênh 4G cũ.\n"
                                                + "Hãy bấm \"Bật QR 4G / Khác mạng\" lại nếu bạn cần tạo mã QR 4G cho cổng mới.",
                                        "Đã cập nhật cổng Web", JOptionPane.INFORMATION_MESSAGE);
                            }
                        }
                    } else {
                        hostServer.setMobileWebPort(wp);
                        if (onStartServerRequested != null) {
                            onStartServerRequested.run();
                        }
                        if (hostServer.isRunning() && !hostServer.getMobileGateway().isRunning()) {
                            JOptionPane.showMessageDialog(this,
                                    "Máy chủ TCP đã mở nhưng cổng Web :" + wp + " đang bận.\nHãy nhập cổng Web khác (ví dụ 8081) rồi bấm Bật cổng Web.",
                                    "Cổng Web đang bận", JOptionPane.ERROR_MESSAGE);
                        }
                    }
                } catch (NumberFormatException ex) {
                    JOptionPane.showMessageDialog(this, "Cổng Web phải là con số (ví dụ: 8080).", "Sai định dạng cổng", JOptionPane.WARNING_MESSAGE);
                    return;
                } catch (Exception ex) {
                    JOptionPane.showMessageDialog(this, "Không thể mở cổng Web: " + ex.getMessage(), "Cổng đang bận", JOptionPane.ERROR_MESSAGE);
                    return;
                }
            } else if (onStartServerRequested != null) {
                onStartServerRequested.run();
            }
            refreshQrAndState();
        });
        actionRow.add(startGatewayBtn, BorderLayout.WEST);

        internet4gBtn.addActionListener(e -> {
            if (onToggleInternetTunnel != null) {
                onToggleInternetTunnel.run();
            }
        });
        actionRow.add(internet4gBtn, BorderLayout.CENTER);

        controlCard.add(actionRow, BorderLayout.SOUTH);
        return controlCard;
    }

    private static JPanel createFluidStepRow(String stepNum, String description) {
        JPanel row = new JPanel(new BorderLayout(12, 0));
        row.setOpaque(false);
        row.setAlignmentX(LEFT_ALIGNMENT);

        JPanel badgeWrap = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 1));
        badgeWrap.setOpaque(false);
        badgeWrap.add(new KeycapBadge(stepNum));
        row.add(badgeWrap, BorderLayout.WEST);

        JTextArea text = new JTextArea(description);
        text.setEditable(false);
        text.setFocusable(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setOpaque(false);
        text.setFont(ChuDeGiaoDien.FONT_BODY);
        text.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        text.setBorder(BorderFactory.createEmptyBorder(1, 0, 0, 4));
        row.add(text, BorderLayout.CENTER);
        return row;
    }

    private void reloadLanIps() {
        reloadLanIpsQuietly();
        refreshQrAndState();
    }

    public void reloadLanIpsQuietly() {
        String current = (String) lanIpCombo.getSelectedItem();
        List<String> ips = TienIchMang.discoverLocalIpv4Addresses();
        updatingLanCombo = true;
        try {
            lanIpCombo.removeAllItems();
            for (String ip : ips) {
                lanIpCombo.addItem(ip);
            }
            if (current != null && ips.contains(current)) {
                lanIpCombo.setSelectedItem(current);
            }
        } finally {
            updatingLanCombo = false;
        }
    }

    public void setTunnelStartingUi(boolean starting) {
        this.tunnelStarting = starting;
        if (starting) {
            internet4gBtn.setEnabled(false);
            internet4gBtn.setText("Đang mở kênh 4G...");
            internet4gBtn.setVariant(ButtonVariant.SECONDARY);
        } else {
            internet4gBtn.setEnabled(true);
            refreshQrAndState();
        }
    }

    public void refreshQrAndState() {
        String ip = (String) lanIpCombo.getSelectedItem();
        if (ip == null || ip.isBlank()) {
            ip = "127.0.0.1";
        }
        int port = hostServer != null ? hostServer.getMobileGateway().getListenPort() : 8080;
        if (port != lastSyncedWebPort && !webPortField.hasFocus()) {
            webPortField.setText(String.valueOf(port));
            lastSyncedWebPort = port;
        }

        String publicHttps = (hostServer != null) ? hostServer.getInternetTunnel().getCurrentHttpsUrl() : "";
        boolean tunnelActive = publicHttps != null && !publicHttps.isBlank();

        String url;
        if (tunnelActive) {
            url = publicHttps;
            if (!tunnelStarting) {
                internet4gBtn.setEnabled(true);
                internet4gBtn.setText("Tắt QR 4G / Internet");
                internet4gBtn.setVariant(ButtonVariant.DANGER);
            }
        } else {
            url = "http://" + ip + ":" + port;
            if (!tunnelStarting) {
                internet4gBtn.setEnabled(true);
                internet4gBtn.setText("Bật QR 4G / Khác mạng");
                internet4gBtn.setVariant(ButtonVariant.PRIMARY);
            }
        }
        if (embedPinCheck.isSelected() && hostServer != null) {
            url += "/?pin=" + hostServer.getSecurityPin();
        }
        urlReadoutField.setText(url);

        BufferedImage qr = BoTaoMaQr.generateQrImage(url, 196);
        qrImageHolder.setIcon(new ImageIcon(qr));

        if (hostServer != null && hostServer.getMobileGateway().isRunning()) {
            startGatewayBtn.setText("Áp dụng :" + port);
            startGatewayBtn.setVariant(ButtonVariant.SECONDARY);
            startGatewayBtn.setToolTipText("Bấm sau khi đổi số cổng Web để áp dụng cổng mới");
            if (hostServer.getMobileGateway().hasActiveMobileClient()) {
                String phone = hostServer.getMobileGateway().getActiveMobileName();
                mobileStatusBadge.updateStatus("Đang kết nối: " + phone, ChuDeGiaoDien.STATUS_LIVE);
                String statusText = phone + " • " + hostServer.getPermissionMode().getDisplayName();
                activePhoneLabel.setText(statusText);
                activePhoneLabel.setToolTipText(statusText);
                activePhoneLabel.setForeground(ChuDeGiaoDien.STATUS_LIVE);
                kickMobileBtn.setEnabled(true);
            } else if (tunnelActive) {
                mobileStatusBadge.updateStatus("Sẵn sàng qua 4G / Internet", ChuDeGiaoDien.STATUS_LIVE);
                String statusText = "Đường truyền 4G đang mở — Điện thoại khác mạng quét QR được ngay";
                activePhoneLabel.setText(statusText);
                activePhoneLabel.setToolTipText(statusText);
                activePhoneLabel.setForeground(ChuDeGiaoDien.ACCENT);
                kickMobileBtn.setEnabled(false);
            } else {
                mobileStatusBadge.updateStatus("Sẵn sàng (Wi-Fi nội bộ)", ChuDeGiaoDien.STATUS_LIVE);
                String statusText = "Đang chờ quét QR trong cùng mạng Wi-Fi (cổng " + port + ")";
                activePhoneLabel.setText(statusText);
                activePhoneLabel.setToolTipText(statusText);
                activePhoneLabel.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
                kickMobileBtn.setEnabled(false);
            }
        } else {
            mobileStatusBadge.updateStatus("Đang tạm tắt", ChuDeGiaoDien.TEXT_MUTED);
            startGatewayBtn.setText("Bật cổng Web");
            startGatewayBtn.setVariant(ButtonVariant.ACCENT);
            String statusText = "Đang tạm tắt — Bấm Bật cổng Web bên dưới";
            activePhoneLabel.setText(statusText);
            activePhoneLabel.setToolTipText(statusText);
            activePhoneLabel.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
            kickMobileBtn.setEnabled(false);
        }
    }

    private void openInLocalBrowser() {
        try {
            if (hostServer != null && !hostServer.isRunning() && onStartServerRequested != null) {
                onStartServerRequested.run();
                refreshQrAndState();
            }
            if (hostServer != null && !hostServer.getMobileGateway().isRunning()) {
                JOptionPane.showMessageDialog(this,
                        "Cổng Web di động chưa mở (cổng " + webPortField.getText().trim() + " có thể đang bận).\n"
                                + "Hãy bấm \"Bật cổng Web\" hoặc đổi sang cổng khác trước khi mở trình duyệt.",
                        "Cổng Web chưa sẵn sàng", JOptionPane.WARNING_MESSAGE);
                return;
            }
            Desktop.getDesktop().browse(URI.create(urlReadoutField.getText()));
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Không thể mở trình duyệt: " + ex.getMessage());
        }
    }
}
