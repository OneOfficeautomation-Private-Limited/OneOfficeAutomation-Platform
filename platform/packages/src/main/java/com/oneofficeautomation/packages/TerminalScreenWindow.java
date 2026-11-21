package com.oneofficeautomation.packages;

import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The live screen of a terminal session for attended runs (Show terminal): a read-only window with the host's screen
 * in a monospaced grid and the cursor, refreshed about every 300 ms while it changes. It never takes typing, does not
 * take the focus when it opens, and closing it leaves the session connected.
 */
final class TerminalScreenWindow {
    /** How often the screen is read for changes. */
    static final int REFRESH_MS = 300;

    private final JFrame frame;
    private final Grid grid;
    private final JLabel status;
    private final Supplier<TerminalPackage.Snapshot> source;
    private volatile boolean open = true;
    private TerminalPackage.Snapshot last;

    private TerminalScreenWindow(String title, Supplier<TerminalPackage.Snapshot> source, boolean onTop) {
        this.source = source;
        frame = new JFrame(title);
        frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        frame.setAutoRequestFocus(false);          // the program the agent works in keeps the keyboard
        frame.setAlwaysOnTop(onTop);
        grid = new Grid();
        status = new JLabel(" ");
        status.setFont(status.getFont().deriveFont(12f));
        status.setForeground(new Color(0x1F2933));
        status.setBorder(javax.swing.BorderFactory.createEmptyBorder(4, 8, 4, 8));
        JPanel content = new JPanel(new BorderLayout());
        content.setBackground(Color.WHITE);
        content.add(grid, BorderLayout.CENTER);
        content.add(status, BorderLayout.SOUTH);
        frame.setContentPane(content);
        frame.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosed(java.awt.event.WindowEvent e) { open = false; }
        });
    }

    /**
     * Opens the window and starts reading the screen on a background thread (never on the Swing thread, so a step that
     * waits for the host cannot freeze the window).
     */
    static TerminalScreenWindow open(String title, Supplier<TerminalPackage.Snapshot> source, boolean onTop) {
        TerminalScreenWindow[] made = new TerminalScreenWindow[1];
        try {
            SwingUtilities.invokeAndWait(() -> {
                TerminalScreenWindow w = new TerminalScreenWindow(title, source, onTop);
                w.show(safeRead(source));
                made[0] = w;
            });
        } catch (Exception e) {
            throw new IllegalStateException("The screen window could not open: " + e.getMessage(), e);
        }
        Thread t = new Thread(made[0]::refreshLoop, "ooa-terminal-screen");
        t.setDaemon(true);
        t.start();
        return made[0];
    }

    private void show(TerminalPackage.Snapshot first) {
        update(first);
        frame.pack();
        frame.setLocationByPlatform(true);
        frame.setVisible(true);
    }

    private void refreshLoop() {
        while (open) {
            try { Thread.sleep(REFRESH_MS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            if (!open) return;
            TerminalPackage.Snapshot s = safeRead(source);
            if (s.equals(last)) continue;
            last = s;
            SwingUtilities.invokeLater(() -> { if (open) update(s); });
            if (s.ended()) return;   // nothing more will change
        }
    }

    private static TerminalPackage.Snapshot safeRead(Supplier<TerminalPackage.Snapshot> source) {
        try { return source.get(); }
        catch (RuntimeException e) { return new TerminalPackage.Snapshot(List.of(), -1, -1, true); }
    }

    private void update(TerminalPackage.Snapshot s) {
        grid.set(grid(s.lines()), s.row(), s.column());
        status.setText(status(s));
    }

    /** Whether the window is still open (the person may close it). */
    boolean isOpen() { return open; }

    /** Brings the window back in front of others, without taking the focus. */
    void toFront() { SwingUtilities.invokeLater(() -> { if (open) { frame.setVisible(true); frame.toFront(); } }); }

    /** Closes the window; the session stays connected. */
    void close() {
        open = false;
        SwingUtilities.invokeLater(frame::dispose);
    }

    // ---- Helpers that need no desktop (unit-tested) ----

    /** The window title: the session name and the host. */
    static String title(String session, String host) {
        String s = session == null || session.isBlank() ? "terminal" : session.strip();
        return host == null || host.isBlank() ? s + " - Terminal" : s + " - " + host.strip();
    }

    /** The screen as a grid: every row as wide as the widest, control characters shown as blanks. */
    static List<String> grid(List<String> lines) {
        int width = 0;
        for (String l : lines) width = Math.max(width, l == null ? 0 : l.length());
        List<String> out = new ArrayList<>(lines.size());
        for (String l : lines) {
            StringBuilder b = new StringBuilder(width);
            String row = l == null ? "" : l;
            for (int i = 0; i < row.length(); i++) { char c = row.charAt(i); b.append(c < 32 || c == 127 ? ' ' : c); }
            while (b.length() < width) b.append(' ');
            out.add(b.toString());
        }
        return out;
    }

    /** The line under the screen: the cursor position (1-based), or that the host has closed the connection. */
    static String status(TerminalPackage.Snapshot s) {
        if (s.ended()) return "The host has closed the connection; this is the last screen.";
        if (s.row() < 0) return "Reading the screen...";
        return "Cursor at row " + (s.row() + 1) + ", column " + (s.column() + 1) + "  -  read only: the agent types, not this window";
    }

    /** The screen painted cell by cell, with the cursor as a block. */
    private static final class Grid extends JComponent {
        private static final Color BACK = new Color(0x0B1220), TEXT = new Color(0xE6EDF3), CURSOR = new Color(0xF5B841);
        private List<String> rows = List.of();
        private int row = -1, col = -1;

        Grid() {
            setFont(new Font(Font.MONOSPACED, Font.PLAIN, 14));
            setFocusable(false);
            setOpaque(true);
        }

        void set(List<String> rows, int row, int col) {
            boolean resize = rows.size() != this.rows.size() || (!rows.isEmpty() && !this.rows.isEmpty() && rows.get(0).length() != this.rows.get(0).length());
            this.rows = rows; this.row = row; this.col = col;
            if (resize) { revalidate(); Window w = SwingUtilities.getWindowAncestor(this); if (w != null) w.pack(); }
            repaint();
        }

        @Override public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            int cols = rows.isEmpty() ? 80 : Math.max(20, rows.get(0).length()), lines = rows.isEmpty() ? 24 : rows.size();
            return new Dimension(cols * fm.charWidth('M') + 16, lines * fm.getHeight() + 16);
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setColor(BACK);
            g2.fillRect(0, 0, getWidth(), getHeight());
            FontMetrics fm = g2.getFontMetrics(getFont());
            int cw = fm.charWidth('M'), ch = fm.getHeight(), x0 = 8, y0 = 8;
            for (int r = 0; r < rows.size(); r++) {
                String line = rows.get(r);
                int y = y0 + r * ch;
                if (r == row && col >= 0) {
                    g2.setColor(CURSOR);
                    g2.fillRect(x0 + col * cw, y, cw, ch);
                }
                g2.setColor(TEXT);
                for (int c = 0; c < line.length(); c++) {
                    char k = line.charAt(c);
                    if (k == ' ') continue;
                    g2.setColor(r == row && c == col ? BACK : TEXT);
                    g2.drawString(String.valueOf(k), x0 + c * cw, y + fm.getAscent());
                }
            }
            g2.dispose();
        }
    }
}
