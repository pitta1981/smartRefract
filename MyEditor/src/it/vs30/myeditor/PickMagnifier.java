package it.vs30.myeditor;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import javax.swing.JDialog;
import javax.swing.JPanel;

/**
 * Finestra non modale che fa da lente d'ingrandimento sulla vista tracce: mostra
 * ingrandita l'area attorno al cursore, con un mirino al centro, per posizionare
 * con precisione il picking. Non prende mai il focus, cosi' non interferisce con
 * i click sulla TraceView.
 * <p>
 * La lente non ingrandisce il bitmap della vista: delega il disegno a un
 * {@link LensPainter}, che ridisegna il segnale dai campioni a ogni ingrandimento.
 */
public class PickMagnifier extends JDialog {

    /** Disegna l'area della vista centrata in (cx, cy), in coordinate vista, ingrandita di zoom. */
    public interface LensPainter {
        void paintLens(Graphics2D g, double cx, double cy, double zoom, int w, int h);
    }

    private static final int[] ZOOM_LEVELS = {2, 3, 4, 6, 8, 12, 16};
    private static final int LENS_SIZE = 300;

    private final LensPanel lens = new LensPanel();
    private int zoomIndex = 2;
    private Runnable onClosed;

    public PickMagnifier(Window owner) {
        super(owner);
        setAlwaysOnTop(true);
        setFocusableWindowState(false);
        setDefaultCloseOperation(HIDE_ON_CLOSE);
        add(lens);
        pack();
        updateTitle();
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                notifyClosed();
            }
        });
        lens.addMouseWheelListener(e -> {
            int next = zoomIndex - e.getWheelRotation();
            zoomIndex = Math.max(0, Math.min(ZOOM_LEVELS.length - 1, next));
            updateTitle();
            lens.repaint();
        });
    }

    /** Callback invocata quando la lente viene chiusa dall'utente. */
    public void setOnClosed(Runnable onClosed) {
        this.onClosed = onClosed;
    }

    /** Da chiamare quando la lente viene nascosta senza passare dalla X della finestra. */
    public void notifyClosed() {
        if (onClosed != null) {
            onClosed.run();
        }
    }

    /** Chi disegna il contenuto della lente (null: lente vuota). */
    public void setPainter(LensPainter painter) {
        lens.painter = painter;
        lens.repaint();
    }

    /** Ridisegna la lente (la vista e' cambiata). */
    public void refresh() {
        lens.repaint();
    }

    /** Punto della TraceView su cui centrare la lente, con un'etichetta informativa opzionale. */
    public void setCenter(Point p, String info) {
        lens.center = p;
        lens.info = info;
        lens.repaint();
    }

    /** Svuota la lente (vista cambiata o chiusa). */
    public void clear() {
        lens.center = null;
        lens.info = null;
        lens.repaint();
    }

    private void updateTitle() {
        setTitle("Lente picking  x" + ZOOM_LEVELS[zoomIndex]);
    }

    private class LensPanel extends JPanel {

        volatile LensPainter painter;
        volatile Point center;
        volatile String info;

        LensPanel() {
            setPreferredSize(new Dimension(LENS_SIZE, LENS_SIZE));
            setBackground(Color.DARK_GRAY);
            setToolTipText("Rotella del mouse: cambia l'ingrandimento");
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            LensPainter lp = painter;
            Point c = center;
            int w = getWidth();
            int h = getHeight();
            if (lp == null || c == null) {
                return;
            }
            int zoom = ZOOM_LEVELS[zoomIndex];
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                Graphics2D gc = (Graphics2D) g2.create();
                try {
                    lp.paintLens(gc, c.x, c.y, zoom, w, h);
                } catch (Exception ex) {
                    System.err.println("Errore nel disegno della lente: " + ex);
                } finally {
                    gc.dispose();
                }

                // Mirino centrale con un vuoto al centro, per non coprire il punto da leggere
                int mx = w / 2;
                int my = h / 2;
                int gap = 6;
                g2.setStroke(new BasicStroke(1f));
                g2.setColor(new Color(255, 140, 0));
                g2.drawLine(0, my, mx - gap, my);
                g2.drawLine(mx + gap, my, w, my);
                g2.drawLine(mx, 0, mx, my - gap);
                g2.drawLine(mx, my + gap, mx, h);

                String text = info;
                if (text != null) {
                    g2.setFont(g2.getFont().deriveFont(Font.BOLD, 12f));
                    FontMetrics fm = g2.getFontMetrics();
                    int tw = fm.stringWidth(text) + 10;
                    g2.setColor(new Color(0, 0, 0, 170));
                    g2.fillRect(0, h - fm.getHeight() - 4, tw, fm.getHeight() + 4);
                    g2.setColor(Color.WHITE);
                    g2.drawString(text, 5, h - fm.getDescent() - 2);
                }
            } finally {
                g2.dispose();
            }
        }
    }
}
