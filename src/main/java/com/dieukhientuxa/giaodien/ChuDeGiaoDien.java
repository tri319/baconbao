package com.dieukhientuxa.giaodien;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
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
import java.awt.font.FontRenderContext;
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
import javax.swing.JPasswordField;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.UIManager;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.basic.BasicComboBoxUI;
import javax.swing.plaf.basic.BasicComboPopup;
import javax.swing.plaf.basic.BasicLabelUI;
import javax.swing.plaf.basic.ComboPopup;
import javax.swing.table.DefaultTableCellRenderer;

/**
 * Cohesive Modern Desktop Design System for DieuKhienTuXa (inspired by TeamViewer Remote & RustDesk Pro):
 * - Deep Midnight Navy Sidebar (#0F172A) anchoring the left rail with crisp contrast.
 * - Soft Porcelain Workspace (#F1F5F9) with floating pure-white cards (#FFFFFF) casting soft multi-layer shadows.
 * - Harmonious 3-tier button hierarchy (Solid Royal Blue Primary -> Soft Tinted Blue Accent -> Crisp White Secondary).
 * - Matching Midnight Studio Dark Mode (#0B1120 / #111827 / #1E293B) for the live Remote Desktop Viewer window.
 */
public final class ChuDeGiaoDien {

    // 100% Full-Light Clean Palette (Sidebar, Workspace, Cards & Remote Viewer Chrome)
    public static final Color BG_APP = new Color(244, 246, 250);          // #F4F6FA airy cool-porcelain canvas
    public static final Color BG_CARD = new Color(255, 255, 255);         // #FFFFFF crisp floating white card
    public static final Color BG_ELEVATED = new Color(248, 250, 252);     // #F8FAFC soft recessed light well
    public static final Color BG_INPUT = new Color(248, 250, 252);        // #F8FAFC clean light input surface
    public static final Color BG_HOVER = new Color(241, 245, 249);        // #F1F5F9 gentle hover tint

    // Full-Light Clean White Sidebar Palette
    public static final Color BG_SIDEBAR = new Color(255, 255, 255);      // #FFFFFF pure white sidebar
    public static final Color SIDEBAR_SURFACE = new Color(239, 246, 255); // #EFF6FF soft sky-blue active nav pill
    public static final Color SIDEBAR_HOVER = new Color(248, 250, 252);   // #F8FAFC subtle nav hover
    public static final Color SIDEBAR_BORDER = new Color(226, 232, 240);  // #E2E8F0 clean light hairline
    public static final Color SIDEBAR_TEXT = new Color(15, 23, 42);       // #0F172A deep readable ink
    public static final Color SIDEBAR_MUTED = new Color(100, 116, 139);   // #64748B calm slate caption

    // Borders
    public static final Color BORDER_SUBTLE = new Color(226, 232, 240);   // #E2E8F0 soft card border
    public static final Color BORDER_HAIRLINE = new Color(203, 213, 225); // #CBD5E1 crisp input/button border

    // Text Roles (Light Workspace)
    public static final Color TEXT_PRIMARY = new Color(15, 23, 42);       // #0F172A deep slate ink
    public static final Color TEXT_SECONDARY = new Color(71, 85, 105);    // #475569 balanced body text
    public static final Color TEXT_MUTED = new Color(100, 116, 139);      // #64748B calm metadata
    public static final Color TEXT_ON_LIGHT = TEXT_PRIMARY;

    // Matching Midnight Studio Dark Palette (Remote Session Viewer Window)
    public static final Color STUDIO_BAR = new Color(11, 17, 32);         // #0B1120 top instrument bar
    public static final Color STUDIO_BG = new Color(15, 23, 42);          // #0F172A video stage backdrop
    public static final Color STUDIO_CARD = new Color(21, 30, 50);        // #151E32 dark drawer & modal card
    public static final Color STUDIO_RAISED = new Color(30, 41, 59);      // #1E293B dark toolbar button
    public static final Color STUDIO_HOVER = new Color(41, 55, 78);       // #29374E dark button hover
    public static final Color STUDIO_BORDER = new Color(51, 65, 85);      // #334155 dark border
    public static final Color STUDIO_TEXT_PRIMARY = new Color(248, 250, 252);   // #F8FAFC
    public static final Color STUDIO_TEXT_SECONDARY = new Color(148, 163, 184); // #94A3B8
    public static final Color STUDIO_TEXT_MUTED = new Color(100, 116, 139);     // #64748B

    // Harmonized Brand & Semantic Colors
    public static final Color ACCENT = new Color(37, 99, 235);            // #2563EB royal cobalt
    public static final Color ACCENT_HOVER = new Color(29, 78, 216);      // #1D4ED8
    public static final Color ACCENT_TEXT = new Color(29, 78, 216);       // #1D4ED8 dark cobalt text on soft tint
    public static final Color ACCENT_BORDER = new Color(191, 219, 254);   // #BFDBFE soft blue border
    public static final Color ACCENT_SOFT = new Color(37, 99, 235, 22);
    public static final Color ACCENT_SURFACE = new Color(239, 246, 255);  // #EFF6FF soft blue-tinted surface

    public static final Color STATUS_LIVE = new Color(16, 185, 129);      // #10B981 emerald live
    public static final Color STATUS_LIVE_DARK = new Color(52, 211, 153); // #34D399 bright emerald on dark
    public static final Color STATUS_LIVE_BG = new Color(236, 253, 245);  // #ECFDF5 soft emerald pill
    public static final Color STATUS_LIVE_BORDER = new Color(167, 243, 208);
    public static final Color STATUS_STANDBY = new Color(245, 158, 11);   // #F59E0B warm amber
    public static final Color STATUS_DANGER = new Color(220, 38, 38);     // #DC2626 clear red
    public static final Color DANGER_SURFACE = new Color(254, 242, 242);

    // Crisp, Spacious Typography Scale
    public static final Font FONT_TITLE = new Font("Segoe UI", Font.BOLD, 20);
    public static final Font FONT_SECTION = new Font("Segoe UI", Font.BOLD, 15);
    public static final Font FONT_BODY = new Font("Segoe UI", Font.PLAIN, 13);
    public static final Font FONT_BODY_MEDIUM = new Font("Segoe UI", Font.BOLD, 13);
    public static final Font FONT_SMALL = new Font("Segoe UI", Font.PLAIN, 12);
    public static final Font FONT_MONO = new Font("Consolas", Font.PLAIN, 13);
    public static final Font FONT_MONO_MEDIUM = new Font("Consolas", Font.BOLD, 15);
    public static final Font FONT_MONO_DISPLAY = new Font("Consolas", Font.BOLD, 24);

    private static final FontRenderContext LCD_FRC = new FontRenderContext(
            null,
            RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB,
            RenderingHints.VALUE_FRACTIONALMETRICS_DEFAULT
    );

    private ChuDeGiaoDien() {
    }

    public static void installGlobalDefaults() {
        System.setProperty("awt.useSystemAAFontSettings", "lcd");
        System.setProperty("swing.aatext", "true");
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
        }
        UIManager.put("LabelUI", DpiSafeLabelUI.class.getName());
        UIManager.put("Label.font", FONT_BODY);
        UIManager.put("ToolTip.background", new ColorUIResource(Color.WHITE));
        UIManager.put("ToolTip.foreground", new ColorUIResource(TEXT_PRIMARY));
        UIManager.put("ToolTip.font", FONT_SMALL);
        UIManager.put("ScrollPane.background", new ColorUIResource(BG_CARD));
        UIManager.put("ScrollPane.border", BorderFactory.createLineBorder(BORDER_SUBTLE));
    }

    public static final class DpiSafeLabelUI extends BasicLabelUI {
        private static final DpiSafeLabelUI INSTANCE = new DpiSafeLabelUI();

        public static javax.swing.plaf.ComponentUI createUI(JComponent c) {
            return INSTANCE;
        }

        @Override
        public Dimension getPreferredSize(JComponent c) {
            Dimension d = super.getPreferredSize(c);
            if (d == null) {
                return null;
            }
            if (c instanceof JLabel lbl) {
                String txt = lbl.getText();
                if (txt != null && !txt.isEmpty() && !txt.startsWith("<html>")) {
                    Font f = lbl.getFont();
                    if (f != null) {
                        int lcdW = (int) Math.ceil(f.getStringBounds(txt, LCD_FRC).getWidth());
                        Insets ins = lbl.getInsets();
                        int iconExtra = (lbl.getIcon() != null) ? (lbl.getIcon().getIconWidth() + lbl.getIconTextGap()) : 0;
                        int neededW = ins.left + ins.right + iconExtra + lcdW + 6;
                        return new Dimension(Math.max(d.width + 4, neededW), d.height);
                    }
                }
            }
            return new Dimension(d.width + 4, d.height);
        }
    }

    public static void enableAntialiasing(Graphics2D g2) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE);
    }

    public static int measureTextWidth(Font font, String text) {
        if (text == null || text.isEmpty() || font == null) {
            return 0;
        }
        return (int) Math.ceil(font.getStringBounds(text, LCD_FRC).getWidth());
    }

    /**
     * Soft-tinted 38x38 rounded icon badge used in card headers for visual polish and clear section identity.
     */
    public static final class IconBadge extends JPanel {
        private final Color bg;
        private final Color border;

        public IconBadge(BieuTuongVector.Kind kind, Color bg, Color border, Color iconColor) {
            super(new java.awt.BorderLayout());
            this.bg = bg;
            this.border = border;
            setOpaque(false);
            setPreferredSize(new Dimension(38, 38));
            setMinimumSize(new Dimension(38, 38));
            setMaximumSize(new Dimension(38, 38));
            JLabel ic = new JLabel(BieuTuongVector.of(kind, iconColor), SwingConstants.CENTER);
            add(ic, java.awt.BorderLayout.CENTER);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                enableAntialiasing(g2);
                int w = getWidth();
                int h = getHeight();
                g2.setColor(bg);
                g2.fillRoundRect(0, 0, w - 1, h - 1, 10, 10);
                if (border != null) {
                    g2.setColor(border);
                    g2.drawRoundRect(0, 0, w - 1, h - 1, 10, 10);
                }
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /**
     * Floating rounded surface card with real multi-layered soft ambient drop shadow when on light canvas.
     */
    public static class SurfaceCard extends JPanel {
        private final int radius;
        private Color fill = BG_CARD;
        private Color stroke = BORDER_SUBTLE;
        private boolean elevatedShadow = true;
        private boolean topInnerHighlight = false;

        public SurfaceCard(LayoutManager layout) {
            this(layout, 14, 22);
        }

        public SurfaceCard(LayoutManager layout, int radius, int padding) {
            super(layout);
            this.radius = radius;
            setOpaque(false);
            updatePaddingBorder(padding);
        }

        private void updatePaddingBorder(int padding) {
            int s = elevatedShadow ? 3 : 0;
            setBorder(BorderFactory.createEmptyBorder(padding + (s > 0 ? 1 : 0), padding + s, padding + s + 1, padding + s));
        }

        public void setSurfaceColors(Color fill, Color stroke) {
            this.fill = fill;
            this.stroke = stroke;
            // Inner nested wells (non-white fills) automatically skip outer drop shadow so nesting looks crisp
            if (!BG_CARD.equals(fill)) {
                this.elevatedShadow = false;
            }
            repaint();
        }

        public void setElevatedShadow(boolean enabled) {
            this.elevatedShadow = enabled;
            repaint();
        }

        public void setTopInnerHighlight(boolean enabled) {
            this.topInnerHighlight = enabled;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                enableAntialiasing(g2);
                int w = getWidth();
                int h = getHeight();

                if (elevatedShadow && w > 12 && h > 12) {
                    // Multi-pass soft ambient shadow
                    g2.setColor(new Color(15, 23, 42, 6));
                    g2.fillRoundRect(0, 1, w - 1, h - 1, radius + 3, radius + 3);
                    g2.setColor(new Color(15, 23, 42, 10));
                    g2.fillRoundRect(1, 2, w - 3, h - 3, radius + 2, radius + 2);
                    g2.setColor(new Color(15, 23, 42, 15));
                    g2.fillRoundRect(2, 3, w - 5, h - 4, radius + 1, radius + 1);

                    int bx = 2;
                    int by = 1;
                    int bw = w - 5;
                    int bh = h - 5;
                    g2.setColor(fill);
                    g2.fillRoundRect(bx, by, bw, bh, radius, radius);
                    if (stroke != null) {
                        g2.setColor(stroke);
                        g2.setStroke(new BasicStroke(1f));
                        g2.drawRoundRect(bx, by, bw, bh, radius, radius);
                    }
                } else {
                    g2.setColor(fill);
                    g2.fillRoundRect(0, 0, w - 1, h - 1, radius, radius);
                    if (topInnerHighlight && h > 4) {
                        g2.setColor(new Color(255, 255, 255, 18));
                        g2.drawLine(radius / 2, 1, w - 1 - radius / 2, 1);
                    }
                    if (stroke != null) {
                        g2.setColor(stroke);
                        g2.setStroke(new BasicStroke(1f));
                        g2.drawRoundRect(0, 0, w - 1, h - 1, radius, radius);
                    }
                }
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    public enum ButtonVariant {
        PRIMARY,   // Solid Royal Blue (#2563EB) with crisp white text (Primary CTA)
        ACCENT,    // Soft Tinted Blue (#EFF6FF + #BFDBFE border + #1D4ED8 text) on light; Solid Blue when active on dark
        SECONDARY, // Clean White (#FFFFFF + #CBD5E1 border) on light; Midnight Raised (#1E293B) on dark
        DANGER     // Soft Red (#FEF2F2 + #FCA5A5 border + #B91C1C text)
    }

    /**
     * Tactile rounded button (9px radius) with cohesive 3-tier hierarchy (zero harsh black boxes on light cards).
     */
    public static class ModernButton extends JButton {
        private ButtonVariant variant;
        private boolean darkTheme = false;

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
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(BorderFactory.createEmptyBorder(9, 14, 9, 14));
            applyForeground();

            addFocusListener(new FocusAdapter() {
                @Override
                public void focusGained(FocusEvent e) {
                    repaint();
                }

                @Override
                public void focusLost(FocusEvent e) {
                    repaint();
                }
            });
            addChangeListener(e -> repaint());
        }

        public void setDarkTheme(boolean darkTheme) {
            this.darkTheme = darkTheme;
            applyForeground();
            repaint();
        }

        public void setVariant(ButtonVariant variant) {
            this.variant = variant;
            applyForeground();
            repaint();
        }

        public ButtonVariant getVariant() {
            return variant;
        }

        private void applyForeground() {
            if (!isEnabled()) {
                setForeground(darkTheme ? STUDIO_TEXT_MUTED : TEXT_MUTED);
                return;
            }
            if (darkTheme) {
                switch (variant) {
                    case PRIMARY, ACCENT -> setForeground(Color.WHITE);
                    case SECONDARY -> setForeground(STUDIO_TEXT_PRIMARY);
                    case DANGER -> setForeground(new Color(252, 165, 165));
                }
            } else {
                switch (variant) {
                    case PRIMARY -> setForeground(Color.WHITE);
                    case ACCENT -> setForeground(ACCENT_TEXT);
                    case SECONDARY -> setForeground(TEXT_PRIMARY);
                    case DANGER -> setForeground(new Color(185, 28, 28));
                }
            }
        }

        @Override
        public Dimension getPreferredSize() {
            Insets ins = getInsets();
            String txt = getText();
            int textW = (txt == null || txt.isEmpty()) ? 0 : measureTextWidth(getFont(), txt) + 6;
            Icon ic = getIcon();
            int iconW = (ic == null) ? 0 : ic.getIconWidth() + (textW > 0 ? getIconTextGap() : 0);
            int h = Math.max(34, ins.top + ins.bottom + 20);
            return new Dimension(ins.left + ins.right + iconW + textW, h);
        }

        @Override
        public void setEnabled(boolean b) {
            super.setEnabled(b);
            setCursor(Cursor.getPredefinedCursor(b ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
            applyForeground();
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                enableAntialiasing(g2);
                int w = getWidth();
                int h = getHeight();
                int r = 9;
                boolean hovered = isEnabled() && getModel().isRollover();
                boolean pressed = isEnabled() && getModel().isPressed() && getModel().isArmed();

                if (darkTheme) {
                    Color bg;
                    Color border;
                    if (!isEnabled()) {
                        bg = new Color(22, 30, 46);
                        border = new Color(40, 52, 72);
                    } else {
                        switch (variant) {
                            case PRIMARY, ACCENT -> {
                                bg = pressed ? new Color(29, 78, 216) : (hovered ? new Color(59, 130, 246) : ACCENT);
                                border = new Color(96, 165, 250, 110);
                            }
                            case DANGER -> {
                                bg = pressed ? new Color(95, 25, 30) : (hovered ? new Color(76, 23, 28) : new Color(56, 20, 26));
                                border = new Color(185, 56, 64);
                            }
                            default -> {
                                bg = pressed ? new Color(24, 34, 50) : (hovered ? STUDIO_HOVER : STUDIO_RAISED);
                                border = STUDIO_BORDER;
                            }
                        }
                    }
                    g2.setColor(bg);
                    g2.fillRoundRect(0, 0, w - 1, h - 1, r, r);
                    g2.setColor(new Color(255, 255, 255, 16));
                    g2.drawLine(5, 1, w - 6, 1);
                    g2.setColor(border);
                    g2.drawRoundRect(0, 0, w - 1, h - 1, r, r);
                } else {
                    if (!isEnabled()) {
                        g2.setColor(new Color(241, 245, 249));
                        g2.fillRoundRect(0, 0, w - 1, h - 1, r, r);
                        g2.setColor(BORDER_SUBTLE);
                        g2.drawRoundRect(0, 0, w - 1, h - 1, r, r);
                    } else {
                        switch (variant) {
                            case PRIMARY -> {
                                g2.setColor(new Color(37, 99, 235, 36));
                                g2.fillRoundRect(1, 2, w - 2, h - 2, r, r);
                                Color topC = pressed ? new Color(29, 78, 216) : (hovered ? new Color(47, 112, 245) : new Color(43, 106, 240));
                                Color botC = pressed ? new Color(30, 64, 175) : (hovered ? new Color(29, 78, 216) : ACCENT);
                                g2.setPaint(new GradientPaint(0, 0, topC, 0, h, botC));
                                g2.fillRoundRect(0, 0, w - 1, h - 2, r, r);
                            }
                            case ACCENT -> {
                                Color bg = pressed ? new Color(219, 234, 254)
                                        : (hovered ? new Color(228, 240, 255) : ACCENT_SURFACE);
                                g2.setColor(bg);
                                g2.fillRoundRect(0, 0, w - 1, h - 1, r, r);
                                g2.setColor(ACCENT_BORDER);
                                g2.drawRoundRect(0, 0, w - 1, h - 1, r, r);
                            }
                            case DANGER -> {
                                Color bg = pressed ? new Color(254, 202, 202)
                                        : (hovered ? new Color(254, 226, 226) : DANGER_SURFACE);
                                g2.setColor(bg);
                                g2.fillRoundRect(0, 0, w - 1, h - 1, r, r);
                                g2.setColor(new Color(252, 165, 165));
                                g2.drawRoundRect(0, 0, w - 1, h - 1, r, r);
                            }
                            default -> {
                                g2.setColor(new Color(15, 23, 42, 10));
                                g2.fillRoundRect(0, 1, w - 1, h - 1, r, r);
                                Color bg = pressed ? new Color(226, 232, 240)
                                        : (hovered ? new Color(248, 250, 252) : Color.WHITE);
                                g2.setColor(bg);
                                g2.fillRoundRect(0, 0, w - 1, h - 2, r, r);
                                g2.setColor(BORDER_HAIRLINE);
                                g2.drawRoundRect(0, 0, w - 1, h - 2, r, r);
                            }
                        }
                    }
                }
                if (isEnabled() && hasFocus()) {
                    g2.setColor(darkTheme ? new Color(96, 165, 250, 200) : new Color(37, 99, 235, 170));
                    g2.setStroke(new BasicStroke(1.8f));
                    g2.drawRoundRect(1, 1, w - 3, h - 3, r, r);
                }
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /**
     * Spacious 40px rounded input field with clear focus ring and readable placeholder.
     */
    public static class ModernTextField extends JTextField {
        private final String placeholder;
        private boolean focused;
        private boolean darkTheme = false;

        public ModernTextField(String initialText, String placeholder, int columns, Font font) {
            super(initialText, columns);
            this.placeholder = placeholder;
            setFont(font != null ? font : FONT_MONO);
            setForeground(TEXT_PRIMARY);
            setCaretColor(ACCENT);
            setBackground(Color.WHITE);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
            setPreferredSize(new Dimension(super.getPreferredSize().width, 40));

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

        public void setDarkTheme(boolean dark) {
            this.darkTheme = dark;
            setForeground(dark ? STUDIO_TEXT_PRIMARY : TEXT_PRIMARY);
            setCaretColor(dark ? new Color(96, 165, 250) : ACCENT);
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                enableAntialiasing(g2);
                int w = getWidth();
                int h = getHeight();
                if (darkTheme) {
                    g2.setColor(isEditable() ? STUDIO_BG : new Color(17, 24, 39));
                    g2.fillRoundRect(0, 0, w - 1, h - 1, 9, 9);
                    g2.setColor(focused ? ACCENT : STUDIO_BORDER);
                } else {
                    if (focused) {
                        g2.setColor(new Color(37, 99, 235, 26));
                        g2.fillRoundRect(0, 0, w - 1, h - 1, 11, 11);
                    }
                    g2.setColor(isEditable() ? Color.WHITE : BG_ELEVATED);
                    g2.fillRoundRect(1, 1, w - 3, h - 3, 9, 9);
                    g2.setColor(focused ? ACCENT : BORDER_HAIRLINE);
                }
                g2.setStroke(new BasicStroke(focused ? 1.5f : 1f));
                g2.drawRoundRect(1, 1, w - 3, h - 3, 9, 9);
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);

            if (getText().isEmpty() && placeholder != null && !placeholder.isEmpty()) {
                Graphics2D gp = (Graphics2D) g.create();
                try {
                    enableAntialiasing(gp);
                    gp.setFont(FONT_BODY);
                    gp.setColor(darkTheme ? STUDIO_TEXT_MUTED : TEXT_MUTED);
                    FontMetrics fm = gp.getFontMetrics();
                    int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
                    java.awt.Shape prev = gp.getClip();
                    gp.clipRect(10, 0, Math.max(0, getWidth() - 20), getHeight());
                    gp.drawString(placeholder, 12, y);
                    gp.setClip(prev);
                } finally {
                    gp.dispose();
                }
            }
        }
    }

    /**
     * Ô nhập mật khẩu bo góc 40px đồng bộ với ModernTextField, hỗ trợ placeholder tiếng Việt và vòng focus xanh.
     */
    public static class ModernPasswordField extends JPasswordField {
        private final String placeholder;
        private boolean focused;

        public ModernPasswordField(String placeholder, int columns) {
            super(columns);
            this.placeholder = placeholder;
            setFont(FONT_BODY);
            setForeground(TEXT_PRIMARY);
            setCaretColor(ACCENT);
            setBackground(Color.WHITE);
            setOpaque(false);
            setEchoChar('•');
            setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
            setPreferredSize(new Dimension(super.getPreferredSize().width, 40));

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
                if (focused) {
                    g2.setColor(new Color(37, 99, 235, 26));
                    g2.fillRoundRect(0, 0, w - 1, h - 1, 11, 11);
                }
                g2.setColor(isEditable() ? Color.WHITE : BG_ELEVATED);
                g2.fillRoundRect(1, 1, w - 3, h - 3, 9, 9);
                g2.setColor(focused ? ACCENT : BORDER_HAIRLINE);
                g2.setStroke(new BasicStroke(focused ? 1.5f : 1f));
                g2.drawRoundRect(1, 1, w - 3, h - 3, 9, 9);
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);

            if (getDocument().getLength() == 0 && placeholder != null && !placeholder.isEmpty()) {
                Graphics2D gp = (Graphics2D) g.create();
                try {
                    enableAntialiasing(gp);
                    gp.setFont(FONT_BODY);
                    gp.setColor(TEXT_MUTED);
                    FontMetrics fm = gp.getFontMetrics();
                    int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
                    java.awt.Shape prev = gp.getClip();
                    gp.clipRect(10, 0, Math.max(0, getWidth() - 20), getHeight());
                    gp.drawString(placeholder, 12, y);
                    gp.setClip(prev);
                } finally {
                    gp.dispose();
                }
            }
        }
    }

    /**
     * Styles a JComboBox with 40px height, 9px radius, crisp white fill, and smooth chevron.
     */
    public static <T> void styleComboBox(JComboBox<T> combo, Font font) {
        Font effectiveFont = (font != null) ? font : FONT_BODY;
        combo.setFont(effectiveFont);
        combo.setForeground(TEXT_PRIMARY);
        combo.setBackground(Color.WHITE);
        combo.setOpaque(false);
        combo.setFocusable(true);
        combo.setCursor(Cursor.getPredefinedCursor(combo.isEnabled() ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
        combo.setBorder(BorderFactory.createEmptyBorder(5, 12, 5, 6));
        combo.addPropertyChangeListener("enabled", evt -> {
            boolean en = Boolean.TRUE.equals(evt.getNewValue());
            combo.setCursor(Cursor.getPredefinedCursor(en ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
            combo.repaint();
        });
        combo.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                combo.repaint();
            }

            @Override
            public void focusLost(FocusEvent e) {
                combo.repaint();
            }
        });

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
                    lbl.setBackground(isSelected ? ACCENT_SURFACE : Color.WHITE);
                    lbl.setForeground(isSelected ? ACCENT_TEXT : TEXT_PRIMARY);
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
                            g2.setColor(combo.isEnabled() ? TEXT_SECONDARY : TEXT_MUTED);
                            g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                            Path2D chevron = new Path2D.Float();
                            chevron.moveTo(cx - 4f, cy - 1.5f);
                            chevron.lineTo(cx, cy + 2.5f);
                            chevron.lineTo(cx + 4f, cy - 1.5f);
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
                popup.getList().setSelectionBackground(ACCENT_SURFACE);
                popup.getList().setSelectionForeground(ACCENT_TEXT);
                return popup;
            }

            @Override
            public void paint(Graphics g, JComponent c) {
                Graphics2D g2 = (Graphics2D) g.create();
                try {
                    enableAntialiasing(g2);
                    int w = c.getWidth();
                    int h = c.getHeight();
                    boolean enabled = comboBox.isEnabled();
                    boolean focused = enabled && (comboBox.hasFocus()
                            || (comboBox.isEditable() && comboBox.getEditor() != null
                            && comboBox.getEditor().getEditorComponent() != null
                            && comboBox.getEditor().getEditorComponent().hasFocus()));
                    g2.setColor(enabled ? Color.WHITE : BG_ELEVATED);
                    g2.fillRoundRect(1, 1, w - 3, h - 3, 9, 9);
                    boolean open = enabled && isPopupVisible(comboBox);
                    g2.setColor((open || focused) ? ACCENT : (enabled ? BORDER_HAIRLINE : BORDER_SUBTLE));
                    g2.setStroke(new BasicStroke((open || focused) ? 1.5f : 1f));
                    g2.drawRoundRect(1, 1, w - 3, h - 3, 9, 9);
                } finally {
                    g2.dispose();
                }
                hasFocus = comboBox.hasFocus();
                if (!comboBox.isEditable()) {
                    Rectangle r = rectangleForCurrentValue();
                    paintCurrentValue(g, r, false);
                }
            }

            @Override
            public void paintCurrentValueBackground(Graphics g, Rectangle bounds, boolean hasFocus) {
            }
        });

        if (combo.getEditor() != null && combo.getEditor().getEditorComponent() instanceof JTextField ed) {
            ed.setFont(effectiveFont);
            ed.setForeground(TEXT_PRIMARY);
            ed.setOpaque(false);
            ed.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
            ed.addFocusListener(new FocusAdapter() {
                @Override
                public void focusGained(FocusEvent e) {
                    combo.repaint();
                }

                @Override
                public void focusLost(FocusEvent e) {
                    combo.repaint();
                }
            });
        }
    }

    /**
     * Styles a JCheckBox with a rounded royal-blue checkmark indicator.
     */
    public static void styleCheckBox(JCheckBox cb) {
        cb.setOpaque(false);
        cb.setFont(FONT_BODY);
        cb.setForeground(TEXT_SECONDARY);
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
                    tick.moveTo(4.2f, 8.8f);
                    tick.lineTo(7.4f, 12.0f);
                    tick.lineTo(13.0f, 5.2f);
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
     * Styles a JTable with spacious 40px rows, soft slate header, and tinted selection row.
     */
    public static void styleTable(JTable table) {
        styleTable(table, new int[0]);
    }

    public static void styleTable(JTable table, int... monoColumns) {
        table.setRowHeight(40);
        table.setShowVerticalLines(false);
        table.setIntercellSpacing(new Dimension(0, 1));
        table.setBackground(Color.WHITE);
        table.setForeground(TEXT_PRIMARY);
        table.setSelectionBackground(ACCENT_SURFACE);
        table.setSelectionForeground(ACCENT_TEXT);
        table.setGridColor(BORDER_SUBTLE);
        table.setFont(FONT_BODY);

        table.getTableHeader().setPreferredSize(new Dimension(0, 40));
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setDefaultRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(
                    JTable tbl, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                JLabel lbl = (JLabel) super.getTableCellRendererComponent(tbl, value, isSelected, hasFocus, row, column);
                lbl.setOpaque(true);
                lbl.setBackground(BG_ELEVATED);
                lbl.setForeground(TEXT_SECONDARY);
                lbl.setFont(FONT_BODY_MEDIUM);
                lbl.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER_SUBTLE),
                        BorderFactory.createEmptyBorder(0, 14, 0, 14)
                ));
                return lbl;
            }
        });

        final int[] monoCols = (monoColumns == null) ? new int[0] : monoColumns.clone();
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(
                    JTable tbl, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                JLabel lbl = (JLabel) super.getTableCellRendererComponent(tbl, value, isSelected, hasFocus, row, column);
                lbl.setOpaque(true);
                boolean monoCol = false;
                for (int mc : monoCols) {
                    if (mc == column) {
                        monoCol = true;
                        break;
                    }
                }
                lbl.setFont(monoCol ? FONT_MONO : FONT_BODY);
                lbl.setBackground(isSelected ? ACCENT_SURFACE : Color.WHITE);
                lbl.setForeground(isSelected ? ACCENT_TEXT : (monoCol ? TEXT_SECONDARY : TEXT_PRIMARY));
                lbl.setBorder(BorderFactory.createEmptyBorder(0, 14, 0, 14));
                return lbl;
            }
        });
    }

    /**
     * Semantic status pill supporting Light cards (soft emerald/amber/slate tint) and Dark Navy rails/toolbars.
     */
    public static class StatusBadge extends JPanel {
        private Color dotColor;
        private boolean darkTheme = false;
        private final JLabel label;

        public StatusBadge(String text, Color dotColor) {
            setOpaque(false);
            this.dotColor = dotColor;
            this.label = new JLabel(text);
            this.label.setFont(FONT_SMALL);
            setBorder(BorderFactory.createEmptyBorder(5, 23, 5, 12));
            setLayout(new java.awt.BorderLayout());
            add(label, java.awt.BorderLayout.CENTER);
            applyLabelColor();
        }

        public void setDarkTheme(boolean dark) {
            this.darkTheme = dark;
            applyLabelColor();
            repaint();
        }

        public void updateStatus(String text, Color dotColor) {
            this.label.setText(text);
            this.dotColor = dotColor;
            applyLabelColor();
            revalidate();
            repaint();
        }

        private void applyLabelColor() {
            if (darkTheme) {
                label.setForeground(STUDIO_TEXT_PRIMARY);
            } else if (dotColor.equals(STATUS_LIVE)) {
                label.setForeground(new Color(6, 95, 70));
            } else if (dotColor.equals(STATUS_STANDBY)) {
                label.setForeground(new Color(146, 64, 14));
            } else if (dotColor.equals(STATUS_DANGER)) {
                label.setForeground(new Color(185, 28, 28));
            } else {
                label.setForeground(TEXT_SECONDARY);
            }
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                enableAntialiasing(g2);
                int w = getWidth();
                int h = getHeight();

                Color bg;
                Color border;
                if (darkTheme) {
                    bg = STUDIO_RAISED;
                    border = STUDIO_BORDER;
                } else if (dotColor.equals(STATUS_LIVE)) {
                    bg = STATUS_LIVE_BG;
                    border = STATUS_LIVE_BORDER;
                } else if (dotColor.equals(STATUS_STANDBY)) {
                    bg = new Color(255, 251, 235);
                    border = new Color(253, 230, 138);
                } else if (dotColor.equals(STATUS_DANGER)) {
                    bg = DANGER_SURFACE;
                    border = new Color(252, 165, 165);
                } else {
                    bg = BG_ELEVATED;
                    border = BORDER_SUBTLE;
                }

                g2.setColor(bg);
                g2.fillRoundRect(0, 0, w - 1, h - 1, 8, 8);
                g2.setColor(border);
                g2.drawRoundRect(0, 0, w - 1, h - 1, 8, 8);

                int dotSize = 7;
                int dy = (h - dotSize) / 2;
                Color effectiveDot = (darkTheme && dotColor.equals(STATUS_LIVE)) ? STATUS_LIVE_DARK : dotColor;
                g2.setColor(effectiveDot);
                g2.fillOval(10, dy, dotSize, dotSize);
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /**
     * Tactile badge for step numbers, keyboard shortcuts (F9), and cipher tags (AES-256).
     */
    public static class KeycapBadge extends JLabel {
        private final boolean darkTheme;
        private final boolean accentTinted;

        public KeycapBadge(String keyText) {
            this(keyText, false, true);
        }

        public KeycapBadge(String keyText, boolean darkTheme) {
            this(keyText, darkTheme, false);
        }

        public KeycapBadge(String keyText, boolean darkTheme, boolean accentTinted) {
            super(keyText);
            this.darkTheme = darkTheme;
            this.accentTinted = accentTinted;
            setFont(new Font("Consolas", Font.BOLD, 12));
            if (darkTheme) {
                setForeground(STUDIO_TEXT_SECONDARY);
            } else if (accentTinted) {
                setForeground(ACCENT_TEXT);
            } else {
                setForeground(TEXT_SECONDARY);
            }
            setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                enableAntialiasing(g2);
                int w = getWidth();
                int h = getHeight();
                if (darkTheme) {
                    g2.setColor(STUDIO_BG);
                    g2.fillRoundRect(0, 0, w - 1, h - 1, 6, 6);
                    g2.setColor(STUDIO_BORDER);
                    g2.drawRoundRect(0, 0, w - 1, h - 1, 6, 6);
                } else if (accentTinted) {
                    g2.setColor(ACCENT_SURFACE);
                    g2.fillRoundRect(0, 0, w - 1, h - 1, 6, 6);
                    g2.setColor(ACCENT_BORDER);
                    g2.drawRoundRect(0, 0, w - 1, h - 1, 6, 6);
                } else {
                    g2.setColor(BG_ELEVATED);
                    g2.fillRoundRect(0, 0, w - 1, h - 1, 6, 6);
                    g2.setColor(BORDER_HAIRLINE);
                    g2.drawRoundRect(0, 0, w - 1, h - 1, 6, 6);
                }
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }
}
