package com.dieukhientuxa.giaodien;

import com.dieukhientuxa.ai.BoPhatHienBatThuongAi;
import com.dieukhientuxa.ai.BoPhatHienBatThuongAi.AnomalyAlert;
import com.dieukhientuxa.ai.BoPhatHienBatThuongAi.Severity;
import com.dieukhientuxa.ai.BoPhuDeTomTatAi;
import com.dieukhientuxa.ai.BoPhuDeTomTatAi.SummaryResult;
import com.dieukhientuxa.ai.BoPhuDeTomTatAi.TranscriptLine;
import com.dieukhientuxa.ai.CauNoiGiongNoiWeb;
import com.dieukhientuxa.csdl.QuanLyCsdlSql;
import com.dieukhientuxa.csdl.QuanLyCsdlSql.AnomalyAlertRow;
import com.dieukhientuxa.csdl.QuanLyCsdlSql.SessionSummaryRow;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ButtonVariant;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.IconBadge;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ModernButton;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.ModernTextField;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.StatusBadge;
import com.dieukhientuxa.giaodien.ChuDeGiaoDien.SurfaceCard;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;

/**
 * Màn hình Trợ lý AI & Bảo mật (100% tiếng Việt, chạy cục bộ giữ vững E2EE):
 * 1. Phát hiện bất thường bảo mật & mạng (EWMA + Z-score + chấm điểm rủi ro 0..100).
 * 2. Phụ đề & Tóm tắt phiên hỗ trợ trực tuyến (VoIP VAD + Whisper/Ollama cục bộ tùy chọn + trích xuất offline).
 */
public final class BangTroLyAi extends JPanel {

    public static final String TAB_ANOMALY = "ANOMALY";
    public static final String TAB_CAPTION = "CAPTION";

    private final QuanLyCsdlSql dbManager;
    private final BoPhatHienBatThuongAi anomalyEngine;
    private final BoPhuDeTomTatAi captionEngine;
    private final Supplier<String> activePeerNameSupplier;

    private final ExecutorService uiWorker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "DieuKhienTuXa-AI-UIWorker");
        t.setDaemon(true);
        return t;
    });

    private final CardLayout tabCards = new CardLayout();
    private final JPanel tabContainer = new JPanel(tabCards);
    private final ModernButton anomalyTabBtn = new ModernButton(
            "Phát hiện bất thường", BieuTuongVector.of(BieuTuongVector.Kind.SHIELD), ButtonVariant.ACCENT);
    private final ModernButton captionTabBtn = new ModernButton(
            "Phụ đề & Tóm tắt phiên", BieuTuongVector.of(BieuTuongVector.Kind.CHAT), ButtonVariant.SECONDARY);
    private final StatusBadge riskStatusBadge = new StatusBadge("Rủi ro: 0/100 • An toàn", ChuDeGiaoDien.STATUS_LIVE);

    // Anomaly widgets
    private final JLabel kpiRiskLabel = new JLabel("0 / 100");
    private final JLabel kpiUnresolvedLabel = new JLabel("0 cảnh báo");
    private final JLabel kpiSamplesLabel = new JLabel("0 mẫu mạng");
    private final JCheckBox autoProtectCheck = new JCheckBox(
            "Tự hạ 'Chỉ xem' (rủi ro >= 85)", true);
    private final JComboBox<String> severityFilterCombo = new JComboBox<>(new String[]{
            "Tất cả mức độ", "Nghiêm trọng", "Cao", "Trung bình", "Thấp"
    });
    private final DefaultTableModel alertTableModel = new DefaultTableModel(
            new Object[]{"Thời gian", "Mức độ", "Điểm", "Loại cảnh báo", "Nguồn", "Mô tả chi tiết", "Trạng thái"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTable alertTable = new JTable(alertTableModel);
    private final List<AnomalyAlert> displayedAlerts = new ArrayList<>();

    // Caption & Summary widgets
    private static final String SUMMARY_PLACEHOLDER =
            "Bấm \"Ghi giọng nói\" để tự động chép mọi lời nói tiếng Việt vào khung bên trái, sau đó bấm \"Tóm tắt phiên\" — biên bản sẽ được tổng hợp và tự động lưu lại.";

    private final CauNoiGiongNoiWeb speechBridge = new CauNoiGiongNoiWeb();
    private final JTextArea transcriptArea = new JTextArea();
    private final JLabel liveSpeechPreviewLabel = new JLabel("Sẵn sàng ghi giọng nói tiếng Việt (không cần cài đặt thêm)");
    private final ModernTextField manualNoteField = new ModernTextField(
            "", "Nhập thêm ghi chú hỗ trợ...", 20, ChuDeGiaoDien.FONT_BODY);
    private final JTextArea summaryArea = new JTextArea();
    private final StatusBadge summaryEngineBadge = new StatusBadge("Tóm tắt thông minh", ChuDeGiaoDien.ACCENT);
    private final ModernButton scanSqlBtn = new ModernButton(
            "Quét nhật ký bảo mật", BieuTuongVector.of(BieuTuongVector.Kind.SHIELD), ButtonVariant.SECONDARY);
    private final ModernButton micDictateBtn = new ModernButton(
            "Ghi giọng nói", BieuTuongVector.of(BieuTuongVector.Kind.MIC), ButtonVariant.ACCENT);
    private final ModernButton backToLiveBtn = new ModernButton(
            "Về phiên hiện tại", null, ButtonVariant.ACCENT);
    private final ModernButton summarizeBtn = new ModernButton(
            "Tóm tắt phiên", BieuTuongVector.of(BieuTuongVector.Kind.SPARK), ButtonVariant.PRIMARY);
    private final ModernButton copyBtn = new ModernButton(
            "Sao chép", BieuTuongVector.of(BieuTuongVector.Kind.COPY), ButtonVariant.SECONDARY);
    private final ModernButton exportBtn = new ModernButton(
            "Xuất .txt", BieuTuongVector.of(BieuTuongVector.Kind.LOG), ButtonVariant.SECONDARY);
    private final DefaultTableModel summaryHistoryModel = new DefaultTableModel(
            new Object[]{"Thời gian", "Đối tác", "Nguồn xử lý", "Nội dung tóm tắt"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTable summaryHistoryTable = new JTable(summaryHistoryModel);
    private final List<SessionSummaryRow> savedSummaries = new ArrayList<>();
    private SummaryResult lastGeneratedSummary;
    private String lastSummarizedTranscript = "";
    private boolean viewingHistory = false;
    private final AtomicLong summaryJobGen = new AtomicLong(0);
    private Timer copyFeedbackTimer;

    public BangTroLyAi(
            QuanLyCsdlSql dbManager,
            BoPhatHienBatThuongAi anomalyEngine,
            BoPhuDeTomTatAi captionEngine,
            Supplier<String> activePeerNameSupplier) {
        super(new BorderLayout(0, 16));
        this.dbManager = dbManager;
        this.anomalyEngine = anomalyEngine;
        this.captionEngine = captionEngine;
        this.activePeerNameSupplier = activePeerNameSupplier;
        setOpaque(false);

        buildUi();
        wireEngineListeners();
        refreshAllFromMemory();
    }

    private void buildUi() {
        // Header
        JPanel header = new JPanel(new BorderLayout(16, 0));
        header.setOpaque(false);

        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        JLabel h1 = new JLabel("Trợ lý AI & Bảo mật");
        h1.setFont(ChuDeGiaoDien.FONT_TITLE);
        h1.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        h1.setAlignmentX(LEFT_ALIGNMENT);
        JLabel sub = new JLabel("Phân tích bất thường bảo mật / mạng cục bộ và tóm tắt phiên hỗ trợ (không lộ dữ liệu E2EE)");
        sub.setFont(ChuDeGiaoDien.FONT_BODY);
        sub.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
        sub.setAlignmentX(LEFT_ALIGNMENT);
        titles.add(h1);
        titles.add(Box.createVerticalStrut(3));
        titles.add(sub);
        header.add(titles, BorderLayout.CENTER);

        JPanel headerRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        headerRight.setOpaque(false);
        headerRight.add(riskStatusBadge);
        scanSqlBtn.setToolTipText("Rà soát các đăng nhập sai mã PIN, lỗi tệp tin và truy cập bất thường trong nhật ký");
        scanSqlBtn.addActionListener(e -> scanSqlHistoryAsync());
        headerRight.add(scanSqlBtn);
        header.add(headerRight, BorderLayout.EAST);

        // Segmented sub-tab switch row + AI nâng cao button on the right
        JPanel tabRow = new JPanel(new BorderLayout(8, 0));
        tabRow.setOpaque(false);
        JPanel tabLeft = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        tabLeft.setOpaque(false);
        anomalyTabBtn.addActionListener(e -> showSubTab(TAB_ANOMALY));
        captionTabBtn.addActionListener(e -> showSubTab(TAB_CAPTION));
        tabLeft.add(anomalyTabBtn);
        tabLeft.add(captionTabBtn);
        tabRow.add(tabLeft, BorderLayout.WEST);

        ModernButton configAiTopBtn = new ModernButton(
                "Cấu hình AI nâng cao", BieuTuongVector.of(BieuTuongVector.Kind.SPARK), ButtonVariant.SECONDARY);
        configAiTopBtn.setToolTipText("Tùy chọn kết nối máy chủ Whisper / Ollama cục bộ nếu bạn tự cài riêng");
        configAiTopBtn.addActionListener(e -> showLocalAiConfigDialog());
        tabRow.add(configAiTopBtn, BorderLayout.EAST);

        JPanel topStack = new JPanel(new BorderLayout(0, 12));
        topStack.setOpaque(false);
        topStack.add(header, BorderLayout.NORTH);
        topStack.add(tabRow, BorderLayout.SOUTH);
        add(topStack, BorderLayout.NORTH);

        tabContainer.setOpaque(false);
        tabContainer.add(buildAnomalyView(), TAB_ANOMALY);
        tabContainer.add(buildCaptionSummaryView(), TAB_CAPTION);
        add(tabContainer, BorderLayout.CENTER);

        showSubTab(TAB_ANOMALY);
    }

    public void showSubTab(String tabKey) {
        boolean isAnomaly = TAB_ANOMALY.equals(tabKey);
        anomalyTabBtn.setVariant(isAnomaly ? ButtonVariant.ACCENT : ButtonVariant.SECONDARY);
        captionTabBtn.setVariant(isAnomaly ? ButtonVariant.SECONDARY : ButtonVariant.ACCENT);
        tabCards.show(tabContainer, tabKey);
    }

    private JPanel buildAnomalyView() {
        JPanel root = new JPanel(new BorderLayout(0, 14));
        root.setOpaque(false);

        // 3 KPI Mini-cards
        JPanel kpiRow = new JPanel(new GridLayout(1, 3, 16, 0));
        kpiRow.setOpaque(false);
        kpiRiskLabel.setFont(ChuDeGiaoDien.FONT_MONO_MEDIUM);
        kpiRiskLabel.setForeground(ChuDeGiaoDien.STATUS_LIVE);
        kpiUnresolvedLabel.setFont(ChuDeGiaoDien.FONT_BODY_MEDIUM);
        kpiUnresolvedLabel.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        kpiSamplesLabel.setFont(ChuDeGiaoDien.FONT_BODY_MEDIUM);
        kpiSamplesLabel.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);

        kpiRow.add(createMiniKpi(BieuTuongVector.Kind.SHIELD, ChuDeGiaoDien.STATUS_LIVE_BG, ChuDeGiaoDien.STATUS_LIVE_BORDER,
                ChuDeGiaoDien.STATUS_LIVE, "Điểm rủi ro thời gian thực", kpiRiskLabel));
        kpiRow.add(createMiniKpi(BieuTuongVector.Kind.LOG, ChuDeGiaoDien.ACCENT_SURFACE, ChuDeGiaoDien.ACCENT_BORDER,
                ChuDeGiaoDien.ACCENT, "Cảnh báo chưa xử lý", kpiUnresolvedLabel));
        kpiRow.add(createMiniKpi(BieuTuongVector.Kind.RADAR, ChuDeGiaoDien.ACCENT_SURFACE, ChuDeGiaoDien.ACCENT_BORDER,
                ChuDeGiaoDien.ACCENT, "Nền mạng EWMA đã học", kpiSamplesLabel));
        root.add(kpiRow, BorderLayout.NORTH);

        // Main alerts card
        SurfaceCard card = new SurfaceCard(new BorderLayout(0, 12), 14, 16);

        JPanel toolbar = new JPanel(new BorderLayout(10, 0));
        toolbar.setOpaque(false);
        ChuDeGiaoDien.styleCheckBox(autoProtectCheck);
        autoProtectCheck.setSelected(anomalyEngine.isAutoProtectViewOnly());
        autoProtectCheck.addActionListener(e -> anomalyEngine.setAutoProtectViewOnly(autoProtectCheck.isSelected()));
        toolbar.add(autoProtectCheck, BorderLayout.WEST);

        JPanel rightTools = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        rightTools.setOpaque(false);
        ChuDeGiaoDien.styleComboBox(severityFilterCombo, ChuDeGiaoDien.FONT_BODY);
        severityFilterCombo.setPreferredSize(new Dimension(150, 36));
        severityFilterCombo.addActionListener(e -> rebuildAlertTable());
        rightTools.add(severityFilterCombo);
        ModernButton resolveBtn = new ModernButton("Đánh dấu đã xử lý", null, ButtonVariant.PRIMARY);
        resolveBtn.addActionListener(e -> resolveSelectedAlert());
        rightTools.add(resolveBtn);
        ModernButton refreshBtn = new ModernButton("Làm mới", BieuTuongVector.of(BieuTuongVector.Kind.REFRESH), ButtonVariant.SECONDARY);
        refreshBtn.addActionListener(e -> refreshFromSqlAsync());
        rightTools.add(refreshBtn);
        toolbar.add(rightTools, BorderLayout.EAST);
        card.add(toolbar, BorderLayout.NORTH);

        ChuDeGiaoDien.styleTable(alertTable, 0, 2, 4);
        alertTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        alertTable.getColumnModel().getColumn(0).setPreferredWidth(88);
        alertTable.getColumnModel().getColumn(0).setMinWidth(86);
        alertTable.getColumnModel().getColumn(0).setMaxWidth(98);
        alertTable.getColumnModel().getColumn(1).setPreferredWidth(116);
        alertTable.getColumnModel().getColumn(1).setMinWidth(110);
        alertTable.getColumnModel().getColumn(1).setMaxWidth(128);
        alertTable.getColumnModel().getColumn(2).setPreferredWidth(70);
        alertTable.getColumnModel().getColumn(2).setMinWidth(68);
        alertTable.getColumnModel().getColumn(2).setMaxWidth(78);
        alertTable.getColumnModel().getColumn(3).setPreferredWidth(172);
        alertTable.getColumnModel().getColumn(3).setMinWidth(155);
        alertTable.getColumnModel().getColumn(4).setPreferredWidth(120);
        alertTable.getColumnModel().getColumn(5).setPreferredWidth(310);
        alertTable.getColumnModel().getColumn(6).setPreferredWidth(98);
        alertTable.getColumnModel().getColumn(6).setMinWidth(94);
        alertTable.getColumnModel().getColumn(6).setMaxWidth(112);

        alertTable.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(
                    JTable tbl, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                JLabel lbl = (JLabel) super.getTableCellRendererComponent(tbl, value, isSelected, hasFocus, row, column);
                lbl.setOpaque(true);
                lbl.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));
                lbl.setBackground(isSelected ? ChuDeGiaoDien.ACCENT_SURFACE : Color.WHITE);
                boolean mono = (column == 0 || column == 2 || column == 4);
                lbl.setFont(mono ? ChuDeGiaoDien.FONT_MONO : ChuDeGiaoDien.FONT_BODY);
                if (column == 1 && !isSelected) {
                    String s = String.valueOf(value);
                    if (s.contains("Nghiêm trọng")) {
                        lbl.setForeground(new Color(185, 28, 28));
                        lbl.setFont(ChuDeGiaoDien.FONT_BODY_MEDIUM);
                    } else if (s.contains("Cao")) {
                        lbl.setForeground(new Color(194, 65, 12));
                        lbl.setFont(ChuDeGiaoDien.FONT_BODY_MEDIUM);
                    } else if (s.contains("Trung bình")) {
                        lbl.setForeground(new Color(146, 64, 14));
                    } else {
                        lbl.setForeground(ChuDeGiaoDien.TEXT_SECONDARY);
                    }
                } else {
                    lbl.setForeground(isSelected ? ChuDeGiaoDien.ACCENT_TEXT : ChuDeGiaoDien.TEXT_PRIMARY);
                }
                if (column == 3 || column == 5) {
                    lbl.setToolTipText(value == null ? null : String.valueOf(value));
                } else {
                    lbl.setToolTipText(null);
                }
                return lbl;
            }
        });

        JScrollPane sp = new JScrollPane(alertTable);
        sp.getViewport().setBackground(Color.WHITE);
        sp.setBorder(BorderFactory.createLineBorder(ChuDeGiaoDien.BORDER_SUBTLE));
        card.add(sp, BorderLayout.CENTER);
        root.add(card, BorderLayout.CENTER);
        return root;
    }

    private JPanel buildCaptionSummaryView() {
        JPanel root = new JPanel(new BorderLayout(0, 14));
        root.setOpaque(false);

        // Top Split: Transcript (Left) | Summary (Right)
        SurfaceCard leftCard = new SurfaceCard(new BorderLayout(0, 8), 14, 14);
        JPanel leftHead = new JPanel(new BorderLayout(6, 0));
        leftHead.setOpaque(false);
        JLabel lTitle = new JLabel("Nội dung phiên & Ghi lời nói");
        lTitle.setFont(ChuDeGiaoDien.FONT_SECTION);
        lTitle.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        leftHead.add(lTitle, BorderLayout.WEST);

        JPanel leftBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));
        leftBtns.setOpaque(false);
        micDictateBtn.setBorder(BorderFactory.createEmptyBorder(5, 9, 5, 9));
        micDictateBtn.setToolTipText("Mở bộ nghe Micro nhận dạng giọng nói tiếng Việt trực tiếp thành chữ");
        micDictateBtn.addActionListener(e -> toggleSpeechBridge());
        leftBtns.add(micDictateBtn);

        backToLiveBtn.setBorder(BorderFactory.createEmptyBorder(5, 9, 5, 9));
        backToLiveBtn.setVisible(false);
        backToLiveBtn.addActionListener(e -> returnToLiveTranscriptView());
        leftBtns.add(backToLiveBtn);

        ModernButton clearTranscriptBtn = new ModernButton("Xóa", null, ButtonVariant.SECONDARY);
        clearTranscriptBtn.setToolTipText("Xóa nội dung phiên tạm thời để bắt đầu biên bản mới");
        clearTranscriptBtn.setBorder(BorderFactory.createEmptyBorder(5, 9, 5, 9));
        clearTranscriptBtn.addActionListener(e -> {
            summaryJobGen.incrementAndGet();
            viewingHistory = false;
            summaryHistoryTable.clearSelection();
            backToLiveBtn.setVisible(false);
            captionEngine.clearTranscript();
            transcriptArea.setText("");
            summaryArea.setText(SUMMARY_PLACEHOLDER);
            lastGeneratedSummary = null;
            lastSummarizedTranscript = "";
            updateDefaultSummaryEngineBadge();
        });
        leftBtns.add(clearTranscriptBtn);
        leftHead.add(leftBtns, BorderLayout.EAST);
        leftCard.add(leftHead, BorderLayout.NORTH);

        transcriptArea.setEditable(false);
        transcriptArea.setLineWrap(true);
        transcriptArea.setWrapStyleWord(true);
        transcriptArea.setFont(ChuDeGiaoDien.FONT_BODY);
        transcriptArea.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        transcriptArea.setBackground(ChuDeGiaoDien.BG_ELEVATED);
        transcriptArea.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        JScrollPane tSp = new JScrollPane(transcriptArea);
        tSp.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        tSp.setBorder(BorderFactory.createLineBorder(ChuDeGiaoDien.BORDER_SUBTLE));
        leftCard.add(tSp, BorderLayout.CENTER);

        JPanel leftBottom = new JPanel(new BorderLayout(0, 6));
        leftBottom.setOpaque(false);
        liveSpeechPreviewLabel.setFont(ChuDeGiaoDien.FONT_SMALL);
        liveSpeechPreviewLabel.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        leftBottom.add(liveSpeechPreviewLabel, BorderLayout.NORTH);

        JPanel addRow = new JPanel(new BorderLayout(8, 0));
        addRow.setOpaque(false);
        manualNoteField.addActionListener(e -> addManualTranscriptNote());
        addRow.add(manualNoteField, BorderLayout.CENTER);
        ModernButton addNoteBtn = new ModernButton("Thêm", BieuTuongVector.of(BieuTuongVector.Kind.PLUS), ButtonVariant.SECONDARY);
        addNoteBtn.addActionListener(e -> addManualTranscriptNote());
        addRow.add(addNoteBtn, BorderLayout.EAST);
        leftBottom.add(addRow, BorderLayout.SOUTH);
        leftCard.add(leftBottom, BorderLayout.SOUTH);

        SurfaceCard rightCard = new SurfaceCard(new BorderLayout(0, 10), 14, 14);
        JPanel rHead = new JPanel(new BorderLayout(8, 0));
        rHead.setOpaque(false);
        JLabel rTitle = new JLabel("Biên bản tóm tắt AI");
        rTitle.setFont(ChuDeGiaoDien.FONT_SECTION);
        rTitle.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        rHead.add(rTitle, BorderLayout.CENTER);
        rHead.add(summaryEngineBadge, BorderLayout.EAST);
        rightCard.add(rHead, BorderLayout.NORTH);

        summaryArea.setEditable(false);
        summaryArea.setLineWrap(true);
        summaryArea.setWrapStyleWord(true);
        summaryArea.setFont(ChuDeGiaoDien.FONT_BODY);
        summaryArea.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        summaryArea.setBackground(Color.WHITE);
        summaryArea.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        summaryArea.setText(SUMMARY_PLACEHOLDER);
        JScrollPane sSp = new JScrollPane(summaryArea);
        sSp.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        sSp.setBorder(BorderFactory.createLineBorder(ChuDeGiaoDien.BORDER_SUBTLE));
        rightCard.add(sSp, BorderLayout.CENTER);

        JPanel rActions = new JPanel(new GridLayout(1, 3, 8, 0));
        rActions.setOpaque(false);
        summarizeBtn.setBorder(BorderFactory.createEmptyBorder(7, 10, 7, 10));
        summarizeBtn.setToolTipText("Tổng hợp toàn bộ lời nói, tin nhắn và thao tác trong phiên, sau đó tự động lưu vào lịch sử");
        copyBtn.setBorder(BorderFactory.createEmptyBorder(7, 10, 7, 10));
        exportBtn.setBorder(BorderFactory.createEmptyBorder(7, 10, 7, 10));
        summarizeBtn.addActionListener(e -> runSummarizeAndAutoSaveAsync());
        copyBtn.addActionListener(e -> copySummary());
        exportBtn.addActionListener(e -> exportSummaryTxt());
        rActions.add(summarizeBtn);
        rActions.add(copyBtn);
        rActions.add(exportBtn);
        rightCard.add(rActions, BorderLayout.SOUTH);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftCard, rightCard);
        split.setOpaque(false);
        split.setBorder(BorderFactory.createEmptyBorder());
        split.setResizeWeight(0.47);
        split.setDividerSize(10);
        split.setPreferredSize(new Dimension(0, 340));
        root.add(split, BorderLayout.CENTER);

        // Bottom saved summaries history card
        SurfaceCard histCard = new SurfaceCard(new BorderLayout(0, 8), 14, 12);
        histCard.setPreferredSize(new Dimension(0, 170));
        JLabel hLbl = new JLabel("Lịch sử biên bản phiên đã lưu (tự động lưu sau mỗi lần tóm tắt)");
        hLbl.setFont(ChuDeGiaoDien.FONT_BODY_MEDIUM);
        hLbl.setForeground(ChuDeGiaoDien.TEXT_PRIMARY);
        histCard.add(hLbl, BorderLayout.NORTH);

        ChuDeGiaoDien.styleTable(summaryHistoryTable, 0);
        summaryHistoryTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        summaryHistoryTable.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(
                    JTable tbl, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                JLabel lbl = (JLabel) super.getTableCellRendererComponent(tbl, value, isSelected, hasFocus, row, column);
                lbl.setOpaque(true);
                lbl.setFont(column == 0 ? ChuDeGiaoDien.FONT_MONO : ChuDeGiaoDien.FONT_BODY);
                lbl.setBackground(isSelected ? ChuDeGiaoDien.ACCENT_SURFACE : Color.WHITE);
                lbl.setForeground(isSelected ? ChuDeGiaoDien.ACCENT_TEXT : ChuDeGiaoDien.TEXT_PRIMARY);
                lbl.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));
                if (column == 3) {
                    lbl.setToolTipText(value == null ? null : String.valueOf(value));
                } else {
                    lbl.setToolTipText(null);
                }
                return lbl;
            }
        });
        summaryHistoryTable.getColumnModel().getColumn(0).setPreferredWidth(155);
        summaryHistoryTable.getColumnModel().getColumn(0).setMaxWidth(175);
        summaryHistoryTable.getColumnModel().getColumn(1).setPreferredWidth(160);
        summaryHistoryTable.getColumnModel().getColumn(2).setPreferredWidth(140);
        summaryHistoryTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                int idx = summaryHistoryTable.getSelectedRow();
                if (idx >= 0 && idx < savedSummaries.size()) {
                    SessionSummaryRow row = savedSummaries.get(idx);
                    this.viewingHistory = true;
                    backToLiveBtn.setVisible(true);
                    transcriptArea.setText(row.transcript());
                    transcriptArea.setCaretPosition(0);
                    summaryArea.setText(row.summary());
                    summaryArea.setCaretPosition(0);
                    summaryEngineBadge.updateStatus("Đã lưu • " + friendlyEngineLabel(row.engineSource()), ChuDeGiaoDien.ACCENT);
                }
            }
        });
        JScrollPane hSp = new JScrollPane(summaryHistoryTable);
        hSp.getViewport().setBackground(Color.WHITE);
        hSp.setBorder(BorderFactory.createLineBorder(ChuDeGiaoDien.BORDER_SUBTLE));
        histCard.add(hSp, BorderLayout.CENTER);
        root.add(histCard, BorderLayout.SOUTH);

        return root;
    }

    private void wireEngineListeners() {
        anomalyEngine.setOnAlertCreated(alert -> SwingUtilities.invokeLater(this::refreshAllFromMemory));
        captionEngine.setOnTranscriptAdded(line -> SwingUtilities.invokeLater(() -> {
            if (viewingHistory) {
                return;
            }
            if (!transcriptArea.getText().isEmpty()) {
                transcriptArea.append("\n");
            }
            transcriptArea.append(line.formatted());
            transcriptArea.setCaretPosition(transcriptArea.getDocument().getLength());
        }));
    }

    private void returnToLiveTranscriptView() {
        this.viewingHistory = false;
        summaryHistoryTable.clearSelection();
        backToLiveBtn.setVisible(false);
        transcriptArea.setText(captionEngine.formatFullTranscript());
        transcriptArea.setCaretPosition(transcriptArea.getDocument().getLength());
        if (lastGeneratedSummary != null) {
            summaryArea.setText(lastGeneratedSummary.summaryText());
            summaryEngineBadge.updateStatus(friendlyEngineLabel(lastGeneratedSummary.engineSource()), ChuDeGiaoDien.ACCENT);
        } else {
            summaryArea.setText(SUMMARY_PLACEHOLDER);
            updateDefaultSummaryEngineBadge();
        }
    }

    private void updateDefaultSummaryEngineBadge() {
        String status = (!captionEngine.getOllamaEndpointUrl().isEmpty() ? "Ollama cục bộ" : "Tóm tắt thông minh")
                + (!captionEngine.getWhisperEndpointUrl().isEmpty() ? " + Whisper" : "");
        summaryEngineBadge.updateStatus(status, ChuDeGiaoDien.ACCENT);
    }

    private static String friendlyEngineLabel(String raw) {
        if (raw == null || raw.isBlank()) {
            return "Tóm tắt thông minh";
        }
        if (raw.contains("Ollama")) {
            return "Ollama cục bộ";
        }
        if (raw.contains("CucBo") || raw.contains("TomTat")) {
            return "Tóm tắt thông minh";
        }
        return raw;
    }

    private void toggleSpeechBridge() {
        if (speechBridge.isRunning()) {
            speechBridge.stop();
            micDictateBtn.setText("Ghi giọng nói");
            micDictateBtn.setVariant(ButtonVariant.ACCENT);
            liveSpeechPreviewLabel.setForeground(ChuDeGiaoDien.TEXT_MUTED);
            liveSpeechPreviewLabel.setText("Đã dừng ghi giọng nói — Bấm \"Tóm tắt phiên\" để tổng hợp biên bản");
            return;
        }
        if (viewingHistory) {
            returnToLiveTranscriptView();
        }
        try {
            speechBridge.startAndOpenBrowser(
                    (speaker, sentence) -> captionEngine.appendLine(speaker, "Giọng nói", sentence),
                    interim -> SwingUtilities.invokeLater(() -> {
                        if (!speechBridge.isRunning()) {
                            return;
                        }
                        if (interim == null || interim.isBlank()) {
                            liveSpeechPreviewLabel.setForeground(ChuDeGiaoDien.STATUS_LIVE);
                            liveSpeechPreviewLabel.setText("Đang lắng nghe Micro (Tiếng Việt)...");
                        } else {
                            String shown = interim.length() > 75 ? ("..." + interim.substring(interim.length() - 75)) : interim;
                            liveSpeechPreviewLabel.setForeground(ChuDeGiaoDien.ACCENT_TEXT);
                            liveSpeechPreviewLabel.setText("Đang nghe: " + shown);
                        }
                    }),
                    () -> SwingUtilities.invokeLater(() -> {
                        micDictateBtn.setText("Ghi giọng nói");
                        micDictateBtn.setVariant(ButtonVariant.ACCENT);
                        liveSpeechPreviewLabel.setForeground(ChuDeGiaoDien.TEXT_MUTED);
                        liveSpeechPreviewLabel.setText("Đã đóng cửa sổ ghi giọng nói");
                    })
            );
            micDictateBtn.setText("Dừng ghi âm");
            micDictateBtn.setVariant(ButtonVariant.DANGER);
            liveSpeechPreviewLabel.setForeground(ChuDeGiaoDien.STATUS_LIVE);
            liveSpeechPreviewLabel.setText("Đang bật Micro (Tiếng Việt) — hãy nói bình thường vào Micro...");
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this,
                    "Không thể mở bộ nhận dạng giọng nói trên trình duyệt: " + ex.getMessage(),
                    "Không bật được Micro", JOptionPane.WARNING_MESSAGE);
        }
    }

    private void refreshSummariesFromSqlAsync() {
        uiWorker.execute(() -> {
            if (dbManager == null || !dbManager.isOnline()) {
                return;
            }
            List<SessionSummaryRow> sumRows = dbManager.querySessionSummaries(50);
            SwingUtilities.invokeLater(() -> {
                savedSummaries.clear();
                savedSummaries.addAll(sumRows);
                rebuildSummaryHistoryTable();
            });
        });
    }

    public void refreshFromSqlAsync() {
        uiWorker.execute(() -> {
            if (dbManager == null || !dbManager.isOnline()) {
                SwingUtilities.invokeLater(this::refreshAllFromMemory);
                return;
            }
            List<AnomalyAlertRow> alertRows = dbManager.queryAnomalyAlerts(100);
            List<SessionSummaryRow> sumRows = dbManager.querySessionSummaries(50);
            anomalyEngine.replaceWithDbAlerts(alertRows);
            SwingUtilities.invokeLater(() -> {
                savedSummaries.clear();
                savedSummaries.addAll(sumRows);
                rebuildSummaryHistoryTable();
                refreshAllFromMemory();
            });
        });
    }

    public void refreshTelemetryKpi() {
        int samples = anomalyEngine.getTelemetrySampleCount();
        if (samples > 0) {
            kpiSamplesLabel.setText(String.format(Locale.ROOT, "%d mẫu • TB %.0f ms", samples, anomalyEngine.getBaselineRttMs()));
        } else {
            kpiSamplesLabel.setText("Đang chờ phiên hoạt động");
        }
        updateRiskIndicators();
    }

    private void refreshAllFromMemory() {
        updateRiskIndicators();
        refreshTelemetryKpi();
        rebuildAlertTable();
    }

    private void updateRiskIndicators() {
        int score = anomalyEngine.getCurrentRiskScore();
        int unresolved = anomalyEngine.countUnresolved();
        kpiRiskLabel.setText(score + " / 100");
        kpiUnresolvedLabel.setText(unresolved + " cảnh báo");

        String level;
        Color dot;
        if (score >= 85) {
            level = "Nghiêm trọng";
            dot = ChuDeGiaoDien.STATUS_DANGER;
        } else if (score >= 60) {
            level = "Cao";
            dot = new Color(234, 88, 12);
        } else if (score >= 30) {
            level = "Trung bình";
            dot = ChuDeGiaoDien.STATUS_STANDBY;
        } else {
            level = "An toàn";
            dot = ChuDeGiaoDien.STATUS_LIVE;
        }
        kpiRiskLabel.setForeground(dot);
        riskStatusBadge.updateStatus("Rủi ro: " + score + "/100 • " + level, dot);
    }

    private void rebuildAlertTable() {
        String filter = severityFilterCombo.getSelectedItem() == null
                ? "Tất cả mức độ" : severityFilterCombo.getSelectedItem().toString();
        displayedAlerts.clear();
        alertTableModel.setRowCount(0);
        for (AnomalyAlert a : anomalyEngine.snapshotAlerts()) {
            if (!"Tất cả mức độ".equals(filter) && !a.severity().getDisplayName().equals(filter)) {
                continue;
            }
            displayedAlerts.add(a);
            alertTableModel.addRow(new Object[]{
                    a.time(),
                    a.severity().getDisplayName(),
                    a.riskScore(),
                    a.alertType(),
                    a.source(),
                    a.description(),
                    a.resolved() ? "Đã xử lý" : "Chưa xử lý"
            });
        }
    }

    private void rebuildSummaryHistoryTable() {
        summaryHistoryModel.setRowCount(0);
        for (SessionSummaryRow r : savedSummaries) {
            String preview = r.summary().replace('\n', ' ');
            if (preview.length() > 90) {
                preview = preview.substring(0, 90) + "...";
            }
            summaryHistoryModel.addRow(new Object[]{r.createdAt(), r.peerName(), r.engineSource(), preview});
        }
    }

    private void resolveSelectedAlert() {
        int row = alertTable.getSelectedRow();
        if (row < 0 || row >= displayedAlerts.size()) {
            JOptionPane.showMessageDialog(this, "Vui lòng chọn một cảnh báo cần đánh dấu đã xử lý.", "Chưa chọn dòng", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        AnomalyAlert chosen = displayedAlerts.get(row);
        anomalyEngine.markResolved(chosen);
        refreshAllFromMemory();
    }

    private void scanSqlHistoryAsync() {
        if (!scanSqlBtn.isEnabled()) {
            return;
        }
        if (dbManager == null || !dbManager.isOnline()) {
            JOptionPane.showMessageDialog(this, "Chưa kết nối máy chủ dữ liệu để quét nhật ký lịch sử.", "Ngoại tuyến", JOptionPane.WARNING_MESSAGE);
            return;
        }
        scanSqlBtn.setEnabled(false);
        scanSqlBtn.setText("Đang quét...");
        uiWorker.execute(() -> {
            try {
                List<String> lines = dbManager.queryAuditEventsForScan(200);
                int added = anomalyEngine.scanHistoricalAuditLines(lines);
                SwingUtilities.invokeLater(() -> {
                    scanSqlBtn.setEnabled(true);
                    scanSqlBtn.setText("Quét nhật ký bảo mật");
                    refreshAllFromMemory();
                    JOptionPane.showMessageDialog(this,
                            "Đã quét " + lines.size() + " dòng nhật ký bảo mật gần nhất.\nPhát hiện " + added + " cảnh báo đáng chú ý.",
                            "Hoàn tất quét nhật ký", JOptionPane.INFORMATION_MESSAGE);
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    scanSqlBtn.setEnabled(true);
                    scanSqlBtn.setText("Quét nhật ký bảo mật");
                });
            }
        });
    }

    private void addManualTranscriptNote() {
        String txt = manualNoteField.getText().trim();
        if (txt.isEmpty()) {
            return;
        }
        manualNoteField.setText("");
        if (viewingHistory) {
            returnToLiveTranscriptView();
        }
        captionEngine.appendLine("Ghi chú", "Ghi chú hỗ trợ", txt);
    }

    private void runSummarizeAndAutoSaveAsync() {
        if (!summarizeBtn.isEnabled()) {
            return;
        }
        if (viewingHistory) {
            returnToLiveTranscriptView();
        }
        String peer = activePeerNameSupplier != null ? activePeerNameSupplier.get() : "Phiên hỗ trợ";
        final String transcriptSnap = captionEngine.formatFullTranscript();
        final boolean hasAnyContent = !captionEngine.snapshotTranscript().isEmpty();
        final long gen = summaryJobGen.incrementAndGet();
        summarizeBtn.setEnabled(false);
        summarizeBtn.setText("Đang tóm tắt...");
        summaryArea.setText("Đang phân tích và tóm tắt toàn bộ nội dung phiên...");
        uiWorker.execute(() -> {
            SummaryResult res = captionEngine.generateSummary(peer);
            long savedId = -1L;
            if (hasAnyContent && dbManager != null && dbManager.isOnline()) {
                savedId = captionEngine.saveSummaryToDb(peer, res, transcriptSnap);
            }
            final long finalSavedId = savedId;
            SwingUtilities.invokeLater(() -> {
                summarizeBtn.setEnabled(true);
                summarizeBtn.setText("Tóm tắt phiên");
                if (summaryJobGen.get() != gen) {
                    return;
                }
                this.lastGeneratedSummary = res;
                this.lastSummarizedTranscript = transcriptSnap;
                if (!viewingHistory) {
                    summaryArea.setText(res.summaryText());
                    summaryArea.setCaretPosition(0);
                    String statusTag = finalSavedId > 0
                            ? "Đã tự động lưu • " + friendlyEngineLabel(res.engineSource())
                            : friendlyEngineLabel(res.engineSource());
                    summaryEngineBadge.updateStatus(statusTag, finalSavedId > 0 ? ChuDeGiaoDien.STATUS_LIVE : ChuDeGiaoDien.ACCENT);
                }
                if (finalSavedId > 0) {
                    refreshSummariesFromSqlAsync();
                } else if (hasAnyContent) {
                    String nowStr = java.time.LocalDateTime.now()
                            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
                    savedSummaries.add(0, new SessionSummaryRow(
                            -System.currentTimeMillis(), null, peer, transcriptSnap, res.summaryText(),
                            res.recommendations(), friendlyEngineLabel(res.engineSource()), nowStr));
                    rebuildSummaryHistoryTable();
                }
            });
        });
    }

    private void copySummary() {
        if (!viewingHistory && lastGeneratedSummary == null) {
            JOptionPane.showMessageDialog(this, "Chưa có nội dung tóm tắt để sao chép. Hãy nhấn \"Tóm tắt phiên\" trước.", "Chưa có bản tóm tắt", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String text = summaryArea.getText().trim();
        if (text.isEmpty()) {
            return;
        }
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
        copyBtn.setText("Đã chép");
        if (copyFeedbackTimer != null) {
            copyFeedbackTimer.stop();
        }
        copyFeedbackTimer = new Timer(1500, e -> copyBtn.setText("Sao chép"));
        copyFeedbackTimer.setRepeats(false);
        copyFeedbackTimer.start();
    }

    private void exportSummaryTxt() {
        if (!viewingHistory && lastGeneratedSummary == null) {
            JOptionPane.showMessageDialog(this, "Chưa có nội dung tóm tắt để xuất tệp. Hãy nhấn \"Tóm tắt phiên\" trước.", "Chưa có bản tóm tắt", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String text = summaryArea.getText().trim();
        if (text.isEmpty()) {
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new File("TomTat_PhienHoTro.txt"));
        if (chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
            try {
                Path out = chooser.getSelectedFile().toPath();
                String content = text + "\n\n--- NỘI DUNG LỜI NÓI / HỘI THOẠI PHIÊN ---\n" + transcriptArea.getText();
                Files.writeString(out, content, StandardCharsets.UTF_8);
                JOptionPane.showMessageDialog(this, "Đã xuất tệp tại:\n" + out, "Thành công", JOptionPane.INFORMATION_MESSAGE);
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, "Không thể lưu tệp: " + ex.getMessage(), "Lỗi", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    private void showLocalAiConfigDialog() {
        ModernTextField whisperField = new ModernTextField(
                captionEngine.getWhisperEndpointUrl(), "http://127.0.0.1:8178/inference (để trống nếu tắt)", 28, ChuDeGiaoDien.FONT_MONO);
        ModernTextField ollamaField = new ModernTextField(
                captionEngine.getOllamaEndpointUrl(), "http://127.0.0.1:11434 (để trống để dùng trích xuất offline)", 28, ChuDeGiaoDien.FONT_MONO);
        ModernTextField modelField = new ModernTextField(
                captionEngine.getOllamaModel(), "qwen2.5:3b", 20, ChuDeGiaoDien.FONT_MONO);

        JPanel form = new JPanel(new GridLayout(0, 1, 0, 5));
        form.add(new JLabel("<html><body style='width:380px'><b>Tùy chọn kết nối AI cục bộ (mặc định chỉ cho phép 127.0.0.1 / localhost hoặc https:// để chống SSRF và giữ vững E2EE):</b></body></html>"));
        form.add(new JLabel("Máy chủ Whisper STT cục bộ (tuỳ chọn):"));
        form.add(whisperField);
        form.add(new JLabel("Máy chủ Ollama cục bộ (tuỳ chọn):"));
        form.add(ollamaField);
        form.add(new JLabel("Tên mô hình Ollama:"));
        form.add(modelField);

        int opt = JOptionPane.showConfirmDialog(
                this, form, "Cấu hình AI cục bộ (Whisper / Ollama)", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (opt != JOptionPane.OK_OPTION) {
            return;
        }
        try {
            captionEngine.configureLocalEndpoints(whisperField.getText(), ollamaField.getText(), modelField.getText());
            if (!viewingHistory) {
                updateDefaultSummaryEngineBadge();
            }
        } catch (IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "Địa chỉ không hợp lệ", JOptionPane.WARNING_MESSAGE);
        }
    }

    public void applyPreviewDataForScreenshot() {
        anomalyEngine.replaceWithDbAlerts(List.of(
                new AnomalyAlertRow(1L, null, "DO_MA_PIN", "NGHIEM_TRONG", 95, "192.168.1.45",
                        "Phát hiện dấu hiệu dò mã PIN (5 lần sai liên tiếp).", "Đã tạm khóa IP 2 phút", false, "2026-12-25 19:50:12"),
                new AnomalyAlertRow(2L, null, "BIEN_DONG_MANG_RTT", "TRUNG_BINH", 48, "DESKTOP-KHACH",
                        "Độ trễ RTT tăng đột biến: 245 ms (nền TB: 32 ms, Z=3.8).", "Khuyến nghị kiểm tra đường truyền mạng", false, "2026-12-25 19:48:05"),
                new AnomalyAlertRow(3L, null, "TRUYEN_TEP_LON", "TRUNG_BINH", 55, "192.168.1.24",
                        "Phát hiện truyền tệp dung lượng lớn: Backup_DB.zip (84 MB).", "Đã ghi nhận SHA-256", true, "2026-12-25 19:35:40")
        ));
        captionEngine.clearTranscript();
        captionEngine.appendLine("Đối tác", "Chat", "Máy mình bị lỗi không kết nối được SQL Server cổng 1433");
        captionEngine.appendLine("Bạn", "Chat", "Mình đã kiểm tra dịch vụ SQLEXPRESS và mở cổng tường lửa 1433");
        captionEngine.appendLine("Hệ thống", "Sự kiện", "Đã gửi tệp HuongDan_CauHinh.pdf (SHA-256 đã xác thực)");
        transcriptArea.setText(captionEngine.formatFullTranscript());
        SummaryResult demo = captionEngine.summarizeExtractive(captionEngine.snapshotTranscript(), "DESKTOP-KHACH");
        this.lastGeneratedSummary = demo;
        summaryArea.setText(demo.summaryText());
        refreshAllFromMemory();
    }

    public void shutdown() {
        speechBridge.stop();
        uiWorker.shutdownNow();
    }

    private static SurfaceCard createMiniKpi(
            BieuTuongVector.Kind icon, Color bg, Color border, Color iconColor, String label, JLabel value) {
        SurfaceCard mini = new SurfaceCard(new BorderLayout(12, 0), 14, 12);
        mini.add(new IconBadge(icon, bg, border, iconColor), BorderLayout.WEST);
        JPanel col = new JPanel(new GridLayout(2, 1, 0, 2));
        col.setOpaque(false);
        JLabel cap = new JLabel(label);
        cap.setFont(ChuDeGiaoDien.FONT_SMALL);
        cap.setForeground(ChuDeGiaoDien.TEXT_MUTED);
        col.add(cap);
        col.add(value);
        mini.add(col, BorderLayout.CENTER);
        return mini;
    }
}
