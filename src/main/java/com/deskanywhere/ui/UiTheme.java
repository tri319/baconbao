package com.deskanywhere.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.LayoutManager;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.UIManager;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.basic.BasicComboBoxUI;
import javax.swing.plaf.basic.BasicComboPopup;
import javax.swing.plaf.basic.ComboPopup;
import javax.swing.table.DefaultTableCellRenderer;

/**
 * Clean, approachable, high-contrast Slate-Light design system for DeskAnywhere.
 * Optimized for effortless everyday usability, clear visual grouping, large readable typography,
 * and crisp visibility on both laptop screens and classroom projectors.
 */
public final class UiTheme {

    // Friendly, calm Slate-Light neutral ramp
    public static final Color BG_APP = new Color(243, 245, 249);       // #F3F5F9 soft slate backdrop
    public static final Color BG_SIDEBAR = new Color(255, 255, 255);   // #FFFFFF clean white sidebar
    public static final Color BG_CARD = new Color(255, 255, 255);      // #FFFFFF pure white cards
    public static final Color BG_ELEVATED = new Color(241, 245, 249);  // #F1F5F9 secondary button/pill fill
    public static final Color BG_INPUT = new Color(248, 250, 252);     // #F8FAFC clear recessed input box
    public static final Color BG_HOVER = new Color(226, 232, 240);     // #E2E8F0 hover step

    // Borders
    public static final Color BORDER_HAIRLINE = new Color(203, 213, 225); // #CBD5E1 crisp input/control border
    public static final Color BORDER_SUBTLE = new Color(226, 232, 240);   // #E2E8F0 quiet card/table border

    // Three high-contrast text roles (WCAG AA/AAA)
    public static final Color TEXT_PRIMARY = new Color(15, 23, 42);    // #0F172A deep slate ink
    public static final Color TEXT_SECONDARY = new Color(71, 85, 105); // #475569 readable slate
    public static final Color TEXT_MUTED = new Color(100, 116, 139);   // #64748B calm caption slate
    public static final Color TEXT_ON_LIGHT = new Color(15, 23, 42);

    // Primary Accent (Royal Blue) & Semantic Status Colors
    public static final Color ACCENT = new Color(37, 99, 235);         // #2563EB royal blue
    public static final Color ACCENT_HOVER = new Color(29, 78, 216);   // #1D4ED8
    public static final Color ACCENT_SOFT = new Color(37, 99, 235, 24);
    public static final Color ACCENT_SURFACE = new Color(239, 246, 255); // #EFF6FF active nav pill

    public static final Color STATUS_LIVE = new Color(22, 163, 74);    // #16A34A emerald green
    public static final Color STATUS_STANDBY = new Color(217, 119, 6); // #D97706 warm amber
    public static final Color STATUS_DANGER = new Color(220, 38, 38);  // #DC2626 clear red
    public static final Color DANGER_SURFACE = new Color(254, 242, 242); // #FEF2F2 soft red button bg

    // Readable, user-friendly typography
    public static final Font FONT_TITLE = new Font("Segoe UI", Font.BOLD, 21);
    public static final Font FONT_SECTION = new Font("Segoe UI", Font.BOLD, 16);
    public static final Font FONT_BODY = new Font("Segoe UI", Font.PLAIN, 14);
    public static final Font FONT_BODY_MEDIUM = new Font("Segoe UI", Font.BOLD, 14);
    public static final Font FONT_SMALL = new Font("Segoe UI", Font.PLAIN, 13);
    public static final Font FONT_MONO = new Font("Consolas", Font.PLAIN, 14);
    public static final Font FONT_MONO_MEDIUM = new Font("Consolas", Font.BOLD, 16);
    public static final Font FONT_MONO_DISPLAY = new Font("Consolas", Font.BOLD, 28);

    private UiTheme() {
    }

    public static void installGlobalDefaults() {
        System.setProperty("awt.useSystemAAFontSettings", "lcd");
        System.setProperty("swing.aatext", "true");
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
        }
        UIManager.put("ToolTip.background", new ColorUIResource(TEXT_PRIMARY));
        UIManager.put("ToolTip.foreground", new ColorUIResource(Color.WHITE));
        UIManager.put("ToolTip.font", FONT_SMALL);
        UIManager.put("ScrollPane.background", new ColorUIResource(BG_CARD));
        UIManager.put("ScrollPane.border", BorderFactory.createLineBorder(BORDER_SUBTLE));
    }

    public static void enableAntialiasing(Graphics2D g2) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    }

    /**
     * Clean white rounded surface card with 14px radius and subtle slate border.
     */
    public static class SurfaceCard extends JPanel {
        private final int radius;
        private Color fill = BG_CARD;
        private Color stroke = BORDER_SUBTLE;

        public SurfaceCard(LayoutManager layout) {
            this(layout, 14, 20);
        }

        public SurfaceCard(LayoutManager layout, int radius, int padding) {
            super(layout);
            this.radius = radius;
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(padding, padding, padding, padding));
        }

        public void setSurfaceColors(Color fill, Color stroke) {
            this.fill = fill;
            this.stroke = stroke;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                enableAntialiasing(g2);
                int w = getWidth();
                int h = getHeight();
                g2.setColor(fill);
                g2.fillRoundRect(0, 0, w - 1, h - 1, radius, radius);
                g2.setColor(stroke);
                g2.setStroke(new BasicStroke(1f));
                g2.drawRoundRect(0, 0, w - 1, h - 1, radius, radius);
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    public enum ButtonVariant {
        PRIMARY,   // Royal Blue fill + White text (Main user action)
        ACCENT,    // Royal Blue fill + White text
        SECONDARY, // Soft Slate fill + Dark Slate text + border
        DANGER     // Soft Red fill + Crisp Red text + border
    }

    /**
     * Friendly, easy-to-click 38px-tall rounded button with crisp icon alignment.
     */
    public static class ModernButton extends JButton {
        private ButtonVariant variant;
        private boolean hovered;
        private boolean pressed;

        public ModernButton(String text, Icon icon, ButtonVariant variant) {
            super(text);
            this.variant = variant;
            if (icon != null) {
                setIcon(icon);
                setIconTextGap(8);
            }
            setFont(FONT_BODY_MEDIUM);
            setFocusPainted(false);
            setBorderPainted(false);
            setContentAreaFilled(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(BorderFactory.createEmptyBorder(8, 14, 8, 14));
            applyForeground();

            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hovered = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hovered = false;
                    pressed = false;
                    repaint();
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    if (isEnabled()) {
                        pressed = true;
                        repaint();
                    }
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    pressed = false;
                    repaint();
                }
            });
        }

        public void setVariant(ButtonVariant variant) {
            this.variant = variant;
            applyForeground();
            repaint();
        }

        private void applyForeground() {
            if (!isEnabled()) {
                setForeground(TEXT_MUTED);
                return;
            }
            switch (variant) {
                case PRIMARY, ACCENT -> setForeground(Color.WHITE);
                case SECONDARY -> setForeground(TEXT_PRIMARY);
                case DANGER -> setForeground(new Color(185, 28, 28));
            }
        }

        @Override
        public Dimension getPreferredSize() {
            Insets ins = getInsets();
            FontMetrics fm = getFontMetrics(getFont());
            String txt = getText();
            int textW = (txt == null || txt.isEmpty()) ? 0 : fm.stringWidth(txt) + 6;
            Icon ic = getIcon();
            int iconW = (ic == null) ? 0 : ic.getIconWidth() + (textW > 0 ? getIconTextGap() : 0);
            return new Dimension(ins.left + ins.right + iconW + textW, 38);
        }

        @Override
        public void setEnabled(boolean b) {
            super.setEnabled(b);
            applyForeground();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                enableAntialiasing(g2);
                int w = getWidth();
                int h = getHeight();
                int r = 9;

                Color bg;
                Color border = null;

                if (!isEnabled()) {
                    bg = new Color(241, 245, 249);
                    border = BORDER_SUBTLE;
                } else {
                    switch (variant) {
                        case PRIMARY, ACCENT -> bg = pressed ? new Color(30, 64, 175)
                                : (hovered ? ACCENT_HOVER : ACCENT);
                        case DANGER -> {
                            bg = pressed ? new Color(254, 202, 202)
                                    : (hovered ? new Color(254, 226, 226) : DANGER_SURFACE);
                            border = new Color(252, 165, 165);
                        }
                        default -> {
                            bg = pressed ? new Color(203, 213, 225)
                                    : (hovered ? BG_HOVER : BG_ELEVATED);
                            border = BORDER_HAIRLINE;
                        }
                    }
                }

                g2.setColor(bg);
                g2.fillRoundRect(0, 0, w - 1, h - 1, r, r);
                if (border != null) {
                    g2.setColor(border);
                    g2.drawRoundRect(0, 0, w - 1, h - 1, r, r);
                }
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /**
     * Clear 38px-tall input field with visible border and royal-blue focus ring.
     */
    public static class ModernTextField extends JTextField {
        private final String placeholder;
        private boolean focused;

        public ModernTextField(String initialText, String placeholder, int columns, Font font) {
            super(initialText, columns);
            this.placeholder = placeholder;
            setFont(font != null ? font : FONT_MONO);
            setForeground(TEXT_PRIMARY);
            setCaretColor(ACCENT);
            setBackground(Color.WHITE);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
            setPreferredSize(new Dimension(super.getPreferredSize().width, 38));

            addFocusListener(new FocusAdapter() {
                @Override
                public void focusGained(FocusEvent e) {
                    focused = true;
                    repaint();
                }

                @Override
                public void focusLost(FocusEvent e) {
                    focused = false;
                    repaint();
                }
            });
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                enableAntialiasing(g2);
                int w = getWidth();
                int h = getHeight();
                g2.setColor(isEditable() ? Color.WHITE : BG_INPUT);
                g2.fillRoundRect(0, 0, w - 1, h - 1, 9, 9);
                g2.setColor(focused ? ACCENT : BORDER_HAIRLINE);
                g2.setStroke(new BasicStroke(focused ? 1.5f : 1f));
                g2.drawRoundRect(0, 0, w - 1, h - 1, 9, 9);
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);

            if (getText().isEmpty() && placeholder != null && !placeholder.isEmpty()) {
                Graphics2D gp = (Graphics2D) g.create();
                try {
                    enableAntialiasing(gp);
                    gp.setFont(FONT_BODY);
                    gp.setColor(TEXT_MUTED);
                    FontMetrics fm = gp.getFontMetrics();
                    int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
                    gp.drawString(placeholder, 12, y);
                } finally {
                    gp.dispose();
                }
            }
        }
    }

    /**
     * Styles a JComboBox with a crisp white input surface, dark ink text, and clean popup list.
     */
    public static <T> void styleComboBox(JComboBox<T> combo, Font font) {
        Font effectiveFont = (font != null) ? font : FONT_BODY;
        combo.setFont(effectiveFont);
        combo.setForeground(TEXT_PRIMARY);
        combo.setBackground(Color.WHITE);
        combo.setOpaque(false);
        combo.setFocusable(false);
        combo.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        combo.setBorder(BorderFactory.createEmptyBorder(4, 12, 4, 6));

        combo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                JLabel lbl = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                lbl.setFont(effectiveFont);
                lbl.setBorder(BorderFactory.createEmptyBorder(7, 12, 7, 12));
                if (index == -1) {
                    lbl.setOpaque(false);
                    lbl.setForeground(combo.isEnabled() ? TEXT_PRIMARY : TEXT_MUTED);
                } else {
                    lbl.setOpaque(true);
                    lbl.setBackground(isSelected ? ACCENT : Color.WHITE);
                    lbl.setForeground(isSelected ? Color.WHITE : TEXT_PRIMARY);
                }
                return lbl;
            }
        });

        combo.setUI(new BasicComboBoxUI() {
            @Override
            protected JButton createArrowButton() {
                JButton btn = new JButton() {
                    @Override
                    protected void paintComponent(Graphics g) {
                        Graphics2D g2 = (Graphics2D) g.create();
                        try {
                            enableAntialiasing(g2);
                            int cx = getWidth() / 2;
                            int cy = getHeight() / 2;
                            g2.setColor(TEXT_SECONDARY);
                            g2.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                            Path2D chevron = new Path2D.Float();
                            chevron.moveTo(cx - 4f, cy - 2f);
                            chevron.lineTo(cx, cy + 2.5f);
                            chevron.lineTo(cx + 4f, cy - 2f);
                            g2.draw(chevron);
                        } finally {
                            g2.dispose();
                        }
                    }
                };
                btn.setOpaque(false);
                btn.setContentAreaFilled(false);
                btn.setBorderPainted(false);
                btn.setFocusPainted(false);
                btn.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 8));
                return btn;
            }

            @Override
            protected ComboPopup createPopup() {
                BasicComboPopup popup = new BasicComboPopup(comboBox) {
                    @Override
                    protected void configurePopup() {
                        super.configurePopup();
                        setBorder(BorderFactory.createLineBorder(BORDER_HAIRLINE, 1));
                        setBackground(Color.WHITE);
                    }
                };
                popup.getList().setBackground(Color.WHITE);
                popup.getList().setForeground(TEXT_PRIMARY);
                popup.getList().setSelectionBackground(ACCENT);
                popup.getList().setSelectionForeground(Color.WHITE);
                return popup;
            }

            @Override
            public void paint(Graphics g, JComponent c) {
                Graphics2D g2 = (Graphics2D) g.create();
                try {
                    enableAntialiasing(g2);
                    int w = c.getWidth();
                    int h = c.getHeight();
                    g2.setColor(Color.WHITE);
                    g2.fillRoundRect(0, 0, w - 1, h - 1, 9, 9);
                    boolean open = isPopupVisible(comboBox);
                    g2.setColor(open ? ACCENT : BORDER_HAIRLINE);
                    g2.drawRoundRect(0, 0, w - 1, h - 1, 9, 9);
                } finally {
                    g2.dispose();
                }
                hasFocus = comboBox.hasFocus();
                Rectangle r = rectangleForCurrentValue();
                paintCurrentValue(g, r, false);
            }

            @Override
            public void paintCurrentValueBackground(Graphics g, Rectangle bounds, boolean hasFocus) {
            }
        });
    }

    /**
     * Styles a JCheckBox with a friendly 18x18 rounded blue checkmark box and readable text.
     */
    public static void styleCheckBox(JCheckBox cb) {
        cb.setOpaque(false);
        cb.setFont(FONT_BODY);
        cb.setForeground(TEXT_PRIMARY);
        cb.setFocusPainted(false);
        cb.setIconTextGap(9);
        cb.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        cb.setIcon(new CheckBoxIcon(false));
        cb.setSelectedIcon(new CheckBoxIcon(true));
    }

    private static final class CheckBoxIcon implements Icon {
        private final boolean checked;

        CheckBoxIcon(boolean checked) {
            this.checked = checked;
        }

        @Override
        public int getIconWidth() {
            return 18;
        }

        @Override
        public int getIconHeight() {
            return 18;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                enableAntialiasing(g2);
                g2.translate(x, y);
                if (checked) {
                    g2.setColor(ACCENT);
                    g2.fillRoundRect(0, 0, 17, 17, 5, 5);
                    g2.setColor(Color.WHITE);
                    g2.setStroke(new BasicStroke(2.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    Path2D tick = new Path2D.Float();
                    tick.moveTo(4.2f, 9.0f);
                    tick.lineTo(7.4f, 12.2f);
                    tick.lineTo(13.2f, 5.2f);
                    g2.draw(tick);
                } else {
                    g2.setColor(Color.WHITE);
                    g2.fillRoundRect(0, 0, 17, 17, 5, 5);
                    g2.setColor(BORDER_HAIRLINE);
                    g2.drawRoundRect(0, 0, 17, 17, 5, 5);
                }
            } finally {
                g2.dispose();
            }
        }
    }

    /**
     * Styles a JTable with clean spacious rows, soft slate header, and readable typography.
     */
    public static void styleTable(JTable table) {
        table.setRowHeight(38);
        table.setShowVerticalLines(false);
        table.setIntercellSpacing(new Dimension(0, 1));
        table.setBackground(Color.WHITE);
        table.setForeground(TEXT_PRIMARY);
        table.setSelectionBackground(ACCENT_SURFACE);
        table.setSelectionForeground(ACCENT);
        table.setGridColor(BORDER_SUBTLE);
        table.setFont(FONT_BODY);

        table.getTableHeader().setPreferredSize(new Dimension(0, 38));
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setDefaultRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(
                    JTable tbl, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                JLabel lbl = (JLabel) super.getTableCellRendererComponent(tbl, value, isSelected, hasFocus, row, column);
                lbl.setOpaque(true);
                lbl.setBackground(BG_INPUT);
                lbl.setForeground(TEXT_SECONDARY);
                lbl.setFont(FONT_BODY_MEDIUM);
                lbl.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER_SUBTLE),
                        BorderFactory.createEmptyBorder(0, 12, 0, 12)
                ));
                return lbl;
            }
        });

        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(
                    JTable tbl, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                JLabel lbl = (JLabel) super.getTableCellRendererComponent(tbl, value, isSelected, hasFocus, row, column);
                lbl.setOpaque(true);
                lbl.setFont(FONT_BODY);
                lbl.setBackground(isSelected ? ACCENT_SURFACE : Color.WHITE);
                lbl.setForeground(isSelected ? ACCENT : TEXT_PRIMARY);
                lbl.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
                return lbl;
            }
        });
    }

    /**
     * Status pill indicator with live semantic dot and soft tinted pill background.
     */
    public static class StatusBadge extends JPanel {
        private Color dotColor;
        private final JLabel label;

        public StatusBadge(String text, Color dotColor) {
            setOpaque(false);
            this.dotColor = dotColor;
            this.label = new JLabel(text);
            this.label.setFont(FONT_SMALL);
            this.label.setForeground(TEXT_PRIMARY);
            setBorder(BorderFactory.createEmptyBorder(6, 24, 6, 12));
            setLayout(new java.awt.BorderLayout());
            add(label, java.awt.BorderLayout.CENTER);
        }

        public void updateStatus(String text, Color dotColor) {
            this.label.setText(text);
            this.dotColor = dotColor;
            revalidate();
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                enableAntialiasing(g2);
                int w = getWidth();
                int h = getHeight();

                Color pillBg = BG_ELEVATED;
                Color pillBorder = BORDER_SUBTLE;
                if (dotColor.equals(STATUS_LIVE)) {
                    pillBg = new Color(240, 253, 244);
                    pillBorder = new Color(187, 247, 208);
                } else if (dotColor.equals(STATUS_STANDBY)) {
                    pillBg = new Color(255, 251, 235);
                    pillBorder = new Color(253, 230, 138);
                }

                g2.setColor(pillBg);
                g2.fillRoundRect(0, 0, w - 1, h - 1, 10, 10);
                g2.setColor(pillBorder);
                g2.drawRoundRect(0, 0, w - 1, h - 1, 10, 10);

                int dotSize = 8;
                int dy = (h - dotSize) / 2;
                g2.setColor(dotColor);
                g2.fillOval(11, dy, dotSize, dotSize);
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /**
     * Compact keyboard shortcut keycap (e.g., F9, F11).
     */
    public static class KeycapBadge extends JLabel {
        public KeycapBadge(String keyText) {
            super(keyText);
            setFont(new Font("Consolas", Font.BOLD, 12));
            setForeground(TEXT_SECONDARY);
            setBorder(BorderFactory.createEmptyBorder(3, 7, 3, 7));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                enableAntialiasing(g2);
                int w = getWidth();
                int h = getHeight();
                g2.setColor(BG_ELEVATED);
                g2.fillRoundRect(0, 0, w - 1, h - 1, 6, 6);
                g2.setColor(BORDER_HAIRLINE);
                g2.drawRoundRect(0, 0, w - 1, h - 1, 6, 6);
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }
}
