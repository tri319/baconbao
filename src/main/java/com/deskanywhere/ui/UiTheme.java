package com.deskanywhere.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.LayoutManager;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.UIManager;
import javax.swing.plaf.ColorUIResource;

/**
 * Graphite instrument design system for DeskAnywhere.
 * Built on a strict 4px spacing scale, one tinted neutral ramp, three text roles,
 * nested radii (cards 12px, controls 8px, keycaps 6px), and zero decorative gradients or glows.
 */
public final class UiTheme {

    // Graphite neutral ramp
    public static final Color BG_APP = new Color(17, 18, 21);          // #111215
    public static final Color BG_SIDEBAR = new Color(22, 24, 28);      // #16181C
    public static final Color BG_CARD = new Color(27, 30, 35);         // #1B1E23
    public static final Color BG_ELEVATED = new Color(34, 38, 45);     // #22262D
    public static final Color BG_INPUT = new Color(19, 21, 25);        // #131519
    public static final Color BG_HOVER = new Color(40, 45, 53);        // #282D35

    // Quiet hairlines
    public static final Color BORDER_HAIRLINE = new Color(43, 48, 57); // #2B3039
    public static final Color BORDER_SUBTLE = new Color(35, 39, 46);   // #23272E

    // Three text roles
    public static final Color TEXT_PRIMARY = new Color(236, 238, 242); // #ECEEF2
    public static final Color TEXT_SECONDARY = new Color(156, 163, 175); // #9CA3AF
    public static final Color TEXT_MUTED = new Color(107, 114, 128);   // #6B7280
    public static final Color TEXT_ON_LIGHT = new Color(17, 18, 21);   // #111215

    // Single primary accent + semantic status colors
    public static final Color ACCENT = new Color(59, 130, 246);        // #3B82F6
    public static final Color ACCENT_SOFT = new Color(59, 130, 246, 28);
    public static final Color STATUS_LIVE = new Color(34, 197, 94);    // #22C55E
    public static final Color STATUS_STANDBY = new Color(234, 179, 8); // #EAB308
    public static final Color STATUS_DANGER = new Color(239, 68, 68);  // #EF4444
    public static final Color DANGER_SURFACE = new Color(56, 26, 29);

    // Typography (Segoe UI for prose, Consolas for tabular figures/endpoints/PINs)
    public static final Font FONT_TITLE = new Font("Segoe UI", Font.BOLD, 20);
    public static final Font FONT_SECTION = new Font("Segoe UI", Font.BOLD, 15);
    public static final Font FONT_BODY = new Font("Segoe UI", Font.PLAIN, 13);
    public static final Font FONT_BODY_MEDIUM = new Font("Segoe UI", Font.BOLD, 13);
    public static final Font FONT_SMALL = new Font("Segoe UI", Font.PLAIN, 12);
    public static final Font FONT_MONO = new Font("Consolas", Font.PLAIN, 13);
    public static final Font FONT_MONO_MEDIUM = new Font("Consolas", Font.BOLD, 14);
    public static final Font FONT_MONO_DISPLAY = new Font("Consolas", Font.BOLD, 26);

    private UiTheme() {
    }

    public static void installGlobalDefaults() {
        System.setProperty("awt.useSystemAAFontSettings", "lcd");
        System.setProperty("swing.aatext", "true");
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
        }
        ColorUIResource bg = new ColorUIResource(BG_CARD);
        ColorUIResource fg = new ColorUIResource(TEXT_PRIMARY);
        ColorUIResource inputBg = new ColorUIResource(BG_INPUT);
        ColorUIResource border = new ColorUIResource(BORDER_HAIRLINE);

        UIManager.put("Panel.background", new ColorUIResource(BG_APP));
        UIManager.put("OptionPane.background", bg);
        UIManager.put("OptionPane.messageForeground", fg);
        UIManager.put("OptionPane.messageFont", FONT_BODY);
        UIManager.put("Label.foreground", fg);
        UIManager.put("Label.font", FONT_BODY);
        UIManager.put("ComboBox.background", inputBg);
        UIManager.put("ComboBox.foreground", fg);
        UIManager.put("ComboBox.selectionBackground", new ColorUIResource(BG_ELEVATED));
        UIManager.put("ComboBox.selectionForeground", fg);
        UIManager.put("ComboBox.font", FONT_BODY);
        UIManager.put("CheckBox.background", bg);
        UIManager.put("CheckBox.foreground", fg);
        UIManager.put("CheckBox.font", FONT_BODY);
        UIManager.put("Table.background", new ColorUIResource(BG_CARD));
        UIManager.put("Table.foreground", fg);
        UIManager.put("Table.gridColor", new ColorUIResource(BORDER_SUBTLE));
        UIManager.put("Table.selectionBackground", new ColorUIResource(new Color(36, 52, 78)));
        UIManager.put("Table.selectionForeground", fg);
        UIManager.put("Table.font", FONT_BODY);
        UIManager.put("TableHeader.background", new ColorUIResource(BG_SIDEBAR));
        UIManager.put("TableHeader.foreground", new ColorUIResource(TEXT_SECONDARY));
        UIManager.put("TableHeader.font", FONT_SMALL);
        UIManager.put("ScrollPane.background", bg);
        UIManager.put("ScrollPane.border", BorderFactory.createLineBorder(border));
        UIManager.put("ToolTip.background", new ColorUIResource(BG_ELEVATED));
        UIManager.put("ToolTip.foreground", fg);
        UIManager.put("ToolTip.border", BorderFactory.createLineBorder(BORDER_HAIRLINE));
    }

    public static void enableAntialiasing(Graphics2D g2) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    }

    /**
     * Rounded surface card with 12px corner radius and 1px hairline border.
     */
    public static class SurfaceCard extends JPanel {
        private final int radius;
        private Color fill = BG_CARD;
        private Color stroke = BORDER_HAIRLINE;

        public SurfaceCard(LayoutManager layout) {
            this(layout, 12, 20);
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
        PRIMARY,   // Off-white fill + dark ink for high-contrast deliberate primary CTA
        ACCENT,    // Signal Blue fill + white ink
        SECONDARY, // Quiet elevated graphite fill + hairline border
        DANGER     // Toned-down crimson surface for Stop / Disconnect
    }

    /**
     * Control button with 8px nested radius, crisp hover step, and aligned icon gap.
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
            setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 12));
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
                case PRIMARY -> setForeground(TEXT_ON_LIGHT);
                case ACCENT -> setForeground(Color.WHITE);
                case SECONDARY -> setForeground(TEXT_PRIMARY);
                case DANGER -> setForeground(new Color(252, 165, 165));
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
            return new Dimension(ins.left + ins.right + iconW + textW, 34);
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
                int r = 8;

                Color bg;
                Color border = null;

                if (!isEnabled()) {
                    bg = new Color(26, 29, 34);
                    border = BORDER_SUBTLE;
                } else {
                    switch (variant) {
                        case PRIMARY -> bg = pressed ? new Color(205, 210, 218)
                                : (hovered ? Color.WHITE : TEXT_PRIMARY);
                        case ACCENT -> bg = pressed ? new Color(29, 78, 216)
                                : (hovered ? new Color(37, 99, 235) : ACCENT);
                        case DANGER -> {
                            bg = pressed ? new Color(75, 28, 32)
                                    : (hovered ? new Color(68, 30, 34) : DANGER_SURFACE);
                            border = new Color(127, 45, 50);
                        }
                        default -> {
                            bg = pressed ? BG_INPUT : (hovered ? BG_HOVER : BG_ELEVATED);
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
     * Recessed 8px-radius text input with placeholder hint and focus hairline.
     */
    public static class ModernTextField extends JTextField {
        private final String placeholder;
        private boolean focused;

        public ModernTextField(String initialText, String placeholder, int columns, Font font) {
            super(initialText, columns);
            this.placeholder = placeholder;
            setFont(font != null ? font : FONT_MONO);
            setForeground(TEXT_PRIMARY);
            setCaretColor(TEXT_PRIMARY);
            setBackground(BG_INPUT);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(7, 10, 7, 10));
            setPreferredSize(new Dimension(super.getPreferredSize().width, 34));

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
                g2.setColor(isEditable() ? BG_INPUT : new Color(23, 26, 31));
                g2.fillRoundRect(0, 0, w - 1, h - 1, 8, 8);
                g2.setColor(focused ? ACCENT : BORDER_HAIRLINE);
                g2.drawRoundRect(0, 0, w - 1, h - 1, 8, 8);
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
     * Signature DeskAnywhere instrument status indicator: live colored dot + calm neutral surface.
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
            setBorder(BorderFactory.createEmptyBorder(4, 22, 4, 10));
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
                g2.setColor(BG_ELEVATED);
                g2.fillRoundRect(0, 0, w - 1, h - 1, 8, 8);
                g2.setColor(BORDER_HAIRLINE);
                g2.drawRoundRect(0, 0, w - 1, h - 1, 8, 8);

                int dotSize = 7;
                int dy = (h - dotSize) / 2;
                g2.setColor(dotColor);
                g2.fillOval(10, dy, dotSize, dotSize);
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
            setFont(new Font("Consolas", Font.BOLD, 11));
            setForeground(TEXT_SECONDARY);
            setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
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
