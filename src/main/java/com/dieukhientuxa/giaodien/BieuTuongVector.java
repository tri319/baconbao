package com.dieukhientuxa.giaodien;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.geom.Arc2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import javax.swing.AbstractButton;
import javax.swing.Icon;

/**
 * Uniform 16x16px, 1.5px-stroke vector line icon set rendered via Graphics2D.
 * Inherits foreground color from its host component so icons never introduce stray hues.
 */
public final class BieuTuongVector {

    public enum Kind {
        OVERVIEW,
        SERVER,
        RADAR,
        LOG,
        CONNECT,
        COPY,
        PASTE,
        REFRESH,
        SHIELD,
        EYE,
        CURSOR,
        CAMERA,
        FOLDER,
        SEND,
        CHAT,
        DISCONNECT,
        PAUSE,
        PLAY,
        PHONE,
        DATABASE,
        GLOBE,
        PEN,
        MONITOR,
        EYE_OFF,
        MIC,
        USER_BOOK,
        LOCK,
        USER,
        LOGOUT,
        PLUS,
        EDIT,
        TRASH,
        SEARCH,
        SPARK
    }

    private BieuTuongVector() {
    }

    public static Icon of(Kind kind) {
        return new LineIcon(kind, 16, null);
    }

    public static Icon of(Kind kind, Color explicitColor) {
        return new LineIcon(kind, 16, explicitColor);
    }

    private static final class LineIcon implements Icon {
        private final Kind kind;
        private final int size;
        private final Color explicitColor;

        LineIcon(Kind kind, int size, Color explicitColor) {
            this.kind = kind;
            this.size = size;
            this.explicitColor = explicitColor;
        }

        @Override
        public int getIconWidth() {
            return size;
        }

        @Override
        public int getIconHeight() {
            return size;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                ChuDeGiaoDien.enableAntialiasing(g2);
                g2.translate(x, y);
                Color strokeColor = explicitColor;
                if (strokeColor == null) {
                    if (c instanceof AbstractButton btn) {
                        strokeColor = btn.getForeground();
                    } else if (c != null) {
                        strokeColor = c.getForeground();
                    } else {
                        strokeColor = ChuDeGiaoDien.TEXT_SECONDARY;
                    }
                }
                g2.setColor(strokeColor);
                g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));

                switch (kind) {
                    case OVERVIEW -> {
                        g2.draw(new RoundRectangle2D.Float(1.5f, 1.5f, 5.5f, 5.5f, 2f, 2f));
                        g2.draw(new RoundRectangle2D.Float(9f, 1.5f, 5.5f, 5.5f, 2f, 2f));
                        g2.draw(new RoundRectangle2D.Float(1.5f, 9f, 5.5f, 5.5f, 2f, 2f));
                        g2.draw(new RoundRectangle2D.Float(9f, 9f, 5.5f, 5.5f, 2f, 2f));
                    }
                    case SERVER -> {
                        g2.draw(new RoundRectangle2D.Float(1.5f, 2f, 13f, 4.5f, 2f, 2f));
                        g2.draw(new RoundRectangle2D.Float(1.5f, 9.5f, 13f, 4.5f, 2f, 2f));
                        g2.fillOval(3, 3, 2, 2);
                        g2.fillOval(3, 11, 2, 2);
                    }
                    case RADAR -> {
                        g2.drawOval(2, 2, 12, 12);
                        g2.drawOval(5, 5, 6, 6);
                        g2.draw(new Line2D.Float(8f, 8f, 12.5f, 3.5f));
                    }
                    case LOG -> {
                        g2.draw(new RoundRectangle2D.Float(2f, 1.5f, 12f, 13f, 2.5f, 2.5f));
                        g2.draw(new Line2D.Float(5f, 5.5f, 11f, 5.5f));
                        g2.draw(new Line2D.Float(5f, 8.5f, 11f, 8.5f));
                        g2.draw(new Line2D.Float(5f, 11.5f, 9f, 11.5f));
                    }
                    case CONNECT -> {
                        g2.draw(new RoundRectangle2D.Float(2f, 2f, 12f, 9f, 2.5f, 2.5f));
                        g2.draw(new Line2D.Float(5.5f, 14f, 10.5f, 14f));
                        g2.draw(new Line2D.Float(8f, 11f, 8f, 14f));
                        g2.draw(new Line2D.Float(6f, 6.5f, 10f, 6.5f));
                        g2.draw(new Line2D.Float(8.5f, 4.8f, 10.2f, 6.5f));
                        g2.draw(new Line2D.Float(8.5f, 8.2f, 10.2f, 6.5f));
                    }
                    case COPY -> {
                        g2.draw(new RoundRectangle2D.Float(5f, 5f, 9f, 9f, 2f, 2f));
                        Path2D back = new Path2D.Float();
                        back.moveTo(11f, 5f);
                        back.lineTo(11f, 3f);
                        back.lineTo(2.5f, 3f);
                        back.lineTo(2.5f, 11.5f);
                        back.lineTo(5f, 11.5f);
                        g2.draw(back);
                    }
                    case PASTE -> {
                        g2.draw(new RoundRectangle2D.Float(3f, 3.2f, 10f, 11.3f, 2.2f, 2.2f));
                        g2.draw(new RoundRectangle2D.Float(5.6f, 1.5f, 4.8f, 2.6f, 1.2f, 1.2f));
                        g2.draw(new Line2D.Float(5.5f, 7.8f, 10.5f, 7.8f));
                        g2.draw(new Line2D.Float(5.5f, 10.8f, 9.5f, 10.8f));
                    }
                    case REFRESH -> {
                        g2.draw(new Arc2D.Float(2.5f, 2.5f, 11f, 11f, 35f, 290f, Arc2D.OPEN));
                        Path2D arrow = new Path2D.Float();
                        arrow.moveTo(11f, 1.8f);
                        arrow.lineTo(13.8f, 4.5f);
                        arrow.lineTo(10.5f, 5.2f);
                        g2.draw(arrow);
                    }
                    case SHIELD -> {
                        Path2D s = new Path2D.Float();
                        s.moveTo(8f, 1.5f);
                        s.lineTo(13.5f, 3.8f);
                        s.lineTo(13.5f, 8.2f);
                        s.curveTo(13.5f, 11.5f, 10.8f, 13.5f, 8f, 14.5f);
                        s.curveTo(5.2f, 13.5f, 2.5f, 11.5f, 2.5f, 8.2f);
                        s.lineTo(2.5f, 3.8f);
                        s.closePath();
                        g2.draw(s);
                    }
                    case EYE -> {
                        Path2D eye = new Path2D.Float();
                        eye.moveTo(1.5f, 8f);
                        eye.quadTo(8f, 2.2f, 14.5f, 8f);
                        eye.quadTo(8f, 13.8f, 1.5f, 8f);
                        g2.draw(eye);
                        g2.drawOval(6, 6, 4, 4);
                    }
                    case CURSOR -> {
                        Path2D p = new Path2D.Float();
                        p.moveTo(3.5f, 2f);
                        p.lineTo(3.5f, 13f);
                        p.lineTo(6.5f, 10.2f);
                        p.lineTo(8.8f, 14f);
                        p.lineTo(10.5f, 13f);
                        p.lineTo(8.2f, 9.2f);
                        p.lineTo(12.2f, 9.2f);
                        p.closePath();
                        g2.draw(p);
                    }
                    case CAMERA -> {
                        g2.draw(new RoundRectangle2D.Float(1.5f, 4.2f, 13f, 9.5f, 2.5f, 2.5f));
                        g2.drawOval(5, 6, 5, 5);
                        g2.draw(new Line2D.Float(5.5f, 2.5f, 10.5f, 2.5f));
                    }
                    case FOLDER -> {
                        Path2D f = new Path2D.Float();
                        f.moveTo(1.5f, 4f);
                        f.lineTo(6f, 4f);
                        f.lineTo(7.5f, 5.8f);
                        f.lineTo(14.5f, 5.8f);
                        f.lineTo(14.5f, 13.5f);
                        f.lineTo(1.5f, 13.5f);
                        f.closePath();
                        g2.draw(f);
                    }
                    case SEND -> {
                        Path2D s = new Path2D.Float();
                        s.moveTo(2f, 7.5f);
                        s.lineTo(14f, 2f);
                        s.lineTo(10f, 14f);
                        s.lineTo(7.5f, 9.2f);
                        s.closePath();
                        g2.draw(s);
                    }
                    case CHAT -> {
                        Path2D c1 = new Path2D.Float();
                        c1.moveTo(2.5f, 3f);
                        c1.lineTo(13.5f, 3f);
                        c1.lineTo(13.5f, 10.5f);
                        c1.lineTo(6.5f, 10.5f);
                        c1.lineTo(3.5f, 13.5f);
                        c1.lineTo(3.5f, 10.5f);
                        c1.lineTo(2.5f, 10.5f);
                        c1.closePath();
                        g2.draw(c1);
                    }
                    case DISCONNECT -> {
                        g2.draw(new Arc2D.Float(2.5f, 3f, 11f, 11f, 125f, 290f, Arc2D.OPEN));
                        g2.draw(new Line2D.Float(8f, 1.5f, 8f, 7.5f));
                    }
                    case PAUSE -> {
                        g2.draw(new Line2D.Float(5.5f, 3f, 5.5f, 13f));
                        g2.draw(new Line2D.Float(10.5f, 3f, 10.5f, 13f));
                    }
                    case PLAY -> {
                        Path2D tri = new Path2D.Float();
                        tri.moveTo(4.5f, 3f);
                        tri.lineTo(12.5f, 8f);
                        tri.lineTo(4.5f, 13f);
                        tri.closePath();
                        g2.draw(tri);
                    }
                    case PHONE -> {
                        g2.draw(new RoundRectangle2D.Float(4f, 1.5f, 8f, 13f, 2.2f, 2.2f));
                        g2.draw(new Line2D.Float(6.8f, 3.3f, 9.2f, 3.3f));
                        g2.fillOval(7, 11, 2, 2);
                    }
                    case DATABASE -> {
                        g2.drawOval(2, 2, 12, 4);
                        Path2D body = new Path2D.Float();
                        body.moveTo(2f, 4f);
                        body.lineTo(2f, 12f);
                        body.quadTo(8f, 15.2f, 14f, 12f);
                        body.lineTo(14f, 4f);
                        g2.draw(body);
                        Path2D mid = new Path2D.Float();
                        mid.moveTo(2f, 8f);
                        mid.quadTo(8f, 11.2f, 14f, 8f);
                        g2.draw(mid);
                    }
                    case GLOBE -> {
                        g2.drawOval(2, 2, 12, 12);
                        g2.drawOval(5, 2, 6, 12);
                        g2.draw(new Line2D.Float(2.2f, 8f, 13.8f, 8f));
                    }
                    case PEN -> {
                        Path2D pen = new Path2D.Float();
                        pen.moveTo(11.2f, 2.2f);
                        pen.lineTo(13.8f, 4.8f);
                        pen.lineTo(5.6f, 13.0f);
                        pen.lineTo(2.2f, 13.8f);
                        pen.lineTo(3.0f, 10.4f);
                        pen.closePath();
                        g2.draw(pen);
                    }
                    case MONITOR -> {
                        g2.draw(new RoundRectangle2D.Float(1.5f, 2.2f, 13f, 8.8f, 2f, 2f));
                        g2.draw(new Line2D.Float(8f, 11f, 8f, 13.8f));
                        g2.draw(new Line2D.Float(5f, 13.8f, 11f, 13.8f));
                    }
                    case EYE_OFF -> {
                        Path2D eye = new Path2D.Float();
                        eye.moveTo(1.5f, 8f);
                        eye.quadTo(8f, 2.2f, 14.5f, 8f);
                        eye.quadTo(8f, 13.8f, 1.5f, 8f);
                        g2.draw(eye);
                        g2.draw(new Line2D.Float(2.5f, 2.5f, 13.5f, 13.5f));
                    }
                    case MIC -> {
                        g2.draw(new RoundRectangle2D.Float(5.5f, 1.5f, 5f, 8f, 4f, 4f));
                        g2.draw(new Arc2D.Float(3.2f, 4f, 9.6f, 8f, 180f, 180f, Arc2D.OPEN));
                        g2.draw(new Line2D.Float(8f, 12f, 8f, 14.5f));
                        g2.draw(new Line2D.Float(5.5f, 14.5f, 10.5f, 14.5f));
                    }
                    case USER_BOOK -> {
                        g2.draw(new RoundRectangle2D.Float(3f, 1.8f, 11f, 12.4f, 2.2f, 2.2f));
                        g2.draw(new Line2D.Float(1.5f, 5f, 3.6f, 5f));
                        g2.draw(new Line2D.Float(1.5f, 8f, 3.6f, 8f));
                        g2.draw(new Line2D.Float(1.5f, 11f, 3.6f, 11f));
                        g2.drawOval(6, 4, 5, 5);
                        g2.draw(new Arc2D.Float(5.3f, 9.2f, 6.4f, 5.2f, 0f, 180f, Arc2D.OPEN));
                    }
                    case LOCK -> {
                        g2.draw(new RoundRectangle2D.Float(3f, 7f, 10f, 7f, 2f, 2f));
                        g2.draw(new Arc2D.Float(5f, 2f, 6f, 7.5f, 0f, 180f, Arc2D.OPEN));
                        g2.fillOval(7, 9, 2, 2);
                    }
                    case USER -> {
                        g2.drawOval(5, 2, 6, 6);
                        g2.draw(new Arc2D.Float(2.5f, 8.8f, 11f, 7.2f, 0f, 180f, Arc2D.OPEN));
                    }
                    case LOGOUT -> {
                        Path2D door = new Path2D.Float();
                        door.moveTo(6.5f, 2.2f);
                        door.lineTo(2.8f, 2.2f);
                        door.lineTo(2.8f, 13.8f);
                        door.lineTo(6.5f, 13.8f);
                        g2.draw(door);
                        g2.draw(new Line2D.Float(6.2f, 8f, 13.5f, 8f));
                        g2.draw(new Line2D.Float(10.8f, 5.2f, 13.6f, 8f));
                        g2.draw(new Line2D.Float(10.8f, 10.8f, 13.6f, 8f));
                    }
                    case PLUS -> {
                        g2.draw(new Line2D.Float(8f, 3f, 8f, 13f));
                        g2.draw(new Line2D.Float(3f, 8f, 13f, 8f));
                    }
                    case EDIT -> {
                        g2.draw(new RoundRectangle2D.Float(2f, 3f, 11f, 11f, 2f, 2f));
                        g2.draw(new Line2D.Float(7.5f, 8.5f, 13.8f, 2.2f));
                    }
                    case TRASH -> {
                        g2.draw(new Line2D.Float(2.5f, 4.2f, 13.5f, 4.2f));
                        g2.draw(new RoundRectangle2D.Float(5.8f, 2f, 4.4f, 2.2f, 1f, 1f));
                        Path2D bin = new Path2D.Float();
                        bin.moveTo(4f, 4.2f);
                        bin.lineTo(4.7f, 13.8f);
                        bin.lineTo(11.3f, 13.8f);
                        bin.lineTo(12f, 4.2f);
                        g2.draw(bin);
                        g2.draw(new Line2D.Float(6.7f, 7f, 6.9f, 11.4f));
                        g2.draw(new Line2D.Float(9.3f, 7f, 9.1f, 11.4f));
                    }
                    case SEARCH -> {
                        g2.drawOval(2, 2, 9, 9);
                        g2.draw(new Line2D.Float(9.8f, 9.8f, 13.8f, 13.8f));
                    }
                    case SPARK -> {
                        Path2D star = new Path2D.Float();
                        star.moveTo(8f, 1.5f);
                        star.lineTo(9.8f, 6.2f);
                        star.lineTo(14.5f, 8f);
                        star.lineTo(9.8f, 9.8f);
                        star.lineTo(8f, 14.5f);
                        star.lineTo(6.2f, 9.8f);
                        star.lineTo(1.5f, 8f);
                        star.lineTo(6.2f, 6.2f);
                        star.closePath();
                        g2.draw(star);
                    }
                }
            } finally {
                g2.dispose();
            }
        }
    }
}
