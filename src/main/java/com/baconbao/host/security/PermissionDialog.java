package com.baconbao.host.security;

import com.baconbao.common.model.PermissionLevel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Frame;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * Always-on-top confirmation popup with a 30-second countdown allowing the Host owner
 * to grant {@link PermissionLevel#FULL_CONTROL}, {@link PermissionLevel#VIEW_ONLY}, or reject.
 */
public class PermissionDialog extends JDialog {

    public static final int COUNTDOWN_SECONDS = 30;

    public record Decision(boolean accepted, PermissionLevel grantedPermission, String reason) {
    }

    private final JLabel countdownLabel = new JLabel();
    private final Timer countdownTimer;
    private int remainingSeconds = COUNTDOWN_SECONDS;
    private Decision decision = new Decision(
            false, PermissionLevel.VIEW_ONLY, "Chủ máy từ chối / Hết thời gian");

    private PermissionDialog(Frame owner, String clientName) {
        super(owner, "Xác nhận kết nối điều khiển từ xa", true);
        setAlwaysOnTop(true);
        setResizable(false);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);

        String displayClient = (clientName == null || clientName.isBlank()) ? "Unknown Client" : clientName;

        JPanel content = new JPanel(new BorderLayout(12, 12));
        content.setBorder(BorderFactory.createEmptyBorder(16, 18, 14, 18));

        JLabel title = new JLabel("Thiết bị \"" + displayClient + "\" đang yêu cầu kết nối vào máy này");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 14f));
        content.add(title, BorderLayout.NORTH);

        countdownLabel.setFont(new Font(Font.MONOSPACED, Font.BOLD, 13));
        countdownLabel.setForeground(new Color(255, 183, 77));
        updateCountdownText();
        content.add(countdownLabel, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        JButton fullBtn = new JButton("Chấp nhận (Toàn quyền)");
        fullBtn.setBackground(new Color(46, 125, 50));
        fullBtn.setForeground(Color.WHITE);
        fullBtn.addActionListener(e -> choose(
                new Decision(true, PermissionLevel.FULL_CONTROL, "Accepted (Full Control)")));

        JButton viewBtn = new JButton("Chỉ cho xem (View-Only)");
        viewBtn.setBackground(new Color(245, 124, 0));
        viewBtn.setForeground(Color.WHITE);
        viewBtn.addActionListener(e -> choose(
                new Decision(true, PermissionLevel.VIEW_ONLY, "Accepted (View-Only)")));

        JButton rejectBtn = new JButton("Từ chối");
        rejectBtn.setBackground(new Color(183, 28, 28));
        rejectBtn.setForeground(Color.WHITE);
        rejectBtn.addActionListener(e -> choose(
                new Decision(false, PermissionLevel.VIEW_ONLY, "Chủ máy từ chối")));

        buttons.add(fullBtn);
        buttons.add(viewBtn);
        buttons.add(rejectBtn);
        content.add(buttons, BorderLayout.SOUTH);

        setContentPane(content);
        pack();
        setLocationRelativeTo(owner);

        countdownTimer = new Timer(1_000, e -> {
            remainingSeconds--;
            if (remainingSeconds <= 0) {
                choose(new Decision(false, PermissionLevel.VIEW_ONLY, "Hết thời gian xác nhận (30s)"));
            } else {
                updateCountdownText();
            }
        });
        countdownTimer.start();

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                choose(new Decision(false, PermissionLevel.VIEW_ONLY, "Chủ máy từ chối"));
            }
        });
    }

    private void updateCountdownText() {
        countdownLabel.setText("Tự động từ chối sau: " + remainingSeconds + " giây");
    }

    private void choose(Decision result) {
        this.decision = result;
        countdownTimer.stop();
        dispose();
    }

    public static Decision prompt(Frame owner, String clientName) {
        if (SwingUtilities.isEventDispatchThread()) {
            PermissionDialog dialog = new PermissionDialog(owner, clientName);
            dialog.setVisible(true);
            return dialog.decision;
        }

        AtomicReference<Decision> ref = new AtomicReference<>(
                new Decision(false, PermissionLevel.VIEW_ONLY, "Chủ máy từ chối"));
        try {
            SwingUtilities.invokeAndWait(() -> {
                PermissionDialog dialog = new PermissionDialog(owner, clientName);
                dialog.setVisible(true);
                ref.set(dialog.decision);
            });
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (InvocationTargetException ignored) {
        }
        return ref.get();
    }
}
