package com.dieukhientuxa.giaodien;

import com.dieukhientuxa.baomat.LuuPhienDangNhap;
import com.dieukhientuxa.baomat.LuuPhienDangNhap.SavedSession;
import com.dieukhientuxa.csdl.QuanLyCsdlSql;
import com.dieukhientuxa.csdl.QuanLyCsdlSql.AccountInfo;
import com.dieukhientuxa.csdl.QuanLyCsdlSql.ActionResult;
import com.dieukhientuxa.csdl.QuanLyCsdlSql.AuthResult;
import com.dieukhientuxa.csdl.QuanLyCsdlSql.ContactRow;
import com.dieukhientuxa.csdl.QuanLyCsdlSql.ResetCodeResult;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ButtonVariant;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.IconBadge;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ModernButton;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ModernPasswordField;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ModernTextField;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.SurfaceCard;
import com.dieukhientuxa.maykhach.PhienMayKhach;
import com.dieukhientuxa.tienich.KhoNhatKyHeThong;
import com.dieukhientuxa.tienich.TienIchMang;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.font.TextAttribute;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableModel;

/**
 * Màn hình Đăng nhập, Đăng ký, Quên mật khẩu và Danh bạ Online (thiết kế theo bố cục UltraViewer,
 * chuẩn hóa 100% tiếng Việt và đồng bộ hoàn toàn với hệ màu sáng của Điều Khiển Từ Xa).
 */
public final class BangDangNhapDanhBa extends JPanel {

    private static final String CARD_LOGIN = "LOGIN";
    private static final String CARD_REGISTER = "REGISTER";
    private static final String CARD_FORGOT = "FORGOT";
    private static final String CARD_CONTACTS = "CONTACTS";

    private static final String GROUP_ALL = "Tất cả nhóm";
    private static final String SCOPE_ALL = "Tất cả phạm vi";
    private static final String SCOPE_PRIVATE = "Danh bạ cá nhân";
    private static final String SCOPE_SHARED = "Dùng chung nhóm";
    private static final String[] DEFAULT_GROUPS = {"Cá nhân", "Nhóm bạn", "Công ty", "Khách hàng", "Phòng máy"};

    private final QuanLyCsdlSql dbManager;
    private final KhoNhatKyHeThong auditLog;
    private final LuuPhienDangNhap sessionStore = new LuuPhienDangNhap();
    private final Consumer<ContactRow> onConnectContact;
    private final Consumer<AccountInfo> onAccountChanged;
    private Runnable onContactsChanged;

    private final ExecutorService authExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "DieuKhienTuXa-Auth-Worker");
        t.setDaemon(true);
        return t;
    });

    private final CardLayout cardLayout = new CardLayout();
    private final JPanel cardsContainer = new JPanel(cardLayout);

    // State
    private volatile AccountInfo currentAccount;
    private volatile String currentSessionToken;
    private final List<ContactRow> allContacts = new ArrayList<>();
    private final List<ContactRow> filteredContacts = new ArrayList<>();
    private boolean updatingGroupFilter = false;

    // Login controls
    private final ModernTextField loginEmailField = new ModernTextField("", "vi.du@email.com", 24, ChuDeGiaoDien.FONT_BODY);
    private final ModernPasswordField loginPasswordField = new ModernPasswordField("Nhập mật khẩu", 20);
    private final ModernButton toggleLoginPwdBtn = new ModernButton(
            "", BieuTuongVector.of(BieuTuongVector.Kind.EYE), ButtonVariant.SECONDARY);
    private final JCheckBox keepSignedInCheck = new JCheckBox("Giữ cho tôi đăng nhập", true);
    private final ModernButton loginSubmitBtn = new ModernButton(
            "Đăng nhập", BieuTuongVector.of(BieuTuongVector.Kind.LOCK), ButtonVariant.PRIMARY);
    private final JTextArea loginMessageLabel = createFeedbackArea();
    private boolean loginPwdVisible = false;

    // Register controls
    private final ModernTextField regNameField = new ModernTextField("", "Nguyễn Văn A", 24, ChuDeGiaoDien.FONT_BODY);
    private final ModernTextField regEmailField = new ModernTextField("", "vi.du@email.com", 24, ChuDeGiaoDien.FONT_BODY);
    private final ModernPasswordField regPasswordField = new ModernPasswordField("Tối thiểu 6 ký tự", 24);
    private final ModernPasswordField regConfirmField = new ModernPasswordField("Nhập lại mật khẩu", 24);
    private final JCheckBox regKeepSignedInCheck = new JCheckBox("Giữ cho tôi đăng nhập sau khi tạo tài khoản", true);
    private final ModernButton regSubmitBtn = new ModernButton(
            "Tạo tài khoản", BieuTuongVector.of(BieuTuongVector.Kind.USER), ButtonVariant.PRIMARY);
    private final JTextArea regMessageLabel = createFeedbackArea();

    // Forgot password controls
    private final ModernTextField forgotEmailField = new ModernTextField("", "Nhập email đã đăng ký", 22, ChuDeGiaoDien.FONT_BODY);
    private final ModernButton sendResetCodeBtn = new ModernButton(
            "Tạo mã khôi phục", BieuTuongVector.of(BieuTuongVector.Kind.REFRESH), ButtonVariant.ACCENT);
    private final ModernTextField resetOtpField = new ModernTextField("", "6 chữ số", 10, ChuDeGiaoDien.FONT_MONO);
    private final ModernPasswordField resetNewPwdField = new ModernPasswordField("Tối thiểu 6 ký tự", 22);
    private final ModernPasswordField resetConfirmPwdField = new ModernPasswordField("Nhập lại mật khẩu mới", 22);
    private final ModernButton resetSubmitBtn = new ModernButton(
            "Đặt lại mật khẩu", BieuTuongVector.of(BieuTuongVector.Kind.LOCK), ButtonVariant.PRIMARY);
    private final JTextArea forgotNoticeLabel = createFeedbackArea();

    // Online Contacts controls
    private final JLabel userGreetingLabel = new JLabel("Xin chào");
    private final JLabel userEmailLabel = new JLabel("");
    private final ModernTextField searchField = new ModernTextField("", "Tìm tên gợi nhớ, IP, người tạo hoặc ghi chú...", 20, ChuDeGiaoDien.FONT_BODY);
    private final JComboBox<String> scopeFilterCombo = new JComboBox<>(new String[]{SCOPE_ALL, SCOPE_PRIVATE, SCOPE_SHARED});
    private final JComboBox<String> groupFilterCombo = new JComboBox<>(new String[]{GROUP_ALL});
    private final JLabel contactsCountLabel = new JLabel("Tổng cộng: 0 máy");
    private final ModernButton editContactBtn = new ModernButton(
            "Sửa", BieuTuongVector.of(BieuTuongVector.Kind.EDIT), ButtonVariant.SECONDARY);
    private final ModernButton deleteContactBtn = new ModernButton(
            "Xóa", BieuTuongVector.of(BieuTuongVector.Kind.TRASH), ButtonVariant.DANGER);
    private final DefaultTableModel contactsTableModel = new DefaultTableModel(
            new Object[]{"Tên gợi nhớ", "Phạm vi", "Nhóm", "Địa chỉ IP / Mã xuyên mạng", "Cổng", "Người tạo & Ghi chú", "Kết nối gần nhất"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTable contactsTable = new JTable(contactsTableModel);

    public BangDangNhapDanhBa(
            QuanLyCsdlSql dbManager,
            KhoNhatKyHeThong auditLog,
            Consumer<ContactRow> onConnectContact,
            Consumer<AccountInfo> onAccountChanged) {
        super(new BorderLayout(0, 18));
        this.dbManager = dbManager;
        this.auditLog = auditLog;
        this.onConnectContact = onConnectContact;
        this.onAccountChanged = onAccountChanged;
        setOpaque(false);

        buildUi();
    }

    private void buildUi() {
        // Header đồng bộ với các tab còn lại
        JPanel header = new JPanel(new BorderLayout(16, 0));
        header.setOpaque(false);

        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        JLabel h1 = new JLabel("Tài khoản & Thiết bị");
        h1.setFont(ChuDeGiaoDien.FONT_TITLE);
        h1.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        h1.setAlignmentX(LEFT_ALIGNMENT);
        JLabel sub = new JLabel("Đăng nhập để đồng bộ danh sách máy cá nhân và danh bạ dùng chung online");
        sub.setFont(ChuDeGiaoDien.FONT_BODY);
        sub.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        sub.setAlignmentX(LEFT_ALIGNMENT);
        titles.add(h1);
        titles.add(Box.createVerticalStrut(3));
        titles.add(sub);
        header.add(titles, BorderLayout.CENTER);

        add(header, BorderLayout.NORTH);

        cardsContainer.setOpaque(false);
        cardsContainer.add(wrapInBorderlessScroll(buildLoginCard()), CARD_LOGIN);
        cardsContainer.add(wrapInBorderlessScroll(buildRegisterCard()), CARD_REGISTER);
        cardsContainer.add(wrapInBorderlessScroll(buildForgotPasswordCard()), CARD_FORGOT);
        cardsContainer.add(buildContactsDashboard(), CARD_CONTACTS);
        add(cardsContainer, BorderLayout.CENTER);

        cardLayout.show(cardsContainer, CARD_LOGIN);
    }

    private static JScrollPane wrapInBorderlessScroll(JPanel panel) {
        JScrollPane sp = new JScrollPane(panel);
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        return sp;
    }

    private JPanel buildLoginCard() {
        JPanel wrapper = new JPanel(new GridBagLayout());
        wrapper.setOpaque(false);

        SurfaceCard card = new SurfaceCard(new GridBagLayout(), 16, 28);
        GridBagConstraints cc = new GridBagConstraints();
        cc.fill = GridBagConstraints.BOTH;
        cc.gridy = 0;

        // ===== Cột trái: Form đăng nhập (Email, Mật khẩu, Đăng nhập, Giữ cho tôi đăng nhập, Quên mật khẩu, Đăng ký) =====
        JPanel formCol = new JPanel(new GridBagLayout());
        formCol.setOpaque(false);
        GridBagConstraints fc = new GridBagConstraints();
        fc.gridx = 0;
        fc.weightx = 1.0;
        fc.fill = GridBagConstraints.HORIZONTAL;
        fc.anchor = GridBagConstraints.WEST;

        JPanel formHead = new JPanel(new BorderLayout(12, 0));
        formHead.setOpaque(false);
        formHead.add(new IconBadge(
                BieuTuongVector.Kind.USER_BOOK,
                ChuDeGiaoDien.ACCENT_SURFACE,
                ChuDeGiaoDien.ACCENT_BORDER,
                ChuDeGiaoDien.ACCENT
        ), BorderLayout.WEST);
        JPanel fhText = new JPanel();
        fhText.setOpaque(false);
        fhText.setLayout(new BoxLayout(fhText, BoxLayout.Y_AXIS));
        JLabel fhTitle = new JLabel("Đăng nhập tài khoản");
        fhTitle.setFont(new Font("Segoe UI", Font.BOLD, 17));
        fhTitle.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        JLabel fhHint = new JLabel("Sử dụng email và mật khẩu đã đăng ký");
        fhHint.setFont(ChuDeGiaoDien.FONT_SMALL);
        fhHint.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        fhText.add(fhTitle);
        fhText.add(Box.createVerticalStrut(2));
        fhText.add(fhHint);
        formHead.add(fhText, BorderLayout.CENTER);

        fc.gridy = 0;
        fc.insets = new Insets(0, 0, 22, 0);
        formCol.add(formHead, fc);

        fc.gridy = 1;
        fc.insets = new Insets(0, 0, 6, 0);
        formCol.add(createFieldLabel("Email"), fc);

        fc.gridy = 2;
        fc.insets = new Insets(0, 0, 14, 0);
        loginEmailField.addActionListener(e -> loginPasswordField.requestFocusInWindow());
        formCol.add(loginEmailField, fc);

        fc.gridy = 3;
        fc.insets = new Insets(0, 0, 6, 0);
        formCol.add(createFieldLabel("Mật khẩu"), fc);

        fc.gridy = 4;
        fc.insets = new Insets(0, 0, 16, 0);
        JPanel pwdRow = new JPanel(new BorderLayout(8, 0));
        pwdRow.setOpaque(false);
        loginPasswordField.addActionListener(e -> submitLogin());
        pwdRow.add(loginPasswordField, BorderLayout.CENTER);
        toggleLoginPwdBtn.setToolTipText("Hiện hoặc ẩn mật khẩu");
        toggleLoginPwdBtn.setBorder(BorderFactory.createEmptyBorder(8, 11, 8, 11));
        toggleLoginPwdBtn.addActionListener(e -> toggleLoginPasswordVisibility());
        pwdRow.add(toggleLoginPwdBtn, BorderLayout.EAST);
        formCol.add(pwdRow, fc);

        fc.gridy = 5;
        fc.insets = new Insets(0, 0, 12, 0);
        loginSubmitBtn.setFont(new Font("Segoe UI", Font.BOLD, 14));
        loginSubmitBtn.setBorder(BorderFactory.createEmptyBorder(11, 20, 11, 20));
        loginSubmitBtn.addActionListener(e -> submitLogin());
        formCol.add(loginSubmitBtn, fc);

        fc.gridy = 6;
        fc.insets = new Insets(0, 0, 10, 0);
        ChuDeGiaoDien.styleCheckBox(keepSignedInCheck);
        formCol.add(keepSignedInCheck, fc);

        fc.gridy = 7;
        fc.insets = new Insets(0, 0, 12, 0);
        formCol.add(loginMessageLabel, fc);

        fc.gridy = 8;
        fc.insets = new Insets(4, 0, 0, 0);
        JPanel linksCol = new JPanel();
        linksCol.setOpaque(false);
        linksCol.setLayout(new BoxLayout(linksCol, BoxLayout.Y_AXIS));
        JLabel forgotLink = createActionLink("Quên mật khẩu", () -> {
            clearFeedback(forgotNoticeLabel);
            forgotEmailField.setText(loginEmailField.getText().trim());
            resetOtpField.setText("");
            resetNewPwdField.setText("");
            resetConfirmPwdField.setText("");
            cardLayout.show(cardsContainer, CARD_FORGOT);
            forgotEmailField.requestFocusInWindow();
        });
        JLabel registerLink = createActionLink("Đăng ký tài khoản mới", () -> {
            clearFeedback(regMessageLabel);
            regEmailField.setText(loginEmailField.getText().trim());
            regPasswordField.setText("");
            regConfirmField.setText("");
            cardLayout.show(cardsContainer, CARD_REGISTER);
            regNameField.requestFocusInWindow();
        });
        linksCol.add(forgotLink);
        linksCol.add(Box.createVerticalStrut(10));
        linksCol.add(registerLink);
        formCol.add(linksCol, fc);

        cc.gridx = 0;
        cc.weightx = 0.48;
        cc.insets = new Insets(4, 4, 4, 34);
        card.add(formCol, cc);

        // ===== Đường kẻ dọc phân cách giống bố cục UltraViewer =====
        JPanel divider = new JPanel();
        divider.setBackground(ChuDeGiaoDien.BORDER_SUBTLE);
        divider.setPreferredSize(new Dimension(1, 340));
        cc.gridx = 1;
        cc.weightx = 0.0;
        cc.fill = GridBagConstraints.VERTICAL;
        cc.insets = new Insets(10, 0, 10, 0);
        card.add(divider, cc);

        // ===== Cột phải: Nội dung giới thiệu Danh bạ online =====
        JPanel infoCol = new JPanel();
        infoCol.setOpaque(false);
        infoCol.setLayout(new BoxLayout(infoCol, BoxLayout.Y_AXIS));

        JTextArea promoTitle = createWrapTextArea(
                "Bạn không cần nhớ địa chỉ IP và mật khẩu PIN của máy cần điều khiển",
                new Font("Segoe UI", Font.BOLD, 18),
                ChuDeGiaoDien.TEXT_PRIMARY
        );
        promoTitle.setAlignmentX(LEFT_ALIGNMENT);

        JTextArea promoDesc = createWrapTextArea(
                "Đăng nhập bằng tài khoản Điều Khiển Từ Xa của bạn để quản lý và kết nối nhanh các thiết bị đã lưu.",
                new Font("Segoe UI", Font.PLAIN, 14),
                ChuDeGiaoDien.TEXT_SECONDARY
        );
        promoDesc.setAlignmentX(LEFT_ALIGNMENT);

        infoCol.add(Box.createVerticalStrut(12));
        infoCol.add(promoTitle);
        infoCol.add(Box.createVerticalStrut(12));
        infoCol.add(promoDesc);
        infoCol.add(Box.createVerticalStrut(26));

        infoCol.add(createBenefitRow(
                BieuTuongVector.Kind.USER_BOOK,
                "Quản lý máy tính theo nhóm",
                "Phân loại Cá nhân, Công ty, Khách hàng kèm ghi chú rõ ràng."
        ));
        infoCol.add(Box.createVerticalStrut(16));
        infoCol.add(createBenefitRow(
                BieuTuongVector.Kind.CONNECT,
                "Điền nhanh thông tin kết nối",
                "Nhấp đúp vào một máy trong danh bạ để chuyển ngay sang màn hình điều khiển."
        ));
        infoCol.add(Box.createVerticalStrut(16));
        infoCol.add(createBenefitRow(
                BieuTuongVector.Kind.SHIELD,
                "Bảo mật tài khoản an toàn",
                "Mật khẩu được mã hóa mạnh PBKDF2-HMAC-SHA256 kèm muối ngẫu nhiên riêng biệt."
        ));
        infoCol.add(Box.createVerticalGlue());

        cc.gridx = 2;
        cc.weightx = 0.52;
        cc.fill = GridBagConstraints.BOTH;
        cc.insets = new Insets(4, 34, 4, 4);
        card.add(infoCol, cc);

        GridBagConstraints wc = new GridBagConstraints();
        wc.gridx = 0;
        wc.gridy = 0;
        wc.weightx = 1.0;
        wc.weighty = 1.0;
        wc.fill = GridBagConstraints.HORIZONTAL;
        wc.anchor = GridBagConstraints.NORTH;
        wc.insets = new Insets(8, 0, 0, 0);
        wrapper.add(card, wc);
        return wrapper;
    }

    private JPanel buildRegisterCard() {
        JPanel wrapper = new JPanel(new GridBagLayout());
        wrapper.setOpaque(false);

        SurfaceCard card = new SurfaceCard(new GridBagLayout(), 16, 28);
        card.setMinimumSize(new Dimension(460, 0));
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridx = 0;
        gc.weightx = 1.0;
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.anchor = GridBagConstraints.WEST;

        JLabel title = new JLabel("Đăng ký tài khoản mới");
        title.setFont(new Font("Segoe UI", Font.BOLD, 18));
        title.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        JLabel hint = new JLabel("Tạo tài khoản để lưu danh bạ máy tính và đồng bộ lịch sử hỗ trợ");
        hint.setFont(ChuDeGiaoDien.FONT_SMALL);
        hint.setForeground(ChuDeGiaoDien.TEXT_MUTED);

        gc.gridy = 0;
        gc.insets = new Insets(0, 0, 3, 0);
        card.add(title, gc);
        gc.gridy = 1;
        gc.insets = new Insets(0, 0, 18, 0);
        card.add(hint, gc);

        gc.gridy = 2;
        gc.insets = new Insets(0, 0, 5, 0);
        card.add(createFieldLabel("Họ và tên"), gc);
        gc.gridy = 3;
        gc.insets = new Insets(0, 0, 12, 0);
        card.add(regNameField, gc);

        gc.gridy = 4;
        gc.insets = new Insets(0, 0, 5, 0);
        card.add(createFieldLabel("Email"), gc);
        gc.gridy = 5;
        gc.insets = new Insets(0, 0, 12, 0);
        card.add(regEmailField, gc);

        gc.gridy = 6;
        gc.insets = new Insets(0, 0, 5, 0);
        card.add(createFieldLabel("Mật khẩu"), gc);
        gc.gridy = 7;
        gc.insets = new Insets(0, 0, 12, 0);
        card.add(regPasswordField, gc);

        gc.gridy = 8;
        gc.insets = new Insets(0, 0, 5, 0);
        card.add(createFieldLabel("Xác nhận mật khẩu"), gc);
        gc.gridy = 9;
        gc.insets = new Insets(0, 0, 12, 0);
        regConfirmField.addActionListener(e -> submitRegister());
        card.add(regConfirmField, gc);

        gc.gridy = 10;
        gc.insets = new Insets(0, 0, 10, 0);
        ChuDeGiaoDien.styleCheckBox(regKeepSignedInCheck);
        card.add(regKeepSignedInCheck, gc);

        gc.gridy = 11;
        gc.insets = new Insets(0, 0, 10, 0);
        card.add(regMessageLabel, gc);

        JPanel btnRow = new JPanel(new GridLayout(1, 2, 12, 0));
        btnRow.setOpaque(false);
        ModernButton backBtn = new ModernButton("Quay lại đăng nhập", null, ButtonVariant.SECONDARY);
        backBtn.addActionListener(e -> {
            clearFeedback(loginMessageLabel);
            cardLayout.show(cardsContainer, CARD_LOGIN);
        });
        regSubmitBtn.addActionListener(e -> submitRegister());
        btnRow.add(backBtn);
        btnRow.add(regSubmitBtn);

        gc.gridy = 12;
        gc.insets = new Insets(4, 0, 0, 0);
        card.add(btnRow, gc);

        GridBagConstraints wc = new GridBagConstraints();
        wc.anchor = GridBagConstraints.NORTH;
        wc.weightx = 1.0;
        wc.weighty = 1.0;
        wc.insets = new Insets(8, 0, 12, 0);
        wrapper.add(card, wc);
        return wrapper;
    }

    private JPanel buildForgotPasswordCard() {
        JPanel wrapper = new JPanel(new GridBagLayout());
        wrapper.setOpaque(false);

        SurfaceCard card = new SurfaceCard(new GridBagLayout(), 16, 28);
        card.setMinimumSize(new Dimension(480, 0));
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridx = 0;
        gc.weightx = 1.0;
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.anchor = GridBagConstraints.WEST;

        JLabel title = new JLabel("Khôi phục mật khẩu");
        title.setFont(new Font("Segoe UI", Font.BOLD, 18));
        title.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        JTextArea hint = createWrapTextArea(
                "Bước 1: Nhập email để tạo mã khôi phục 6 số (hiệu lực 15 phút). "
                        + "Bước 2: Nhập mã và đặt mật khẩu mới.",
                ChuDeGiaoDien.FONT_SMALL,
                ChuDeGiaoDien.TEXT_MUTED
        );

        gc.gridy = 0;
        gc.insets = new Insets(0, 0, 4, 0);
        card.add(title, gc);
        gc.gridy = 1;
        gc.insets = new Insets(0, 0, 16, 0);
        card.add(hint, gc);

        gc.gridy = 2;
        gc.insets = new Insets(0, 0, 5, 0);
        card.add(createFieldLabel("Email tài khoản"), gc);

        JPanel emailRow = new JPanel(new BorderLayout(8, 0));
        emailRow.setOpaque(false);
        emailRow.add(forgotEmailField, BorderLayout.CENTER);
        sendResetCodeBtn.addActionListener(e -> submitCreateResetCode());
        emailRow.add(sendResetCodeBtn, BorderLayout.EAST);
        gc.gridy = 3;
        gc.insets = new Insets(0, 0, 12, 0);
        card.add(emailRow, gc);

        gc.gridy = 4;
        gc.insets = new Insets(0, 0, 5, 0);
        card.add(createFieldLabel("Mã khôi phục (6 chữ số)"), gc);
        gc.gridy = 5;
        gc.insets = new Insets(0, 0, 12, 0);
        card.add(resetOtpField, gc);

        gc.gridy = 6;
        gc.insets = new Insets(0, 0, 5, 0);
        card.add(createFieldLabel("Mật khẩu mới"), gc);
        gc.gridy = 7;
        gc.insets = new Insets(0, 0, 12, 0);
        card.add(resetNewPwdField, gc);

        gc.gridy = 8;
        gc.insets = new Insets(0, 0, 5, 0);
        card.add(createFieldLabel("Xác nhận mật khẩu mới"), gc);
        gc.gridy = 9;
        gc.insets = new Insets(0, 0, 12, 0);
        resetConfirmPwdField.addActionListener(e -> submitResetPassword());
        card.add(resetConfirmPwdField, gc);

        gc.gridy = 10;
        gc.insets = new Insets(0, 0, 10, 0);
        card.add(forgotNoticeLabel, gc);

        JPanel btnRow = new JPanel(new GridLayout(1, 2, 12, 0));
        btnRow.setOpaque(false);
        ModernButton backBtn = new ModernButton("Quay lại đăng nhập", null, ButtonVariant.SECONDARY);
        backBtn.addActionListener(e -> {
            clearFeedback(loginMessageLabel);
            cardLayout.show(cardsContainer, CARD_LOGIN);
        });
        resetSubmitBtn.addActionListener(e -> submitResetPassword());
        btnRow.add(backBtn);
        btnRow.add(resetSubmitBtn);

        gc.gridy = 11;
        gc.insets = new Insets(4, 0, 0, 0);
        card.add(btnRow, gc);

        GridBagConstraints wc = new GridBagConstraints();
        wc.anchor = GridBagConstraints.NORTH;
        wc.weightx = 1.0;
        wc.weighty = 1.0;
        wc.insets = new Insets(8, 0, 12, 0);
        wrapper.add(card, wc);
        return wrapper;
    }

    private JPanel buildContactsDashboard() {
        JPanel root = new JPanel(new BorderLayout(0, 16));
        root.setOpaque(false);

        // Thẻ thông tin tài khoản đang đăng nhập
        SurfaceCard accountBar = new SurfaceCard(new BorderLayout(16, 0), 14, 16);
        JPanel leftUser = new JPanel(new BorderLayout(12, 0));
        leftUser.setOpaque(false);
        leftUser.add(new IconBadge(
                BieuTuongVector.Kind.USER,
                ChuDeGiaoDien.STATUS_LIVE_BG,
                ChuDeGiaoDien.STATUS_LIVE_BORDER,
                ChuDeGiaoDien.STATUS_LIVE
        ), BorderLayout.WEST);

        JPanel userTexts = new JPanel();
        userTexts.setOpaque(false);
        userTexts.setLayout(new BoxLayout(userTexts, BoxLayout.Y_AXIS));
        userGreetingLabel.setFont(ChuDeGiaoDien.FONT_SECTION);
        userGreetingLabel.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        userEmailLabel.setFont(ChuDeGiaoDien.FONT_SMALL);
        userEmailLabel.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        userTexts.add(userGreetingLabel);
        userTexts.add(Box.createVerticalStrut(2));
        userTexts.add(userEmailLabel);
        leftUser.add(userTexts, BorderLayout.CENTER);
        accountBar.add(leftUser, BorderLayout.CENTER);

        JPanel rightActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        rightActions.setOpaque(false);
        ModernButton addBtn = new ModernButton(
                "Thêm máy tính", BieuTuongVector.of(BieuTuongVector.Kind.PLUS), ButtonVariant.ACCENT);
        addBtn.addActionListener(e -> showContactDialog(null));
        ModernButton changePwdBtn = new ModernButton(
                "Đổi mật khẩu", BieuTuongVector.of(BieuTuongVector.Kind.LOCK), ButtonVariant.SECONDARY);
        changePwdBtn.addActionListener(e -> showChangePasswordDialog());
        ModernButton logoutBtn = new ModernButton(
                "Đăng xuất", BieuTuongVector.of(BieuTuongVector.Kind.LOGOUT), ButtonVariant.DANGER);
        logoutBtn.addActionListener(e -> logout());
        rightActions.add(addBtn);
        rightActions.add(changePwdBtn);
        rightActions.add(logoutBtn);
        accountBar.add(rightActions, BorderLayout.EAST);

        root.add(accountBar, BorderLayout.NORTH);

        // Thẻ bảng danh bạ online
        SurfaceCard listCard = new SurfaceCard(new BorderLayout(0, 14), 14, 18);

        JPanel toolbar = new JPanel(new BorderLayout(10, 0));
        toolbar.setOpaque(false);
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                applyContactsFilter();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                applyContactsFilter();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                applyContactsFilter();
            }
        });
        toolbar.add(searchField, BorderLayout.CENTER);

        JPanel filterRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        filterRight.setOpaque(false);
        ChuDeGiaoDien.styleComboBox(scopeFilterCombo, ChuDeGiaoDien.FONT_BODY);
        scopeFilterCombo.setPreferredSize(new Dimension(150, 40));
        scopeFilterCombo.addActionListener(e -> {
            if (!updatingGroupFilter) {
                applyContactsFilter();
            }
        });
        filterRight.add(scopeFilterCombo);
        ChuDeGiaoDien.styleComboBox(groupFilterCombo, ChuDeGiaoDien.FONT_BODY);
        groupFilterCombo.setPreferredSize(new Dimension(145, 40));
        groupFilterCombo.addActionListener(e -> {
            if (!updatingGroupFilter) {
                applyContactsFilter();
            }
        });
        filterRight.add(groupFilterCombo);
        ModernButton refreshBtn = new ModernButton(
                "Làm mới", BieuTuongVector.of(BieuTuongVector.Kind.REFRESH), ButtonVariant.SECONDARY);
        refreshBtn.addActionListener(e -> reloadContactsAsync());
        filterRight.add(refreshBtn);
        toolbar.add(filterRight, BorderLayout.EAST);
        listCard.add(toolbar, BorderLayout.NORTH);

        ChuDeGiaoDien.styleTable(contactsTable, 3, 4, 6);
        contactsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        contactsTable.setDefaultRenderer(Object.class, new javax.swing.table.DefaultTableCellRenderer() {
            @Override
            public java.awt.Component getTableCellRendererComponent(
                    JTable tbl, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                JLabel lbl = (JLabel) super.getTableCellRendererComponent(tbl, value, isSelected, hasFocus, row, column);
                lbl.setOpaque(true);
                boolean monoCol = (column == 3 || column == 4 || column == 6);
                boolean sharedBadgeCol = (column == 1 && "Dùng chung".equals(value));
                lbl.setFont(monoCol ? ChuDeGiaoDien.FONT_MONO
                        : (sharedBadgeCol ? ChuDeGiaoDien.FONT_BODY_MEDIUM : ChuDeGiaoDien.FONT_BODY));
                lbl.setBackground(isSelected ? ChuDeGiaoDien.ACCENT_SURFACE
                        : (sharedBadgeCol ? ChuDeGiaoDien.ACCENT_SURFACE : Color.WHITE));
                lbl.setForeground(isSelected ? ChuDeGiaoDien.ACCENT_TEXT
                        : (sharedBadgeCol ? ChuDeGiaoDien.ACCENT_TEXT
                        : (monoCol || column == 1 ? ChuDeGiaoDien.TEXT_SECONDARY : ChuDeGiaoDien.TEXT_PRIMARY)));
                lbl.setToolTipText(value == null ? null : value.toString());
                lbl.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
                return lbl;
            }
        });
        contactsTable.getColumnModel().getColumn(0).setPreferredWidth(145);
        contactsTable.getColumnModel().getColumn(1).setPreferredWidth(92);
        contactsTable.getColumnModel().getColumn(1).setMinWidth(86);
        contactsTable.getColumnModel().getColumn(2).setPreferredWidth(88);
        contactsTable.getColumnModel().getColumn(3).setPreferredWidth(205);
        contactsTable.getColumnModel().getColumn(4).setPreferredWidth(58);
        contactsTable.getColumnModel().getColumn(4).setMaxWidth(68);
        contactsTable.getColumnModel().getColumn(5).setPreferredWidth(160);
        contactsTable.getColumnModel().getColumn(6).setPreferredWidth(162);
        contactsTable.getColumnModel().getColumn(6).setMinWidth(155);
        contactsTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                updateSelectedContactActionState();
            }
        });
        contactsTable.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && contactsTable.getSelectedRow() >= 0) {
                    connectSelectedContact();
                }
            }
        });

        JScrollPane sp = new JScrollPane(contactsTable);
        sp.getViewport().setBackground(Color.WHITE);
        sp.setBorder(BorderFactory.createLineBorder(ChuDeGiaoDien.BORDER_SUBTLE));
        listCard.add(sp, BorderLayout.CENTER);

        JPanel footer = new JPanel(new BorderLayout(12, 0));
        footer.setOpaque(false);
        JPanel footBtns = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        footBtns.setOpaque(false);
        ModernButton connectBtn = new ModernButton(
                "Kết nối ngay", BieuTuongVector.of(BieuTuongVector.Kind.CONNECT), ButtonVariant.PRIMARY);
        connectBtn.addActionListener(e -> connectSelectedContact());
        editContactBtn.addActionListener(e -> editSelectedContact());
        deleteContactBtn.addActionListener(e -> deleteSelectedContact());
        footBtns.add(connectBtn);
        footBtns.add(editContactBtn);
        footBtns.add(deleteContactBtn);
        footer.add(footBtns, BorderLayout.WEST);

        contactsCountLabel.setFont(ChuDeGiaoDien.FONT_SMALL);
        contactsCountLabel.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        footer.add(contactsCountLabel, BorderLayout.EAST);
        listCard.add(footer, BorderLayout.SOUTH);

        root.add(listCard, BorderLayout.CENTER);
        return root;
    }

    // =========================================================================================
    // API TÍCH HỢP VỚI CuaSoChinh
    // =========================================================================================

    public AccountInfo getCurrentAccount() {
        return currentAccount;
    }

    public void setOnContactsChanged(Runnable onContactsChanged) {
        this.onContactsChanged = onContactsChanged;
    }

    public void setOnSqlReconnected(Runnable onSqlReconnected) {
        // Kết nối dữ liệu chạy hoàn toàn tự động ở nền
    }

    public List<ContactRow> getCurrentContacts() {
        return new ArrayList<>(allContacts);
    }

    public void onSqlReadyAndTryAutoLogin() {
        if (!dbManager.isOnline()) {
            return;
        }
        authExecutor.execute(() -> {
            SavedSession saved = sessionStore.load();
            if (saved == null || !dbManager.isOnline()) {
                return;
            }
            AuthResult res = dbManager.resumeSessionByToken(saved.token());
            if (res.success() && res.account() != null) {
                SwingUtilities.invokeLater(() -> {
                    loginEmailField.setText(res.account().email());
                    applySignedInState(res.account(), res.sessionToken());
                    if (auditLog != null) {
                        auditLog.log("Đăng nhập", res.account().email(), "Tự động khôi phục phiên đã giữ đăng nhập");
                    }
                });
            } else {
                sessionStore.clear();
                SwingUtilities.invokeLater(() -> {
                    if (!saved.email().isEmpty()) {
                        loginEmailField.setText(saved.email());
                    }
                });
            }
        });
    }

    public void notifyConnectionSucceeded(String address, int port) {
        AccountInfo acc = this.currentAccount;
        if (acc == null || address == null || address.isBlank() || !dbManager.isOnline()) {
            return;
        }
        authExecutor.execute(() -> {
            dbManager.markContactConnectedSync(acc.accountId(), address, port);
            List<ContactRow> loaded = dbManager.queryOnlineContacts(acc.accountId());
            SwingUtilities.invokeLater(() -> {
                if (this.currentAccount != null && this.currentAccount.accountId() == acc.accountId()) {
                    allContacts.clear();
                    allContacts.addAll(loaded);
                    rebuildGroupFilterOptions();
                    applyContactsFilter();
                    if (onContactsChanged != null) {
                        onContactsChanged.run();
                    }
                }
            });
        });
    }

    public void shutdown() {
        authExecutor.shutdownNow();
    }

    /**
     * Chỉ dùng cho kiểm thử tự động chụp ảnh giao diện xem trước màn hình Danh bạ online khi đã đăng nhập.
     */
    public void applyContactsPreviewStateForScreenshot() {
        AccountInfo sample = new AccountInfo(1, "nguyenvana@example.com", "Nguyễn Văn A", "HOAT_DONG", "", "");
        this.currentAccount = sample;
        userGreetingLabel.setText("Xin chào, " + sample.fullName());
        userEmailLabel.setText(sample.email());
        allContacts.clear();
        allContacts.add(new ContactRow(1, 1, "Máy tính văn phòng", "Công ty", "192.168.1.24", 9500, "Tầng 3 — phòng kỹ thuật", "2026-12-25 09:42:10", false, sample.fullName()));
        allContacts.add(new ContactRow(2, 1, "Laptop ở nhà", "Cá nhân", "192.168.1.18", 9500, "Máy cá nhân Windows 11", "2026-12-24 21:15:03", false, sample.fullName()));
        allContacts.add(new ContactRow(3, 2, "Máy bạn Minh (Hỗ trợ)", "Nhóm bạn", "abc123.run.pinggy-free.link", 443, "Hỗ trợ cài đặt phần mềm", "2026-12-23 14:20:55", true, "Trần Minh B"));
        rebuildGroupFilterOptions();
        applyContactsFilter();
        cardLayout.show(cardsContainer, CARD_CONTACTS);
    }

    // =========================================================================================
    // XỬ LÝ NGHIỆP VỤ ĐĂNG NHẬP / ĐĂNG KÝ / KHÔI PHỤC / DANH BẠ
    // =========================================================================================

    private void toggleLoginPasswordVisibility() {
        loginPwdVisible = !loginPwdVisible;
        loginPasswordField.setEchoChar(loginPwdVisible ? (char) 0 : '•');
        toggleLoginPwdBtn.setIcon(BieuTuongVector.of(
                loginPwdVisible ? BieuTuongVector.Kind.EYE_OFF : BieuTuongVector.Kind.EYE));
    }

    private void submitLogin() {
        if (!loginSubmitBtn.isEnabled()) {
            return;
        }
        String email = loginEmailField.getText().trim();
        char[] password = loginPasswordField.getPassword();
        boolean keep = keepSignedInCheck.isSelected();

        if (email.isEmpty()) {
            showFeedback(loginMessageLabel, "Vui lòng nhập địa chỉ Email.", true);
            Arrays.fill(password, '\0');
            loginEmailField.requestFocusInWindow();
            return;
        }
        if (password.length == 0) {
            showFeedback(loginMessageLabel, "Vui lòng nhập mật khẩu.", true);
            loginPasswordField.requestFocusInWindow();
            return;
        }

        loginSubmitBtn.setEnabled(false);
        loginSubmitBtn.setText("Đang đăng nhập...");
        clearFeedback(loginMessageLabel);

        String deviceName = TienIchMang.getLocalHostName();
        String ip = TienIchMang.discoverLocalIpv4Addresses().get(0);
        authExecutor.execute(() -> {
            AuthResult res;
            try {
                if (!dbManager.isOnline()) {
                    dbManager.connectAndInitializeSchema(null);
                }
                if (!dbManager.isOnline()) {
                    res = new AuthResult(false, "Dịch vụ lưu trữ tài khoản chưa sẵn sàng, vui lòng thử lại sau.", null, null);
                } else {
                    res = dbManager.loginAccount(email, password, keep, deviceName, ip);
                }
            } finally {
                Arrays.fill(password, '\0');
            }
            if (res.success() && res.account() != null) {
                if (keep) {
                    sessionStore.save(res.account().email(), res.sessionToken());
                } else {
                    sessionStore.clear();
                }
            }
            SwingUtilities.invokeLater(() -> {
                loginSubmitBtn.setEnabled(true);
                loginSubmitBtn.setText("Đăng nhập");
                if (res.success() && res.account() != null) {
                    loginPasswordField.setText("");
                    applySignedInState(res.account(), res.sessionToken());
                    if (auditLog != null) {
                        auditLog.log("Đăng nhập", res.account().email(), "Đăng nhập tài khoản thành công");
                    }
                } else {
                    showFeedback(loginMessageLabel, res.message(), true);
                }
            });
        });
    }

    private void submitRegister() {
        if (!regSubmitBtn.isEnabled()) {
            return;
        }
        String name = regNameField.getText().trim();
        String email = regEmailField.getText().trim();
        char[] pwd = regPasswordField.getPassword();
        char[] confirm = regConfirmField.getPassword();
        boolean keep = regKeepSignedInCheck.isSelected();

        if (!Arrays.equals(pwd, confirm)) {
            showFeedback(regMessageLabel, "Mật khẩu xác nhận không khớp.", true);
            clearChars(pwd, confirm);
            return;
        }

        regSubmitBtn.setEnabled(false);
        regSubmitBtn.setText("Đang tạo...");
        clearFeedback(regMessageLabel);

        String deviceName = TienIchMang.getLocalHostName();
        String ip = TienIchMang.discoverLocalIpv4Addresses().get(0);
        authExecutor.execute(() -> {
            AuthResult res;
            try {
                if (!dbManager.isOnline()) {
                    dbManager.connectAndInitializeSchema(null);
                }
                if (!dbManager.isOnline()) {
                    res = new AuthResult(false, "Dịch vụ lưu trữ tài khoản chưa sẵn sàng, vui lòng thử lại sau.", null, null);
                } else {
                    res = dbManager.registerAccount(email, name, pwd, keep, deviceName, ip);
                }
            } finally {
                clearChars(pwd, confirm);
            }
            if (res.success() && res.account() != null) {
                if (keep) {
                    sessionStore.save(res.account().email(), res.sessionToken());
                } else {
                    sessionStore.clear();
                }
            }
            SwingUtilities.invokeLater(() -> {
                regSubmitBtn.setEnabled(true);
                regSubmitBtn.setText("Tạo tài khoản");
                if (res.success() && res.account() != null) {
                    regPasswordField.setText("");
                    regConfirmField.setText("");
                    applySignedInState(res.account(), res.sessionToken());
                    if (auditLog != null) {
                        auditLog.log("Đăng ký", res.account().email(), "Tạo tài khoản & danh sách thiết bị thành công");
                    }
                } else {
                    showFeedback(regMessageLabel, res.message(), true);
                }
            });
        });
    }

    private void submitCreateResetCode() {
        if (!sendResetCodeBtn.isEnabled()) {
            return;
        }
        String email = forgotEmailField.getText().trim();
        sendResetCodeBtn.setEnabled(false);
        authExecutor.execute(() -> {
            if (!dbManager.isOnline()) {
                dbManager.connectAndInitializeSchema(null);
            }
            ResetCodeResult res = dbManager.isOnline()
                    ? dbManager.createPasswordResetCode(email)
                    : new ResetCodeResult(false, "Dịch vụ lưu trữ tài khoản chưa sẵn sàng, vui lòng thử lại sau.", "");
            SwingUtilities.invokeLater(() -> {
                sendResetCodeBtn.setEnabled(true);
                if (res.success()) {
                    // Thông báo trung thực chế độ đồ án cục bộ chưa cấu hình máy chủ gửi email SMTP
                    showFeedback(
                            forgotNoticeLabel,
                            res.message() + " (Chế độ cục bộ chưa cấu hình SMTP — mã khôi phục của bạn: " + res.demoCode() + ")",
                            false
                    );
                    resetOtpField.requestFocusInWindow();
                } else {
                    showFeedback(forgotNoticeLabel, res.message(), true);
                }
            });
        });
    }

    private void submitResetPassword() {
        if (!resetSubmitBtn.isEnabled()) {
            return;
        }
        String email = forgotEmailField.getText().trim();
        String otp = resetOtpField.getText().trim();
        char[] newPwd = resetNewPwdField.getPassword();
        char[] confirm = resetConfirmPwdField.getPassword();

        if (!Arrays.equals(newPwd, confirm)) {
            showFeedback(forgotNoticeLabel, "Mật khẩu mới xác nhận không khớp.", true);
            clearChars(newPwd, confirm);
            return;
        }

        resetSubmitBtn.setEnabled(false);
        authExecutor.execute(() -> {
            ActionResult res;
            try {
                res = dbManager.resetPasswordWithCode(email, otp, newPwd);
            } finally {
                clearChars(newPwd, confirm);
            }
            SwingUtilities.invokeLater(() -> {
                resetSubmitBtn.setEnabled(true);
                if (res.success()) {
                    resetOtpField.setText("");
                    resetNewPwdField.setText("");
                    resetConfirmPwdField.setText("");
                    loginEmailField.setText(email);
                    showFeedback(loginMessageLabel, res.message(), false);
                    cardLayout.show(cardsContainer, CARD_LOGIN);
                    loginPasswordField.requestFocusInWindow();
                } else {
                    showFeedback(forgotNoticeLabel, res.message(), true);
                }
            });
        });
    }

    private void applySignedInState(AccountInfo account, String token) {
        this.currentAccount = account;
        this.currentSessionToken = token;
        userGreetingLabel.setText("Xin chào, " + account.fullName());
        userEmailLabel.setText(account.email());
        clearFeedback(loginMessageLabel);
        cardLayout.show(cardsContainer, CARD_CONTACTS);
        if (onAccountChanged != null) {
            onAccountChanged.accept(account);
        }
        reloadContactsAsync();
    }

    private void logout() {
        AccountInfo prev = this.currentAccount;
        String token = this.currentSessionToken;
        this.currentAccount = null;
        this.currentSessionToken = null;
        allContacts.clear();
        filteredContacts.clear();
        contactsTableModel.setRowCount(0);
        contactsCountLabel.setText("Tổng cộng: 0 máy");

        loginPwdVisible = false;
        loginPasswordField.setEchoChar('•');
        toggleLoginPwdBtn.setIcon(BieuTuongVector.of(BieuTuongVector.Kind.EYE));
        searchField.setText("");
        updatingGroupFilter = true;
        try {
            scopeFilterCombo.setSelectedIndex(0);
            groupFilterCombo.removeAllItems();
            groupFilterCombo.addItem(GROUP_ALL);
            groupFilterCombo.setSelectedIndex(0);
        } finally {
            updatingGroupFilter = false;
        }
        updateSelectedContactActionState();

        authExecutor.execute(() -> {
            sessionStore.clear();
            if (token != null) {
                dbManager.revokeSessionToken(token);
            }
        });
        if (auditLog != null && prev != null) {
            auditLog.log("Đăng xuất", prev.email(), "Đã đăng xuất khỏi tài khoản");
        }
        if (onAccountChanged != null) {
            onAccountChanged.accept(null);
        }
        showFeedback(loginMessageLabel, "Bạn đã đăng xuất an toàn.", false);
        cardLayout.show(cardsContainer, CARD_LOGIN);
    }

    private void reloadContactsAsync() {
        AccountInfo acc = this.currentAccount;
        if (acc == null || !dbManager.isOnline()) {
            return;
        }
        authExecutor.execute(() -> {
            List<ContactRow> loaded = dbManager.queryOnlineContacts(acc.accountId());
            SwingUtilities.invokeLater(() -> {
                if (this.currentAccount == null || this.currentAccount.accountId() != acc.accountId()) {
                    return;
                }
                allContacts.clear();
                allContacts.addAll(loaded);
                rebuildGroupFilterOptions();
                applyContactsFilter();
                if (onContactsChanged != null) {
                    onContactsChanged.run();
                }
            });
        });
    }

    private void rebuildGroupFilterOptions() {
        updatingGroupFilter = true;
        try {
            Object selected = groupFilterCombo.getSelectedItem();
            Set<String> groups = new LinkedHashSet<>();
            groups.add(GROUP_ALL);
            for (String g : DEFAULT_GROUPS) {
                groups.add(g);
            }
            for (ContactRow c : allContacts) {
                if (c.groupName() != null && !c.groupName().isBlank()) {
                    groups.add(c.groupName());
                }
            }
            groupFilterCombo.removeAllItems();
            for (String g : groups) {
                groupFilterCombo.addItem(g);
            }
            if (selected != null && groups.contains(selected.toString())) {
                groupFilterCombo.setSelectedItem(selected);
            }
        } finally {
            updatingGroupFilter = false;
        }
    }

    private void applyContactsFilter() {
        String kw = searchField.getText() == null ? "" : searchField.getText().trim().toLowerCase(Locale.ROOT);
        String scope = scopeFilterCombo.getSelectedItem() == null ? SCOPE_ALL : scopeFilterCombo.getSelectedItem().toString();
        String group = groupFilterCombo.getSelectedItem() == null ? GROUP_ALL : groupFilterCombo.getSelectedItem().toString();
        AccountInfo acc = this.currentAccount;

        filteredContacts.clear();
        contactsTableModel.setRowCount(0);
        for (ContactRow c : allContacts) {
            boolean matchScope = SCOPE_ALL.equals(scope)
                    || (SCOPE_SHARED.equals(scope) && c.shared())
                    || (SCOPE_PRIVATE.equals(scope) && !c.shared());
            boolean matchGroup = GROUP_ALL.equals(group) || group.equalsIgnoreCase(c.groupName());
            String owner = c.ownerName() == null ? "" : c.ownerName();
            boolean matchKw = kw.isEmpty()
                    || c.alias().toLowerCase(Locale.ROOT).contains(kw)
                    || c.address().toLowerCase(Locale.ROOT).contains(kw)
                    || c.groupName().toLowerCase(Locale.ROOT).contains(kw)
                    || c.note().toLowerCase(Locale.ROOT).contains(kw)
                    || owner.toLowerCase(Locale.ROOT).contains(kw);
            if (matchScope && matchGroup && matchKw) {
                filteredContacts.add(c);
                boolean isOwner = acc != null && c.accountId() == acc.accountId();
                String scopeLabel = c.shared() ? "Dùng chung" : "Cá nhân";
                String ownerAndNote;
                if (isOwner) {
                    ownerAndNote = c.note().isEmpty() ? "Của bạn" : c.note();
                } else {
                    String who = owner.isEmpty() ? "Thành viên" : owner;
                    ownerAndNote = c.note().isEmpty() ? who : (who + " • " + c.note());
                }
                contactsTableModel.addRow(new Object[]{
                        c.alias(), scopeLabel, c.groupName(), c.address(), c.port(), ownerAndNote, c.lastConnectedAt()
                });
            }
        }
        contactsCountLabel.setText("Hiển thị: " + filteredContacts.size() + " / " + allContacts.size() + " máy");
        updateSelectedContactActionState();
    }

    private void updateSelectedContactActionState() {
        AccountInfo acc = this.currentAccount;
        ContactRow chosen = getSelectedContact();
        if (acc == null || chosen == null) {
            editContactBtn.setEnabled(true);
            deleteContactBtn.setEnabled(true);
            editContactBtn.setToolTipText(null);
            deleteContactBtn.setToolTipText(null);
            return;
        }
        boolean canModify = (chosen.accountId() == acc.accountId());
        editContactBtn.setEnabled(canModify);
        deleteContactBtn.setEnabled(canModify);
        String lockTip = canModify ? null : "Chỉ người tạo liên hệ này (" + chosen.ownerName() + ") mới có quyền sửa/xóa";
        editContactBtn.setToolTipText(lockTip);
        deleteContactBtn.setToolTipText(lockTip);
    }

    private ContactRow getSelectedContact() {
        int row = contactsTable.getSelectedRow();
        if (row < 0 || row >= filteredContacts.size()) {
            return null;
        }
        return filteredContacts.get(row);
    }

    private void connectSelectedContact() {
        ContactRow chosen = getSelectedContact();
        if (chosen == null) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một máy tính trong danh bạ trước.", "Chưa chọn máy", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (onConnectContact != null) {
            onConnectContact.accept(chosen);
        }
    }

    private void editSelectedContact() {
        AccountInfo acc = this.currentAccount;
        ContactRow chosen = getSelectedContact();
        if (acc == null || chosen == null) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một máy tính cần sửa.", "Chưa chọn máy", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (chosen.accountId() != acc.accountId()) {
            JOptionPane.showMessageDialog(this,
                    "Chỉ người tạo liên hệ này (" + chosen.ownerName() + ") mới có quyền chỉnh sửa.",
                    "Không có quyền sửa", JOptionPane.WARNING_MESSAGE);
            return;
        }
        showContactDialog(chosen);
    }

    private void deleteSelectedContact() {
        AccountInfo acc = this.currentAccount;
        ContactRow chosen = getSelectedContact();
        if (acc == null || chosen == null) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một máy tính cần xóa.", "Chưa chọn máy", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (chosen.accountId() != acc.accountId()) {
            JOptionPane.showMessageDialog(this,
                    "Chỉ người tạo liên hệ này (" + chosen.ownerName() + ") mới có quyền xóa.",
                    "Không có quyền xóa", JOptionPane.WARNING_MESSAGE);
            return;
        }
        int confirm = JOptionPane.showConfirmDialog(
                this,
                "Bạn có chắc muốn xóa \"" + chosen.alias() + "\" (" + chosen.address() + ":" + chosen.port() + ") khỏi danh sách thiết bị?",
                "Xác nhận xóa",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE
        );
        if (confirm != JOptionPane.YES_OPTION) {
            return;
        }
        authExecutor.execute(() -> {
            ActionResult res = dbManager.deleteOnlineContact(acc.accountId(), chosen.contactId());
            SwingUtilities.invokeLater(() -> {
                if (res.success()) {
                    reloadContactsAsync();
                } else {
                    JOptionPane.showMessageDialog(this, res.message(), "Không thể xóa", JOptionPane.ERROR_MESSAGE);
                }
            });
        });
    }

    private void showContactDialog(ContactRow existing) {
        AccountInfo acc = this.currentAccount;
        if (acc == null) {
            return;
        }
        ModernTextField aliasField = new ModernTextField(existing != null ? existing.alias() : "", "Ví dụ: Laptop văn phòng", 22, ChuDeGiaoDien.FONT_BODY);
        JComboBox<String> groupBox = new JComboBox<>(DEFAULT_GROUPS);
        groupBox.setEditable(true);
        ChuDeGiaoDien.styleComboBox(groupBox, ChuDeGiaoDien.FONT_BODY);
        groupBox.setSelectedItem(existing != null ? existing.groupName() : "Cá nhân");
        ModernTextField addrField = new ModernTextField(existing != null ? existing.address() : "", "192.168.1.25 hoặc mã xuyên mạng", 22, ChuDeGiaoDien.FONT_MONO);
        ModernTextField portField = new ModernTextField(existing != null ? String.valueOf(existing.port()) : "9500", "9500", 8, ChuDeGiaoDien.FONT_MONO);
        ModernTextField noteField = new ModernTextField(existing != null ? existing.note() : "", "Ghi chú vị trí / người dùng", 22, ChuDeGiaoDien.FONT_BODY);
        JCheckBox shareCheck = new JCheckBox("Chia sẻ vào danh bạ dùng chung cho mọi tài khoản", existing != null && existing.shared());
        ChuDeGiaoDien.styleCheckBox(shareCheck);

        JPanel form = new JPanel(new GridLayout(0, 1, 0, 6));
        form.add(createFieldLabel("Tên gợi nhớ"));
        form.add(aliasField);
        form.add(createFieldLabel("Nhóm"));
        form.add(groupBox);
        form.add(createFieldLabel("Địa chỉ IP / Mã xuyên mạng"));
        form.add(addrField);
        form.add(createFieldLabel("Cổng kết nối"));
        form.add(portField);
        form.add(createFieldLabel("Ghi chú"));
        form.add(noteField);
        form.add(shareCheck);

        while (true) {
            int opt = JOptionPane.showConfirmDialog(
                    this,
                    form,
                    existing == null ? "Thêm máy tính vào thiết bị đã lưu" : "Chỉnh sửa thông tin máy tính",
                    JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.PLAIN_MESSAGE
            );
            if (opt != JOptionPane.OK_OPTION) {
                return;
            }
            String alias = aliasField.getText().trim();
            if (alias.isEmpty()) {
                JOptionPane.showMessageDialog(this, "Vui lòng nhập tên gợi nhớ cho máy tính.", "Thiếu thông tin", JOptionPane.WARNING_MESSAGE);
                continue;
            }
            int extractedPort = extractPortFromAddress(addrField.getText());
            String addr = normalizeContactAddress(addrField.getText());
            if (addr.isEmpty()) {
                JOptionPane.showMessageDialog(this, "Vui lòng nhập địa chỉ IP hoặc mã xuyên mạng.", "Thiếu thông tin", JOptionPane.WARNING_MESSAGE);
                continue;
            }
            int port;
            try {
                port = Integer.parseInt(portField.getText().trim());
                if (port < 1 || port > 65535) {
                    JOptionPane.showMessageDialog(this, "Cổng kết nối phải nằm trong khoảng 1 - 65535.", "Dữ liệu không hợp lệ", JOptionPane.WARNING_MESSAGE);
                    continue;
                }
            } catch (NumberFormatException ex) {
                JOptionPane.showMessageDialog(this, "Cổng kết nối phải là con số (ví dụ: 9500).", "Dữ liệu không hợp lệ", JOptionPane.WARNING_MESSAGE);
                continue;
            }
            if (extractedPort > 0 && port == 9500 && !PhienMayKhach.isInternetTunnelAddress(addr)) {
                port = extractedPort;
            }
            if (PhienMayKhach.isInternetTunnelAddress(addr) && port == 9500) {
                port = 443;
            }
            Object rawGroup = groupBox.isEditable() ? groupBox.getEditor().getItem() : groupBox.getSelectedItem();
            String group = (rawGroup == null || rawGroup.toString().trim().isEmpty()) ? "Cá nhân" : rawGroup.toString().trim();
            final int finalPort = port;
            String note = noteField.getText().trim();
            boolean shared = shareCheck.isSelected();

            authExecutor.execute(() -> {
                ActionResult res = (existing == null)
                        ? dbManager.addOnlineContact(acc.accountId(), alias, group, addr, finalPort, note, shared)
                        : dbManager.updateOnlineContact(acc.accountId(), existing.contactId(), alias, group, addr, finalPort, note, shared);
                SwingUtilities.invokeLater(() -> {
                    if (res.success()) {
                        reloadContactsAsync();
                    } else {
                        JOptionPane.showMessageDialog(this, res.message(), "Không thể lưu", JOptionPane.WARNING_MESSAGE);
                    }
                });
            });
            return;
        }
    }

    private void showChangePasswordDialog() {
        AccountInfo acc = this.currentAccount;
        if (acc == null) {
            return;
        }
        ModernPasswordField oldPwd = new ModernPasswordField("Nhập mật khẩu hiện tại", 22);
        ModernPasswordField newPwd = new ModernPasswordField("Tối thiểu 6 ký tự", 22);
        ModernPasswordField confirmPwd = new ModernPasswordField("Nhập lại mật khẩu mới", 22);

        JPanel form = new JPanel(new GridLayout(0, 1, 0, 6));
        form.add(createFieldLabel("Mật khẩu hiện tại"));
        form.add(oldPwd);
        form.add(createFieldLabel("Mật khẩu mới"));
        form.add(newPwd);
        form.add(createFieldLabel("Xác nhận mật khẩu mới"));
        form.add(confirmPwd);

        int opt = JOptionPane.showConfirmDialog(
                this, form, "Đổi mật khẩu tài khoản", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (opt != JOptionPane.OK_OPTION) {
            return;
        }
        char[] cur = oldPwd.getPassword();
        char[] nxt = newPwd.getPassword();
        char[] cfm = confirmPwd.getPassword();
        if (!Arrays.equals(nxt, cfm)) {
            clearChars(cur, nxt, cfm);
            JOptionPane.showMessageDialog(this, "Mật khẩu mới xác nhận không khớp.", "Kiểm tra lại", JOptionPane.WARNING_MESSAGE);
            return;
        }
        authExecutor.execute(() -> {
            ActionResult res;
            try {
                res = dbManager.changePassword(acc.accountId(), cur, nxt);
            } finally {
                clearChars(cur, nxt, cfm);
            }
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(
                    this,
                    res.message(),
                    res.success() ? "Thành công" : "Không thể đổi mật khẩu",
                    res.success() ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.ERROR_MESSAGE
            ));
        });
    }

    // =========================================================================================
    // TIỆN ÍCH HIỂN THỊ
    // =========================================================================================

    private static JLabel createFieldLabel(String text) {
        JLabel lbl = new JLabel(text);
        lbl.setFont(ChuDeGiaoDien.FONT_BODY_MEDIUM);
        lbl.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        return lbl;
    }

    private static JTextArea createFeedbackArea() {
        JTextArea area = new JTextArea(" ");
        area.setFont(ChuDeGiaoDien.FONT_SMALL);
        area.setForeground(ChuDeGiaoDien.STATUS_DANGER);
        area.setOpaque(false);
        area.setEditable(false);
        area.setFocusable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setBorder(BorderFactory.createEmptyBorder());
        return area;
    }

    private static void clearFeedback(JTextArea area) {
        area.setText(" ");
    }

    private static void showFeedback(JTextArea area, String text, boolean isError) {
        area.setForeground(isError ? ChuDeGiaoDien.STATUS_DANGER : new Color(6, 95, 70));
        area.setText(text == null || text.isBlank() ? " " : text);
    }

    @SuppressWarnings("unchecked")
    private static JLabel createActionLink(String text, Runnable onClick) {
        JLabel link = new JLabel(text);
        Font base = new Font("Segoe UI", Font.PLAIN, 13);
        Map<TextAttribute, Object> attrs = (Map<TextAttribute, Object>) base.getAttributes();
        attrs.put(TextAttribute.UNDERLINE, TextAttribute.UNDERLINE_ON);
        link.setFont(base.deriveFont(attrs));
        link.setForeground(ChuDeGiaoDien.ACCENT);
        link.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        link.setAlignmentX(LEFT_ALIGNMENT);
        link.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                link.setForeground(ChuDeGiaoDien.ACCENT_HOVER);
            }

            @Override
            public void mouseExited(MouseEvent e) {
                link.setForeground(ChuDeGiaoDien.ACCENT);
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                onClick.run();
            }
        });
        return link;
    }

    private static JTextArea createWrapTextArea(String text, Font font, Color color) {
        JTextArea area = new JTextArea(text);
        area.setFont(font);
        area.setForeground(color);
        area.setOpaque(false);
        area.setEditable(false);
        area.setFocusable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setBorder(BorderFactory.createEmptyBorder());
        return area;
    }

    private static JPanel createBenefitRow(BieuTuongVector.Kind icon, String title, String desc) {
        JPanel row = new JPanel(new BorderLayout(12, 0));
        row.setOpaque(false);
        row.setAlignmentX(LEFT_ALIGNMENT);

        JPanel badgeTopWrap = new JPanel(new BorderLayout());
        badgeTopWrap.setOpaque(false);
        badgeTopWrap.add(new IconBadge(
                icon,
                ChuDeGiaoDien.ACCENT_SURFACE,
                ChuDeGiaoDien.ACCENT_BORDER,
                ChuDeGiaoDien.ACCENT
        ), BorderLayout.NORTH);
        row.add(badgeTopWrap, BorderLayout.WEST);

        JPanel col = new JPanel(new BorderLayout(0, 3));
        col.setOpaque(false);
        JLabel t = new JLabel(title);
        t.setFont(ChuDeGiaoDien.FONT_BODY_MEDIUM);
        t.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        JTextArea d = createWrapTextArea(desc, ChuDeGiaoDien.FONT_SMALL, ChuDeGiaoDien.TEXT_SECONDARY);
        col.add(t, BorderLayout.NORTH);
        col.add(d, BorderLayout.CENTER);
        row.add(col, BorderLayout.CENTER);
        return row;
    }

    private static int extractPortFromAddress(String raw) {
        if (raw == null) {
            return -1;
        }
        String s = stripSchemeAndPath(raw);
        int colon = s.lastIndexOf(':');
        if (colon > 0 && s.indexOf(':') == colon) {
            try {
                int p = Integer.parseInt(s.substring(colon + 1).trim());
                if (p >= 1 && p <= 65535) {
                    return p;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return -1;
    }

    private static String normalizeContactAddress(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.matches("(?i)^https?://[^/?]+/r/[A-Za-z0-9]{6,24}/?(?:\\?.*)?$")) {
            int q = trimmed.indexOf('?');
            String base = q > 0 ? trimmed.substring(0, q) : trimmed;
            return base.replaceAll("/+$", "");
        }
        String s = stripSchemeAndPath(trimmed);
        int colon = s.lastIndexOf(':');
        if (colon > 0 && s.indexOf(':') == colon) {
            String maybePort = s.substring(colon + 1).trim();
            if (maybePort.matches("\\d{1,5}")) {
                s = s.substring(0, colon);
            }
        }
        return s.trim();
    }

    private static String stripSchemeAndPath(String raw) {
        String s = raw.trim();
        int q = s.indexOf('?');
        if (q > 0) {
            s = s.substring(0, q);
        }
        if (s.regionMatches(true, 0, "https://", 0, 8)) {
            s = s.substring(8);
        } else if (s.regionMatches(true, 0, "http://", 0, 7)) {
            s = s.substring(7);
        } else if (s.regionMatches(true, 0, "wss://", 0, 6)) {
            s = s.substring(6);
        } else if (s.regionMatches(true, 0, "ws://", 0, 5)) {
            s = s.substring(5);
        }
        int slash = s.indexOf('/');
        if (slash > 0) {
            String path = s.substring(slash);
            // Giữ lại đường dẫn phòng Relay (/r/<roomId>) khi lưu vào danh bạ dùng chung
            if (path.matches("(?i)^/r/[A-Za-z0-9]{6,24}/?$")) {
                s = s.substring(0, slash) + path.replaceAll("/+$", "");
            } else {
                s = s.substring(0, slash);
            }
        }
        return s.trim();
    }

    private static void clearChars(char[]... arrays) {
        for (char[] arr : arrays) {
            if (arr != null) {
                Arrays.fill(arr, '\0');
            }
        }
    }
}
