/*
 * Copyright (c) 2009, 2024, Simone Pittaluga and/or its affiliates. All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions
 * are met:
 *
 *   - Redistributions of source code must retain the above copyright
 *     notice, this list of conditions and the following disclaimer.
 *
 *   - Redistributions in binary form must reproduce the above copyright
 *     notice, this list of conditions and the following disclaimer in the
 *     documentation and/or other materials provided with the distribution.
 *
 *   - Neither the name of Simone Pittaluga or the names of its
 *     contributors may be used to endorse or promote products derived
 *     from this software without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS
 * IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO,
 * THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED.  IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */

 /*
* TraceView.java
*
* Created on 28-mar-2011, 17.03.51
 */
package it.vs30.myeditor;

import it.vs30.geometryView.geometryViewerTopComponent;
import it.vs30.smartRefract.utils.ZoomTraceUtil;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.swing.SwingUtilities;
import org.myorg.myapi.APIObject;
import org.myorg.myapi.FirstBrakeList;
import org.myorg.myapi.Indagine;
import org.myorg.myapi.Trace;
//import org.myorg.myviewer.MyViewerTopComponent;
import org.openide.windows.TopComponent;
import org.openide.windows.WindowManager;

/**
 * Vista delle tracce sismiche di un tiro, usata per il picking dei primi arrivi.
 * <p>
 * Ogni traccia occupa una colonna (un "canale") larga {@link #channelWidth()}
 * pixel; il tempo cresce verso il basso. Il disegno avviene in tre strati:
 * <ol>
 * <li>heatmap colorata di sfondo, calcolata in background e messa in cache
 * ({@link #draw_seism_heatmap});</li>
 * <li>tracce in modalità wiggle con i lobi positivi riempiti
 * ({@link #drawSeism});</li>
 * <li>pick, dromocrone degli altri tiri, assi ed eventuale selezione.</li>
 * </ol>
 * <p>
 * Zoom: {@link #amplitudeGain} è il guadagno di ampiezza globale,
 * {@link #scaleX} la larghezza della vista rispetto al contenitore (vedi
 * {@link #resized}) e {@link #scaleY} l'allungamento dell'asse dei tempi. Il
 * primo click di zoom di ampiezza alza solo il guadagno, per mettere in
 * evidenza i primi arrivi senza allargare la vista; i successivi aumentano
 * insieme guadagno e larghezza (vedi {@link #zoomAmplitudeIn()}). Ogni traccia
 * ha inoltre un proprio fattore di zoom ({@link ZoomTraceUtil#zoom_factor}).
 * Qualunque sia il guadagno, una traccia non esce mai dal proprio canale: i
 * valori oltre il limite vengono tagliati.
 *
 * @author user
 */
public class TraceView extends javax.swing.JPanel {

    /**
     * Guadagno del primo click di zoom di ampiezza, applicato senza allargare la
     * vista: amplifica i primi arrivi, deboli rispetto al massimo della traccia,
     * tagliando i picchi piu' forti.
     */
    public static final double FIRST_CLICK_GAIN = 3.0;

    /** Fattore applicato dai click successivi, a guadagno e larghezza insieme. */
    public static final double AMPLITUDE_STEP = 1.2;

    /**
     * Fattore massimo sia per la larghezza della vista (click successivi al primo)
     * sia per lo zoom della singola traccia. Oltre, quasi tutti i campioni sono
     * tagliati e una vista cosi' larga diventa solo lenta.
     */
    public static final double MAX_AMPLITUDE_GAIN = 10.0;

    /**
     * Funzione per la palette viridis (5 punti, interpolazione lineare)
     */
    private Color viridis(double t) {
        float[][] viridis = {
            {68/255f, 1/255f, 84/255f},
            {59/255f, 82/255f, 139/255f},
            {33/255f, 145/255f, 140/255f},
            {94/255f, 201/255f, 98/255f},
            {253/255f, 231/255f, 37/255f}
        };
        t = Math.max(0, Math.min(1, t));
        int idx = (int)(t * (viridis.length-1));
        float[] c1 = viridis[idx];
        float[] c2 = viridis[Math.min(idx+1, viridis.length-1)];
        float f = (float)(t * (viridis.length-1) - idx);
        float r = c1[0] + f * (c2[0] - c1[0]);
        float g = c1[1] + f * (c2[1] - c1[1]);
        float b = c1[2] + f * (c2[2] - c1[2]);
        return new Color(r, g, b);
    }

    public APIObject obj = null;
    /** Fattore di allungamento dell'asse dei tempi (zoom verticale). */
    public int scaleY = 1;
    /**
     * Larghezza della vista rispetto al contenitore, tra 1 e
     * {@link #MAX_AMPLITUDE_GAIN}. Va modificata con {@link #zoomAmplitudeIn()} e
     * {@link #resetAmplitude()}, che ridimensionano anche la vista.
     */
    public double scaleX = 1.0;
    /**
     * Guadagno di ampiezza globale: 1 al massimo della traccia, poi
     * {@link #FIRST_CLICK_GAIN} dopo il primo click e via via moltiplicato per
     * {@link #AMPLITUDE_STEP}. Si modifica con gli stessi metodi di {@link #scaleX}.
     */
    public double amplitudeGain = 1.0;
    /** Se vero, il click e il trascinamento del mouse modificano i pick. */
    private boolean unlocked = false;
    /** Margine orizzontale (pixel) prima del primo e dopo l'ultimo canale. */
    private int margine_X = 0;
    public boolean drawDromo = false;
    private Rule cView;
    private Rule rView;
    private boolean selectionMode;
    private int selected_trace = 0;

    // Cache della heatmap. Il calcolo di una heatmap richiede qualche secondo,
    // quindi avviene su un thread in background e il risultato viene conservato
    // per il tiro corrente e i due adiacenti, cosi' scorrendo i tiri e' gia' pronto.
    // La chiave comprende tiro, colore di sfondo e dimensioni della vista
    // (vedi heatmapKeyFor): una heatmap calcolata per altre dimensioni non vale.
    private static final int MAX_CACHED_HEATMAPS = 3;
    private final Map<String, BufferedImage> heatmapCache = new LinkedHashMap<String, BufferedImage>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, BufferedImage> eldest) {
            return size() > MAX_CACHED_HEATMAPS;
        }
    };
    private final Set<String> heatmapGenerationInProgress = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final ExecutorService heatmapExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "trace-heatmap-cache");
        thread.setDaemon(true);
        return thread;
    });
    // Ultima heatmap disegnata e le condizioni in cui e' stata calcolata; la usa
    // anche la lente per lo sfondo ingrandito.
    private BufferedImage cachedHeatmap = null;
    private int cachedWidth = -1;
    private int cachedHeight = -1;
    private boolean previousIsWhite = false;
    private int cachedTraceIndex = -1;

    /**
     * Reference to the documentEditor object
     */
    public DocumentEditor docEd;

    /**
     * Creates new form TraceView
     */
    public TraceView() {
        initComponents();
        // dlg_Trc = new JTraceDlg(this);
        setBackground(Color.BLACK);
    }

    public TraceView(APIObject Seismobj) {

        initComponents();
        obj = Seismobj;
        proj = obj.proj;
        // dlg_Trc = new JTraceDlg(this);
        setBackground(Color.BLACK);
        setForeground(Color.WHITE);
    }
    
    /**
     * Aggiorna l'oggetto su cui disegnare e ridisegna la vista.
     */
    public void setObj(APIObject newObj) {
        this.obj = newObj;
        this.proj = newObj.proj;
        // Assicurati che indice e tracce siano a posto
        if (obj.TraceGroup != null && !obj.TraceGroup.isEmpty()) {
            obj.fb = obj.TraceGroup.get(obj.trace_index);
            obj.tr = obj.fb.tr;
        }
        repaint();
    }

    @Override
    public void paintComponent(Graphics g) {

        super.paintComponent(g);

        BufferedImage im = (BufferedImage) this.createImage(this.getWidth(), this.getHeight());
        try {
            obj.fb = obj.TraceGroup.get(obj.trace_index);
        } catch (Exception ex) {
            System.err.println("LOG - No seismic data loaded " + ex.getMessage());
        }
        Graphics offg = im.getGraphics();
        this.is_white = obj.is_white;
        if (obj.is_white) {
            this.setBackground(Color.white);
            offg.setColor(Color.white);
        } else {
            this.setBackground(Color.black);
            offg.setColor(Color.black);
        }
        offg.fillRect(0, 0, this.getWidth(), this.getHeight());

        // Prima disegna heatmap, tracce, pick, assi...
        drawSeism(offg);
        drawPick(offg, this.getWidth(), this.getHeight());
        if (this.drawDromo) {
            draw_all_Pick(offg);
        }
        drawAssi(offg);

        // Poi disegna la selezione sopra tutto
        if (selectionMode) {
            try {
                // obj.tr e' null finche' non viene caricato un progetto: senza
                // questo try/catch un repaint in modalita' selezione prima del
                // caricamento dati genera una NullPointerException non gestita
                // ad ogni ridisegno, bloccando la vista tracce.
                this.drawMousePosition(offg, selected_trace);
                this.drawSelected(offg);
            } catch (Exception ex) {
                System.err.println("Errore in paintComponent (selezione): " + ex.getMessage());
            }
        }

        g.drawImage(im, 0, 0, this);

        if (magnifier != null && magnifier.isVisible()) {
            magnifier.refresh();
        }

        // TODO fix open project issue. The following code is a workaround
        TopComponent tc = WindowManager.getDefault().findTopComponent("MyViewerTopComponent");
        // Lookup tcLookup = tc.getLookup();
        /*
         * try {
         * ((MyViewerTopComponent) tc).gmview.setGeom(obj.fb.scoppio, obj.fb.spaz,
         * obj.fb.spaz_in, obj.tr.length);
         * ((MyViewerTopComponent) tc).active = obj;
         * ((MyViewerTopComponent) tc).gmview.invalidate();
         * ((MyViewerTopComponent) tc).gmview.repaint();
         * } catch (Exception ex) {
         * System.err.println("Errore in paintComponent: " + ex.getMessage());
         * }
         */
        geometryViewerTopComponent geomTC;
        tc = WindowManager.getDefault().findTopComponent("geometryViewerTopComponent");
        try {
            geomTC = (geometryViewerTopComponent) tc;
            geomTC.gmview.setGeom(this.obj.fb.scoppio, this.obj.fb.spaz, this.obj.fb.spaz_in, this.obj.tr.length);
            geomTC.gmview.repaint();
            geomTC.gmview.invalidate();
        } catch (Exception ex) {
            System.err.println("Errore in paintComponent: " + ex.getMessage());
        }

    }

    /**
     * This method is called from within the constructor to initialize the form.
     * WARNING: Do NOT modify this code. The content of this method is always
     * regenerated by the Form Editor.
     */
    @SuppressWarnings("unchecked")
    // <editor-fold defaultstate="collapsed" desc="Generated
    // Code">//GEN-BEGIN:initComponents
    private void initComponents() {

        addMouseListener(new java.awt.event.MouseAdapter() {
            public void mouseClicked(java.awt.event.MouseEvent evt) {
                formMouseClicked(evt);
            }

            public void mousePressed(java.awt.event.MouseEvent evt) {
                formMousePressed(evt);
            }
        });
        addMouseMotionListener(new java.awt.event.MouseMotionAdapter() {
            public void mouseDragged(java.awt.event.MouseEvent evt) {
                formMouseDragged(evt);
            }

            public void mouseMoved(java.awt.event.MouseEvent evt) {
                formMouseMoved(evt);
            }
        });

        javax.swing.GroupLayout layout = new javax.swing.GroupLayout(this);
        this.setLayout(layout);
        layout.setHorizontalGroup(
                layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                        .addGap(0, 413, Short.MAX_VALUE));
        layout.setVerticalGroup(
                layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                        .addGap(0, 300, Short.MAX_VALUE));
    }// </editor-fold>//GEN-END:initComponents

    private void formMouseMoved(java.awt.event.MouseEvent evt) {// GEN-FIRST:event_formMouseMoved
        updateMagnifier(evt);
        try {
            double stepCh = (this.getWidth() - (2 * margine_X)) / obj.tr.length;
            double stepT = (double) (this.getHeight()) / (double) (obj.tr[0].length);
            if (evt.getX() > margine_X && evt.getX() < (margine_X + (this.getWidth() - (2 * margine_X)))) {
                this.setToolTipText("Canale " + (int) ((evt.getX() - margine_X) / stepCh) + " tempo: "
                        + (int) (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval * 1000);
            }

            // this.setToolTipText(" " + (int) (evt.getX() / stepCh) + " " + (int)
            // (evt.getY() * (1 / stepT)) /** obj.tr[0].sampleInterval*/
            // + " v: " + obj.tr[(int) (evt.getX() / stepCh)].value[(int) (evt.getY() * (1 /
            // stepT))] + " dv: " + (obj.tr[(int) (evt.getX() / stepCh)].value[(int)
            // (evt.getY() * (1 / stepT)) + 1] - obj.tr[(int) (evt.getX() /
            // stepCh)].value[(int) (evt.getY() * (1 / stepT))]));
            if (selectionMode) {
                if (evt.getX() > margine_X && evt.getX() < (margine_X + (this.getWidth() - (2 * margine_X)))) {

                    // this.setToolTipText("Canale " + (int) ((evt.getX() - margine_X) / stepCh) + "
                    // tempo: " + (int) (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval *
                    // 1000);
                    // super.paintComponent(g);
                    selected_trace = (int) ((evt.getX() - margine_X) / stepCh);
                    this.repaint();
                    invalidate();

                }

            }

        } catch (Exception ex) {
        }
        /*
         * try {
         * AWTUtilities.setWindowOpacity(dlg_Trc, 0.5f);
         * } catch (Exception ex) {
         * }
         */

        // TODO add your handling code here:
    }// GEN-LAST:event_formMouseMoved

    public double undoFB = 0.0;
    public int undoCh = 0;
    public boolean is_white = false;

    private void formMouseClicked(java.awt.event.MouseEvent evt) {// GEN-FIRST:event_formMouseClicked
        /*
         * try { // System.currentTimeMillis(); double stepCh = this.getWidth()
         * / obj.tr.length; double stepT = (double) (this.getHeight()) /
         * (double) (obj.tr[0].length); this.setToolTipText(" " + (int)
         * (evt.getX() / stepCh) + " " + (int) (evt.getY() * (1 / stepT)) *
         * obj.tr[0].sampleInterval);
         *
         * undoFB = obj.fb.fb[(int) (evt.getX() / stepCh)].time / 1000; undoCh =
         * (int) (evt.getX() / stepCh); obj.tr[(int) (evt.getX() /
         * stepCh)].setPick((evt.getY() * (1 / stepT)) *
         * obj.tr[0].sampleInterval); obj.fb.setFB((int) (evt.getX() / stepCh),
         * (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval * 1000);
         * //obj.TraceGroup.remove(obj.trace_index);
         * obj.TraceGroup.set(obj.trace_index, obj.fb); obj.proj.stesa =
         * obj.TraceGroup; } catch (Exception ex) { System.out.println("" + ex);
         * } //dlg_Trc.setProj(proj); this.repaint(); this.invalidate(); double
         * screenH =
         * java.awt.Toolkit.getDefaultToolkit().getScreenSize().getHeight(); int
         * delta = (int) ((screenH - evt.getYOnScreen()) - dlg_Trc.getHeight())
         * / 3; dlg_Trc.setLocation(evt.getXOnScreen() - (dlg_Trc.getWidth() /
         * 2), evt.getYOnScreen() + delta); //dlg_Trc.setOpacity(0.5f); try {
         * AWTUtilities.setWindowOpacity(dlg_Trc, 0.5f); } catch (Exception ex)
         * { } dlg_Trc.setVisible(true);
         */
        // TODO add your handling code here:
        // obj.tr e' null finche' non viene caricato un progetto: a differenza di
        // formMouseMoved/formMousePressed/formMouseDragged, questo handler non era
        // protetto e generava una NullPointerException non gestita ad ogni click
        // in modalita' selezione prima del caricamento dati.
        try {
            double stepCh = (this.getWidth() - (2 * margine_X)) / obj.tr.length;

            if (selectionMode) {
                if (evt.getX() > margine_X && evt.getX() < (margine_X + (this.getWidth() - (2 * margine_X)))) {

                    // this.setToolTipText("Canale " + (int) ((evt.getX() - margine_X) / stepCh) + "
                    // tempo: " + (int) (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval *
                    // 1000);
                    // super.paintComponent(g);
                    selected_trace = (int) ((evt.getX() - margine_X) / stepCh);
                    obj.TraceGroup.get(obj.trace_index).zoomTr[selected_trace].is_selected = !obj.TraceGroup
                            .get(obj.trace_index).zoomTr[selected_trace].is_selected;
                    this.repaint();
                    invalidate();

                }

            }
        } catch (Exception ex) {
        }

    }// GEN-LAST:event_formMouseClicked

    long time = 0;

    private void formMousePressed(java.awt.event.MouseEvent evt) {// GEN-FIRST:event_formMousePressed
        // TODO add your handling code here:
        time = 0;
        time = System.currentTimeMillis();
        updateMagnifier(evt);

        if (this.unlocked) {
            try {
                // System.currentTimeMillis();
                double stepCh = (this.getWidth() - (2 * margine_X)) / obj.tr.length;
                double stepT = (double) (this.getHeight()) / (double) (obj.tr[0].length);
                this.setToolTipText(" " + (int) (evt.getX() / stepCh) + " "
                        + (int) (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval);

                if (evt.getX() > margine_X && evt.getX() < (margine_X + (this.getWidth() - (2 * margine_X)))) {
                    int ch = (int) ((evt.getX() - margine_X) / stepCh);

                    this.setToolTipText(" " + ch + " " + (int) (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval);

                    undoFB = obj.fb.fb[ch].time / 1000;
                    undoCh = ch;
                    obj.tr[ch].setPick((evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval);
                    obj.fb.setFB(ch, (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval * 1000);
                    docEd.modify();
                }

                // obj.TraceGroup.remove(obj.trace_index);
                obj.TraceGroup.set(obj.trace_index, obj.fb);
                obj.proj.stesa = obj.TraceGroup;
                this.repaint();
                this.invalidate();
            } catch (Exception ex) {
                System.out.println("" + ex);
            }
        }
    }// GEN-LAST:event_formMousePressed

    private void formMouseReleased(java.awt.event.MouseEvent evt) {// GEN-FIRST:event_formMouseReleased
        // TODO add your handling code here:
        long dt = System.currentTimeMillis() - time;
        if (!this.unlocked) {
            if (dt < 500) {

                double screenH = java.awt.Toolkit.getDefaultToolkit().getScreenSize().getHeight();
                // int delta = (int) ((screenH - evt.getYOnScreen()) - dlg_Trc.getHeight()) / 3;
                // dlg_Trc.setLocation(evt.getXOnScreen() - (dlg_Trc.getWidth() / 2),
                // evt.getYOnScreen() + delta);
                // dlg_Trc.setOpacity(0.5f);
                /*
                 * try {
                 * AWTUtilities.setWindowOpacity(dlg_Trc, 0.5f);
                 * } catch (Exception ex) {
                 * }
                 */
                // dlg_Trc.setVisible(true);

            } else {
                try {
                    // System.currentTimeMillis();
                    double stepCh = (this.getWidth() - (2 * margine_X)) / obj.tr.length;
                    double stepT = (double) (this.getHeight()) / (double) (obj.tr[0].length);
                    if (evt.getX() > margine_X && evt.getX() < (margine_X + (this.getWidth() - (2 * margine_X)))) {
                        int ch = (int) ((evt.getX() - margine_X) / stepCh);

                        this.setToolTipText(
                                " " + ch + " " + (int) (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval);

                        undoFB = obj.fb.fb[ch].time / 1000;
                        undoCh = ch;
                        obj.tr[ch].setPick((evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval);
                        obj.fb.setFB(ch, (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval * 1000);
                    }
                    // obj.TraceGroup.remove(obj.trace_index);
                    obj.TraceGroup.set(obj.trace_index, obj.fb);
                    obj.proj.stesa = obj.TraceGroup;

                    docEd.modify();

                } catch (Exception ex) {
                    System.out.println("" + ex);
                }

            }
        } else {
            try {
                // System.currentTimeMillis();
                double stepCh = (this.getWidth() - (2 * margine_X)) / obj.tr.length;
                double stepT = (double) (this.getHeight()) / (double) (obj.tr[0].length);
                this.setToolTipText(" " + (int) (evt.getX() / stepCh) + " "
                        + (int) (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval);

                if (evt.getX() > margine_X && evt.getX() < (margine_X + (this.getWidth() - (2 * margine_X)))) {
                    int ch = (int) ((evt.getX() - margine_X) / stepCh);

                    this.setToolTipText(" " + ch + " " + (int) (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval);

                    undoFB = obj.fb.fb[ch].time / 1000;
                    undoCh = ch;
                    obj.tr[ch].setPick((evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval);
                    obj.fb.setFB(ch, (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval * 1000);
                    docEd.modify();
                }

                // obj.TraceGroup.remove(obj.trace_index);
                obj.TraceGroup.set(obj.trace_index, obj.fb);
                obj.proj.stesa = obj.TraceGroup;
            } catch (Exception ex) {
                System.out.println("" + ex);
            }

        }

        // dlg_Trc.setProj(proj);
        this.repaint();
        this.invalidate();
        double screenH = java.awt.Toolkit.getDefaultToolkit().getScreenSize().getHeight();
        // int delta = (int) ((screenH - evt.getYOnScreen()) - dlg_Trc.getHeight()) / 3;
        // dlg_Trc.setLocation(evt.getXOnScreen() - (dlg_Trc.getWidth() / 2),
        // evt.getYOnScreen() + delta);
        // dlg_Trc.setOpacity(0.5f);
        /*
         * try {
         * AWTUtilities.setWindowOpacity(dlg_Trc, 0.5f);
         * } catch (Exception ex) {
         * }
         */
        // dlg_Trc.setVisible(true);

    }// GEN-LAST:event_formMouseReleased

    private void formMouseDragged(java.awt.event.MouseEvent evt) {// GEN-FIRST:event_formMouseDragged
        // TODO add your handling code here:
        updateMagnifier(evt);

        if (this.unlocked) {

            try {
                // System.currentTimeMillis();
                double stepCh = (this.getWidth() - (2 * margine_X)) / obj.tr.length;
                double stepT = (double) (this.getHeight()) / (double) (obj.tr[0].length);
                this.setToolTipText(" " + (int) (evt.getX() / stepCh) + " "
                        + (int) (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval);

                if (evt.getX() > margine_X && evt.getX() < (margine_X + (this.getWidth() - (2 * margine_X)))) {
                    int ch = (int) ((evt.getX() - margine_X) / stepCh);

                    this.setToolTipText(" " + ch + " " + (int) (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval);

                    undoFB = obj.fb.fb[ch].time / 1000;
                    undoCh = ch;
                    obj.tr[ch].setPick((evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval);
                    obj.fb.setFB(ch, (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval * 1000);
                    docEd.modify();
                }

                // obj.TraceGroup.remove(obj.trace_index);
                obj.TraceGroup.set(obj.trace_index, obj.fb);
                obj.proj.stesa = obj.TraceGroup;
            } catch (Exception ex) {
                System.out.println("" + ex);
            }

        }

        // dlg_Trc.setProj(proj);
        this.repaint();
        this.invalidate();
        double screenH = java.awt.Toolkit.getDefaultToolkit().getScreenSize().getHeight();
        // int delta = (int) ((screenH - evt.getYOnScreen()) - dlg_Trc.getHeight()) / 3;
        /*
         * dlg_Trc.setLocation(evt.getXOnScreen() - (dlg_Trc.getWidth() / 2),
         * evt.getYOnScreen() + delta);
         * //dlg_Trc.setOpacity(0.5f);
         * try {
         * AWTUtilities.setWindowOpacity(dlg_Trc, 0.5f);
         * } catch (Exception ex) {
         * }
         * dlg_Trc.setVisible(true);
         */

    }// GEN-LAST:event_formMouseDragged

    private void drawAssi(Graphics g) {
        try {
            if (obj.tr.length > 0) {

                if (!is_white) {
                    this.setForeground(Color.white);
                } else {
                    this.setForeground(Color.black);
                }

                Graphics2D g2 = (Graphics2D) g;
                final BasicStroke asse = new BasicStroke(0.0f);
                g2.setStroke(asse);

                if (!is_white) {
                    g2.setColor(Color.WHITE);
                } else {
                    g2.setColor(Color.BLACK);
                }
                int j = 0;
                double maxV = obj.tr[j].getMaxValue();
                double stepT = (double) (this.getHeight()) / (double) (obj.tr[0].length);

                double max = obj.tr[0].sampleInterval * 1000 * obj.tr[0].length;
                this.rView.isWhite(is_white);
                this.rView.setVertInterv(stepT * obj.tr[0].sampleInterval * 1000, obj.tr[0].length,
                        obj.tr[0].sampleInterval);

                this.rView.invalidate();
                this.rView.repaint();
                // this.rView.invalidate();
                double stepCh = (this.getWidth() - 2 * margine_X) / obj.tr.length;
                double stepV = stepCh / maxV;

                ArrFB = obj.TraceGroup.get(0);

                this.cView.setHorPar(stepCh, ArrFB.spaz_in, ArrFB.spaz, obj.tr.length);
                this.cView.isWhite(is_white);
                this.cView.invalidate();
                this.cView.repaint();
                // int xshf = (int) (margine_X * 0.75);

                // g2.drawLine(0, 20, this.getWidth(), 20);
                // g2.drawLine((int) (margine_X * 0.75), 0, (int) (margine_X * 0.75),
                // this.getHeight());
                // " tempo: " + (int) (evt.getY() * (1 / stepT)) * obj.tr[0].sampleInterval *
                // 1000
                int majTic = 0, minTic = 0;

                // ystp = (ymax - (2 * 45) - 30) / max;
                double ystp = stepT;

                if (max / 10.0 < 1) {
                    majTic = 2;
                    minTic = 1;

                } else if (max / 10.0 < 2) {
                    majTic = 3;
                    minTic = 1;
                } else if (max / 10.0 < 4) {
                    majTic = 5;
                    minTic = 2;
                } else if (max / 10.0 < 10) {
                    majTic = 10;
                    minTic = 2;
                } else if (max / 10.0 < 30) {
                    majTic = 20;
                    minTic = 5;
                } else if (max / 10.0 < 50) {
                    majTic = 25;
                    minTic = 5;
                } else if (max / 10.0 >= 50) {
                    majTic = 30;
                    minTic = 10;
                }

                // g2.setColor(Color.white);
                if (obj.is_white) {
                    g2.setColor(Color.black);
                } else {
                    g2.setColor(Color.white);
                }

                g2.setFont(new Font("Dialog", Font.PLAIN, 12));
                // new Font("Dialog", Font.PLAIN, 12);

                FontMetrics fontMetrics = g2.getFontMetrics();

                int height = fontMetrics.getHeight();

                /*
                 * for (int i = 0; i < max; i = i + minTic) {
                 * if (i % majTic == 0) {
                 * int x1 = (int) xshf;
                 * 
                 * int y1 = (int) (i * stepT / obj.tr[0].sampleInterval) / 1000;
                 * 
                 * int x2 = (int) xshf - 8;
                 * int y2 = (int) (i * stepT / obj.tr[0].sampleInterval) / 1000;
                 * 
                 * g2.drawLine(x1, y1, x2, y2);
                 * 
                 * 
                 * int width = fontMetrics.stringWidth("" + (i));
                 * 
                 * g2.drawString("" + (i), (int) x2 - width, y2 + (height / 3));
                 * 
                 * } else {
                 * 
                 * int x1 = (int) xshf;
                 * 
                 * int y1 = (int) (i * stepT / obj.tr[0].sampleInterval) / 1000;
                 * 
                 * int x2 = (int) xshf - 5;
                 * int y2 = (int) (i * stepT / obj.tr[0].sampleInterval) / 1000;
                 * 
                 * g2.drawLine(x1, y1, x2, y2);
                 * 
                 * // g2.drawLine((int) (xshf * 0.75), ymax - (int) (i * ystp + (margUp *
                 * ymax)), (int) (xshf * 0.65), ymax - (int) (i * ystp + (margUp * ymax)));
                 * // g2.drawLine((int) (xmax - xshf * 0.75), ymax - (int) (i * ystp + (margUp *
                 * ymax)), (int) (xmax - xshf * 0.65), ymax - (int) (i * ystp + (margUp *
                 * ymax)));
                 * }
                 * }
                 */
            }
        } catch (Exception ex) {
            System.err.println("" + ex.getMessage());
        }

    }

    private void drawPick(Graphics g, int w, int h) {
        try {
            if (obj.tr.length > 0) {

                Graphics2D g2 = (Graphics2D) g;

                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

                for (int j = 0; j < obj.tr.length; j++) {
                    double maxV = obj.tr[j].getMaxValue();
                    double stepT = (double) (h) / (double) (obj.tr[0].length);
                    double stepCh = (w - 2 * margine_X) / obj.tr.length;
                    double stepV = stepCh / maxV;
                    int x1 = (int) ((((j) * stepCh) + stepCh / 2) - stepCh / 3) + margine_X;
                    int y1 = (int) (obj.fb.fb[j].time * stepT / obj.tr[0].sampleInterval) / 1000;

                    int x2 = (int) ((((j) * stepCh) + stepCh / 2) + stepCh / 3) + margine_X;
                    int y2 = (int) (obj.fb.fb[j].time * stepT / obj.tr[0].sampleInterval) / 1000;
                    if (obj.fb.fb[j].enabled) {
                        g2.setColor(Color.red);

                        g2.drawLine(x1, y1, x2, y2);
                    } else {
                        g2.setColor(Color.DARK_GRAY);

                        g2.drawLine(x1, y1, x2, y2);
                        drawDisabled(g2, w, h, x1, x2);
                    }

                }
            }
        } catch (Exception e) {
        }
    }

    /**
     * Larghezza in pixel di un canale. La divisione e' intera di proposito: le
     * stesse formule sono usate dal picking e dalla lente, e posizioni e canali
     * devono coincidere al pixel.
     */
    private double channelWidth() {
        return (this.getWidth() - 2 * margine_X) / obj.tr.length;
    }

    /**
     * Livello di taglio di una traccia, nella sua unita' di misura: i valori che
     * lo superano (in valore assoluto, dopo il fattore di zoom della traccia)
     * vengono disegnati a mezzo canale dall'asse. Al guadagno 1 coincide con il
     * massimo della traccia, quindi nulla viene tagliato; a ogni aumento del
     * guadagno si abbassa nella stessa proporzione.
     *
     * @return il livello di taglio, oppure 0 per una traccia piatta
     */
    private double clipLevel(Trace t) {
        double level = (t.getMaxValue() - t.media) / this.amplitudeGain;
        return level > 0 ? level : 0;
    }

    /**
     * Spostamento orizzontale, in pixel dall'asse della traccia, con cui si
     * disegna il campione {@code v}. E' proporzionale al valore (tolta la media
     * della traccia) e non supera mai mezzo canale, cosi' tracce vicine non si
     * sovrappongono anche con guadagni alti.
     *
     * @param v      valore del campione
     * @param media  valore medio della traccia, che corrisponde all'asse
     * @param zf     fattore di zoom della singola traccia
     * @param clip   livello di taglio ({@link #clipLevel}), maggiore di zero
     * @param stepCh larghezza del canale in pixel
     */
    private static double traceOffset(double v, double media, double zf, double clip, double stepCh) {
        double d = (v - media) * zf;
        if (Math.abs(d) > clip) {
            d = Math.copySign(clip, d);
        }
        return 0.5 * stepCh * d / clip;
    }

    /** Fattore di zoom della traccia j del tiro corrente (1 se non disponibile). */
    private double traceZoom(ZoomTraceUtil[] zu, int j) {
        return (zu != null && j < zu.length && zu[j] != null) ? zu[j].zoom_factor : 1.0;
    }

    /**
     * Disegna la heatmap di sfondo e, sopra, le tracce del tiro corrente in
     * modalita' wiggle: la curva di ogni traccia attorno al proprio asse
     * verticale, con i lobi positivi (a destra dell'asse) riempiti.
     */
    private void drawSeism(Graphics g) {
        if (obj == null || obj.tr == null || obj.tr.length == 0 || obj.tr[0].length < 2) {
            return;
        }
        Graphics2D g2 = (Graphics2D) g;
        draw_seism_heatmap(g2);

        final int nTr = obj.tr.length;
        final int nSamp = obj.tr[0].length;
        final int h = this.getHeight();
        final double stepT = (double) h / (double) nSamp;
        final double stepCh = channelWidth();
        final Color axisColor = is_white ? Color.DARK_GRAY : Color.LIGHT_GRAY;
        final Color lineColor = is_white ? Color.BLACK : Color.WHITE;
        final Color fillColor = is_white ? Color.DARK_GRAY : Color.LIGHT_GRAY;

        ZoomTraceUtil[] zu = null;
        if (obj.TraceGroup != null && obj.trace_index >= 0 && obj.trace_index < obj.TraceGroup.size()) {
            zu = obj.TraceGroup.get(obj.trace_index).zoomTr;
        }

        Object oldAntialias = g2.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        Shape oldClip = g2.getClip();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setStroke(new BasicStroke(1f));

        for (int j = 0; j < nTr; j++) {
            Trace t = obj.tr[j];
            double axisX = j * stepCh + stepCh / 2 + margine_X;

            // Asse della traccia
            g2.setColor(axisColor);
            g2.draw(new Line2D.Double(axisX, 0, axisX, h));

            double clip = clipLevel(t);
            int n = Math.min(t.value.length, nSamp);
            if (clip <= 0 || n < 2) {
                continue; // traccia piatta o vuota: resta solo l'asse
            }
            double zf = traceZoom(zu, j);

            // Curva della traccia, un vertice per campione
            Path2D.Double curve = new Path2D.Double();
            for (int i = 0; i < n; i++) {
                double x = axisX + traceOffset(t.value[i], t.media, zf, clip, stepCh);
                double y = i * stepT;
                if (i == 0) {
                    curve.moveTo(x, y);
                } else {
                    curve.lineTo(x, y);
                }
            }

            // Lobi positivi: la curva chiusa sull'asse, riempita solo nella
            // striscia a destra dell'asse (larga mezzo canale, quanto la curva)
            Path2D.Double lobes = new Path2D.Double(curve);
            lobes.lineTo(axisX, (n - 1) * stepT);
            lobes.lineTo(axisX, 0);
            lobes.closePath();
            g2.setClip(oldClip);
            g2.clip(new Rectangle2D.Double(axisX, 0, stepCh / 2 + 1, h));
            g2.setColor(fillColor);
            g2.fill(lobes);
            g2.setClip(oldClip);

            g2.setColor(lineColor);
            g2.draw(curve);
        }

        g2.setClip(oldClip);
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldAntialias);
    }

    /**
     * Un click di zoom di ampiezza.
     * <ul>
     * <li>Primo click: il guadagno passa a {@link #FIRST_CLICK_GAIN} e la vista
     * resta larga com'e', per mettere in evidenza i primi arrivi.</li>
     * <li>Click successivi: guadagno e larghezza della vista crescono insieme di
     * {@link #AMPLITUDE_STEP}, finche' la larghezza arriva a
     * {@link #MAX_AMPLITUDE_GAIN}; oltre, il click non ha effetto.</li>
     * </ul>
     */
    public void zoomAmplitudeIn() {
        if (amplitudeGain < FIRST_CLICK_GAIN) {
            amplitudeGain = FIRST_CLICK_GAIN;
            repaint(); // stesse dimensioni: la heatmap in cache resta valida
            return;
        }
        double newScale = Math.min(MAX_AMPLITUDE_GAIN, scaleX * AMPLITUDE_STEP);
        if (newScale <= scaleX) {
            return; // larghezza massima raggiunta
        }
        amplitudeGain *= newScale / scaleX;
        scaleX = newScale;
        resized(getWidth(), getHeight());
        repaint();
    }

    /** Riporta a 1 guadagno di ampiezza e larghezza della vista. */
    public void resetAmplitude() {
        amplitudeGain = 1.0;
        scaleX = 1.0;
        resized(getWidth(), getHeight());
        repaint();
    }

    /**
     * Moltiplica per {@code factor} il fattore di zoom delle tracce selezionate
     * del tiro corrente, entro [1/{@link #MAX_AMPLITUDE_GAIN},
     * {@link #MAX_AMPLITUDE_GAIN}].
     */
    public void zoomSelectedTraces(double factor) {
        if (obj == null || obj.TraceGroup == null || obj.trace_index < 0
                || obj.trace_index >= obj.TraceGroup.size()) {
            return;
        }
        ZoomTraceUtil[] zu = obj.TraceGroup.get(obj.trace_index).zoomTr;
        if (zu == null) {
            return;
        }
        for (ZoomTraceUtil z : zu) {
            if (z != null && z.is_selected) {
                z.zoom_factor = Math.max(1.0 / MAX_AMPLITUDE_GAIN,
                        Math.min(MAX_AMPLITUDE_GAIN, z.zoom_factor * factor));
            }
        }
        repaint();
    }

    /** Chiave della cache: tiro, colore di sfondo e dimensioni della vista. */
    private String heatmapKeyFor(int traceIndex) {
        return traceIndex + ":" + (is_white ? "white" : "black") + ":" + getWidth() + "x" + getHeight();
    }

    /**
     * Avvia in background il calcolo delle heatmap mancanti per il tiro corrente
     * e per i due adiacenti. Quando quella del tiro corrente e' pronta, la vista
     * viene ridisegnata.
     */
    private void scheduleAdjacentHeatmaps() {
        if (obj == null || obj.TraceGroup == null || obj.TraceGroup.isEmpty() || obj.tr == null || obj.tr.length == 0) {
            return;
        }

        int currentTrace = Math.max(0, Math.min(obj.trace_index, obj.TraceGroup.size() - 1));
        int[] traceIndexes = {
            Math.max(0, currentTrace - 1),
            currentTrace,
            Math.min(obj.TraceGroup.size() - 1, currentTrace + 1)
        };

        for (int traceIndex : traceIndexes) {
            if (traceIndex < 0 || traceIndex >= obj.TraceGroup.size()) {
                continue;
            }

            final int targetIndex = traceIndex;
            final String key = heatmapKeyFor(targetIndex);
            if (heatmapCache.containsKey(key) || !heatmapGenerationInProgress.add(key)) {
                continue;
            }

            final APIObject snapshot = obj;
            final int width = getWidth();
            final int height = getHeight();
            final boolean whiteMode = is_white;
            heatmapExecutor.submit(() -> {
                try {
                    // durante un resize si accodano piu' dimensioni: calcola solo quella attuale
                    if (width != getWidth() || height != getHeight()) {
                        return;
                    }
                    BufferedImage rendered = buildHeatmapImage(snapshot, targetIndex, width, height, whiteMode);
                    if (rendered != null) {
                        synchronized (heatmapCache) {
                            heatmapCache.put(key, rendered);
                        }
                        if (snapshot == obj && targetIndex == obj.trace_index && whiteMode == is_white) {
                            SwingUtilities.invokeLater(() -> {
                                cachedHeatmap = rendered;
                                cachedWidth = width;
                                cachedHeight = height;
                                cachedTraceIndex = targetIndex;
                                repaint();
                            });
                        }
                    }
                } finally {
                    heatmapGenerationInProgress.remove(key);
                }
            });
        }
    }

    /**
     * Calcola la heatmap di un tiro: ogni pixel ha il colore (palette viridis) del
     * valore interpolato con pesi inversi al quadrato della distanza dai campioni
     * vicini delle due tracce che lo circondano. Le tracce sono normalizzate sul
     * proprio massimo, quindi la heatmap non dipende dal guadagno di ampiezza.
     * Gira su un thread in background: legge solo i dati, non lo stato della vista.
     *
     * @return l'immagine, oppure null se i dati o le dimensioni non lo permettono
     */
    private BufferedImage buildHeatmapImage(APIObject targetObj, int traceIndex, int w, int h, boolean whiteMode) {
        if (targetObj == null || targetObj.TraceGroup == null || targetObj.TraceGroup.isEmpty() || traceIndex < 0 || traceIndex >= targetObj.TraceGroup.size()) {
            return null;
        }

        if (w <= 0 || h <= 0) {
            return null;
        }

        FirstBrakeList targetGroup = targetObj.TraceGroup.get(traceIndex);
        Trace[] targetTraces = targetGroup != null ? targetGroup.tr : targetObj.tr;
        if (targetTraces == null || targetTraces.length == 0) {
            return null;
        }

        BufferedImage heatmapImage = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D heatmapG2 = heatmapImage.createGraphics();
        heatmapG2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);

        double stepT = (double) h / (double) targetTraces[0].length;
        double stepCh = (double) (w - 2 * margine_X) / (double) targetTraces.length;
        if (stepCh <= 0.0 || Double.isNaN(stepCh) || Double.isInfinite(stepCh)) {
            heatmapG2.dispose();
            return null;
        }

        List<List<double[]>> tracePoints = new ArrayList<>();
        for (int j = 0; j < targetTraces.length; j++) {
            double maxV = targetTraces[j].getMaxValue() - targetTraces[j].media;
            if (maxV <= 0.0) {
                maxV = 1.0;
            }
            List<double[]> points = new ArrayList<>();
            for (int i = 0; i < targetTraces[j].value.length; i++) {
                double x = (stepCh / 2.0) + (j * stepCh) + margine_X;
                double y = i * stepT;
                double value = targetTraces[j].value[i] / maxV;
                points.add(new double[]{x, y, value});
            }
            tracePoints.add(points);
        }

        // Estremi dei valori normalizzati, per la scala dei colori.
        // (Double.MIN_VALUE e' il piu' piccolo numero positivo, non il piu' negativo.)
        double minVal = Double.MAX_VALUE;
        double maxVal = -Double.MAX_VALUE;
        for (List<double[]> pts : tracePoints) {
            for (double[] point : pts) {
                if (point[2] < minVal) minVal = point[2];
                if (point[2] > maxVal) maxVal = point[2];
            }
        }
        if (maxVal <= minVal) {
            maxVal = minVal + 1.0;
        }

        for (int xPixel = 0; xPixel < w; xPixel++) {
            for (int yPixel = 0; yPixel < h; yPixel++) {
                int traceIndexForPixel = (int) ((xPixel - (stepCh / 2.0)) / stepCh);
                int yIndex = (int) (yPixel / stepT);
                List<double[]> nearestNeighbors = new ArrayList<>();
                for (int i = -15; i <= 15; i++) {
                    int index = yIndex + i;
                    if (traceIndexForPixel >= 0 && traceIndexForPixel < tracePoints.size() && index >= 0 && index < tracePoints.get(traceIndexForPixel).size()) {
                        nearestNeighbors.add(tracePoints.get(traceIndexForPixel).get(index));
                    }
                    int nextTraceIndex = traceIndexForPixel + 1;
                    if (nextTraceIndex >= 0 && nextTraceIndex < tracePoints.size() && index >= 0 && index < tracePoints.get(nextTraceIndex).size()) {
                        nearestNeighbors.add(tracePoints.get(nextTraceIndex).get(index));
                    }
                }

                if (nearestNeighbors.isEmpty()) {
                    heatmapG2.setColor(whiteMode ? Color.WHITE : Color.BLACK);
                    heatmapG2.fillRect(xPixel, yPixel, 1, 1);
                    continue;
                }

                double interpValue = 0.0;
                double weightSum = 0.0;
                double power = 2.0;
                for (double[] point : nearestNeighbors) {
                    double dx = xPixel - point[0];
                    double dy = yPixel - point[1];
                    double distance = Math.sqrt(dx * dx + dy * dy) + 1e-6;
                    double weight = 1.0 / Math.pow(distance, power);
                    interpValue += point[2] * weight;
                    weightSum += weight;
                }
                interpValue /= weightSum;
                float normalized = (float) ((interpValue - minVal) / (maxVal - minVal));
                normalized = Math.max(0f, Math.min(1f, normalized));
                Color color = viridis((double) normalized);
                if (whiteMode) {
                    color = brightenDesaturate(color, 0.6f);
                } else {
                    color = new Color(color.getRed(), color.getGreen(), color.getBlue(), 130);
                }
                heatmapG2.setColor(color);
                heatmapG2.fillRect(xPixel, yPixel, 1, 1);
            }
        }

        heatmapG2.dispose();
        return heatmapImage;
    }

    /**
     * Disegna la heatmap colorata del tiro corrente. Se non e' ancora pronta per le
     * dimensioni attuali, ne avvia il calcolo e intanto mostra quella di un tiro
     * adiacente con le stesse dimensioni, oppure lo sfondo pieno. La palette viridis
     * e' adattata allo sfondo: piu' chiara e meno satura su bianco, semitrasparente
     * su nero.
     */
    void draw_seism_heatmap(Graphics g) {
        if (obj == null || obj.tr == null || obj.tr.length <= 0) {
            return;
        }

        int w = this.getWidth();
        int h = this.getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }

        scheduleAdjacentHeatmaps();

        String currentKey = heatmapKeyFor(obj.trace_index);
        BufferedImage currentHeatmap = heatmapCache.get(currentKey);
        if (currentHeatmap != null && currentHeatmap.getWidth() == w && currentHeatmap.getHeight() == h) {
            cachedHeatmap = currentHeatmap;
            cachedWidth = w;
            cachedHeight = h;
            cachedTraceIndex = obj.trace_index;
            previousIsWhite = is_white;
            g.drawImage(currentHeatmap, 0, 0, null);
            return;
        }

        if (cachedHeatmap != null && cachedWidth == w && cachedHeight == h && cachedTraceIndex == obj.trace_index && previousIsWhite == is_white) {
            g.drawImage(cachedHeatmap, 0, 0, null);
            return;
        }

        for (int adjacentIndex : new int[]{Math.max(0, obj.trace_index - 1), Math.min(obj.TraceGroup.size() - 1, obj.trace_index + 1)}) {
            String adjacentKey = heatmapKeyFor(adjacentIndex);
            BufferedImage adjacentHeatmap = heatmapCache.get(adjacentKey);
            if (adjacentHeatmap != null && adjacentHeatmap.getWidth() == w && adjacentHeatmap.getHeight() == h) {
                cachedHeatmap = adjacentHeatmap;
                cachedWidth = w;
                cachedHeight = h;
                cachedTraceIndex = adjacentIndex;
                previousIsWhite = is_white;
                g.drawImage(adjacentHeatmap, 0, 0, null);
                return;
            }
        }

        g.setColor(is_white ? Color.WHITE : Color.BLACK);
        g.fillRect(0, 0, w, h);
    }

    /**
     * Rende un colore più chiaro e meno saturo (verso il bianco)
     */
    private Color brightenDesaturate(Color color, float amount) {
    // Utility: schiarisce e desatura un colore (verso il bianco)
    float[] hsb = Color.RGBtoHSB(color.getRed(), color.getGreen(), color.getBlue(), null);
    hsb[1] = Math.max(0f, hsb[1] * (1f - amount)); // desatura
    hsb[2] = Math.min(1f, hsb[2] + amount * (1f - hsb[2])); // schiarisce
    return Color.getHSBColor(hsb[0], hsb[1], hsb[2]);
    }

    /**
     * Aumenta la saturazione di un colore
     */
    private Color saturate(Color color, float factor) {
    // Utility: aumenta la saturazione di un colore
    float[] hsb = Color.RGBtoHSB(color.getRed(), color.getGreen(), color.getBlue(), null);
    hsb[1] = Math.min(1f, hsb[1] * factor);
    return Color.getHSBColor(hsb[0], hsb[1], hsb[2]);
    }

    /**
     * Adatta la vista allo spazio del contenitore: la larghezza e' moltiplicata
     * per il guadagno di ampiezza e l'altezza per lo zoom dei tempi, cosi' la
     * vista si allarga zoomando e si scorre nel pannello. I parametri sono
     * ignorati: le dimensioni di riferimento sono quelle del contenitore.
     */
    public void resized(int w, int h) {
        if (this.getParent() == null) {
            return; // non ancora inserita nell'interfaccia
        }
        w = this.getParent().getWidth();
        h = this.getParent().getHeight();

        this.setPreferredSize(new Dimension((int) (w * scaleX), h * scaleY));
        rView.setPreferredHeight(h * scaleY);
        cView.setPreferredWidth((int) (w * scaleX));
        this.setSize(new Dimension((int) (w * scaleX), h * scaleY));
        this.invalidate();
    }

    public void undo() {
        obj.tr[undoCh].setPick(undoFB);
        obj.fb.setFB(undoCh, undoFB * 1000);
        // obj.TraceGroup.remove(obj.trace_index);
        obj.TraceGroup.set(obj.trace_index, obj.fb);
        obj.proj.stesa = obj.TraceGroup;
    }

    // exec autopicking of first break
    /**
     * Automatically picks the first arrival in seismic trace data using the
     * STA/LTA method.
     *
     * @param LTA the length of the long-term average window
     * @param STA the length of the short-term average window
     * @param thrs the threshold for the STA/LTA ratio to identify a pick
     *
     * The method processes each trace in the `obj.tr` array. It calculates the
     * short-term average (STA), long-term average (LTA), and their ratio
     * (STA/LTA) for each data point in the trace. When the STA/LTA ratio
     * exceeds the specified threshold, it identifies the index as the first
     * arrival and sets the pick time accordingly.
     *
     * The method performs the following steps: 1. Initializes the STA, LTA, and
     * STA/LTA ratio arrays. 2. Calculates the STA for each data point. 3.
     * Calculates the LTA for each data point. 4. Calculates the STA/LTA ratio
     * for each data point. 5. Identifies the first arrival based on the STA/LTA
     * ratio exceeding the threshold. 6. Sets the pick time and updates the
     * relevant objects.
     *
     * The method also repaints and invalidates the current view after
     * processing all traces.
     */
    public void autoPick_2(int LTA, int STA, double thrs) {
        int staWindow = STA; // finestra temporale breve
        int ltaWindow = LTA; // finestra temporale lunga
        double threshold = thrs; // soglia per il rapporto STA/LTA

        for (int i = 0; i < obj.tr.length; i++) {
            int len = obj.tr[i].value.length;
            double[] data = obj.tr[i].value;
            double[] sta = new double[len];
            double[] lta = new double[len];
            double[] staLtaRatio = new double[len];

            // Calcolare STA
            for (int j = staWindow; j < len; j++) {
                double sum = 0.0;
                for (int k = j - staWindow; k < j; k++) {
                    sum += Math.abs(data[k]);
                }
                sta[j] = sum / staWindow;
            }

            // Calcolare LTA
            for (int j = ltaWindow; j < len; j++) {
                double sum = 0.0;
                for (int k = j - ltaWindow; k < j; k++) {
                    sum += Math.abs(data[k]);
                }
                lta[j] = sum / ltaWindow;
            }

            // Calcolare il rapporto STA/LTA
            for (int j = ltaWindow; j < len; j++) {
                if (lta[j] != 0) {
                    staLtaRatio[j] = sta[j] / lta[j];
                } else {
                    staLtaRatio[j] = 0;
                }
            }

            // Identificare i primi arrivi
            for (int j = ltaWindow; j < len; j++) {
                if (staLtaRatio[j] > threshold) {
                    System.out.println("Primo arrivo rilevato a indice: " + j);
                    obj.tr[i].setPick(j * obj.tr[i].sampleInterval);
                    obj.fb.setFB(i, j * obj.tr[i].sampleInterval * 1000);
                    j = len - 1;
                    obj.TraceGroup.set(obj.trace_index, obj.fb);
                    obj.proj.stesa = obj.TraceGroup;
                    break;
                }
            }
        }
        this.repaint();
        this.invalidate();
    }

    // Variables declaration - do not modify//GEN-BEGIN:variables
    // End of variables declaration//GEN-END:variables
    public void AutoPick() {

        // double[] mobav=new double[len];
        for (int i = 0; i < obj.tr.length; i++) {
            int len = obj.tr[i].value.length;

            double[] mobav = new double[len];

            for (int j = 10; j < len - 10; j++) {
                int count = 0;
                for (int k = -10; k <= 9; k++) {
                    mobav[j] = mobav[j] + obj.tr[i].value[j + k];
                    count++;
                }
                mobav[j] = mobav[j] / count;
            }
            for (int j = 10; j < len - 10; j++) {
                int count = 0;
                double dV = 0;
                boolean bV = true;
                if (obj.tr[i].value[j] > 0) {
                    for (int k = -3; k <= 3; k++) {
                        dV = dV + (mobav[j + k + 1 - 5] - mobav[j + k - 5]);
                        count++;
                        bV = bV && ((mobav[j + (k + 5)] - mobav[j + (k + 5) - 1]) > 5);
                    }

                    dV = dV / count;

                    if (dV > 4 && bV) {
                        if (mobav[j] + (10 * 1.4 * dV) < mobav[j + 10]) {

                            obj.tr[i].setPick(j * obj.tr[i].sampleInterval);
                            obj.fb.setFB(i, j * obj.tr[i].sampleInterval * 1000);
                            j = len - 1;
                            obj.TraceGroup.set(obj.trace_index, obj.fb);
                            obj.proj.stesa = obj.TraceGroup;
                        }
                    }
                }
            }

        }
        this.repaint();
        this.invalidate();

    }

    public void setLock(boolean selected) {
        unlocked = selected; // To change body of generated methods, choose Tools | Templates.
    }

    private PickMagnifier magnifier;

    /**
     * Collega (o scollega, con null) la lente per il picking a questa vista. La
     * lente e' unica e appartiene alla sidebar: segue l'editor attivo.
     */
    public void setMagnifier(PickMagnifier m) {
        if (magnifier != null && magnifier != m) {
            magnifier.setPainter(null);
        }
        magnifier = m;
        if (m != null) {
            // Niente residui della vista precedente: il frame valido arriva dal repaint
            m.clear();
            m.setPainter(this::paintLens);
            repaint();
        }
    }

    @Override
    public void removeNotify() {
        if (magnifier != null) {
            magnifier.setPainter(null);
            magnifier.clear();
            magnifier = null;
        }
        super.removeNotify();
    }

    /**
     * Disegno della lente: ridisegna dai campioni l'area attorno a (cx, cy), invece
     * di ingrandire il bitmap della vista. Ogni traccia e' ricostruita con
     * un'interpolazione sinc (finestra di Lanczos), adatta a un segnale campionato, e
     * disegnata in coordinate decimali con antialiasing; a ingrandimenti alti
     * compaiono anche i campioni reali. Ampiezza e taglio sono calcolati con
     * {@link #traceOffset}, come in drawSeism, cosi' la lente mostra la stessa
     * traccia della vista.
     */
    private void paintLens(Graphics2D g2, double cx, double cy, double zoom, int w, int h) {
        if (obj == null || obj.tr == null || obj.tr.length == 0 || obj.TraceGroup == null) {
            return;
        }
        final boolean white = is_white;
        final int nTr = obj.tr.length;
        final int nSamp = obj.tr[0].length;
        final double stepT = (double) this.getHeight() / (double) nSamp;
        final double stepCh = channelWidth();
        final double halfW = w / (2 * zoom);
        final double halfH = h / (2 * zoom);

        g2.setColor(white ? Color.WHITE : Color.BLACK);
        g2.fillRect(0, 0, w, h);

        // Sfondo: la heatmap gia' calcolata per la vista, ingrandita
        BufferedImage hm = cachedHeatmap;
        if (hm != null && cachedWidth == this.getWidth() && cachedHeight == this.getHeight()) {
            double sx1 = Math.max(0, cx - halfW);
            double sy1 = Math.max(0, cy - halfH);
            double sx2 = Math.min(hm.getWidth(), cx + halfW);
            double sy2 = Math.min(hm.getHeight(), cy + halfH);
            if (sx2 > sx1 && sy2 > sy1) {
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2.drawImage(hm,
                        (int) Math.round((sx1 - cx) * zoom + w / 2.0), (int) Math.round((sy1 - cy) * zoom + h / 2.0),
                        (int) Math.round((sx2 - cx) * zoom + w / 2.0), (int) Math.round((sy2 - cy) * zoom + h / 2.0),
                        (int) Math.floor(sx1), (int) Math.floor(sy1), (int) Math.ceil(sx2), (int) Math.ceil(sy2), null);
            }
        }

        ZoomTraceUtil[] zu = obj.TraceGroup.get(obj.trace_index).zoomTr;
        // campioni da considerare: l'intervallo visibile piu' un margine per il kernel
        final int i0 = Math.max(0, (int) Math.floor((cy - halfH) / stepT) - 3);
        final int i1 = Math.min(nSamp - 1, (int) Math.ceil((cy + halfH) / stepT) + 3);
        // punti per campione: un tratto ogni ~3 pixel di lente, cosi' la curva risulta liscia
        final int sub = (int) Math.max(1, Math.min(32, Math.ceil(stepT * zoom / 3.0)));
        final boolean showSamples = stepT * zoom >= 7;
        // una traccia resta entro mezzo canale dal suo asse (vedi traceOffset)
        final double margin = stepCh;
        final Color axisColor = white ? Color.DARK_GRAY : Color.lightGray;
        final Color lineColor = white ? Color.BLACK : Color.WHITE;
        final Color fillColor = white ? Color.DARK_GRAY : Color.LIGHT_GRAY;
        final Color dotColor = white ? new Color(0, 90, 200) : new Color(80, 200, 255);
        final BasicStroke lineStroke = new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);

        for (int j = 0; j < nTr; j++) {
            double xc = j * stepCh + stepCh / 2 + margine_X;
            if (xc + margin < cx - halfW || xc - margin > cx + halfW) {
                continue;
            }
            Trace t = obj.tr[j];
            int n = Math.min(t.value.length, nSamp);
            if (n < 2 || i1 <= i0) {
                continue;
            }
            double clip = clipLevel(t);
            if (clip <= 0) {
                continue;
            }
            double zf = traceZoom(zu, j);
            double axisX = (xc - cx) * zoom + w / 2.0;

            g2.setStroke(new BasicStroke(1f));
            g2.setColor(axisColor);
            g2.draw(new Line2D.Double(axisX, 0, axisX, h));

            Path2D.Double curve = new Path2D.Double();
            double firstY = 0, lastY = 0;
            int steps = (i1 - i0) * sub;
            for (int k = 0; k <= steps; k++) {
                double pos = i0 + (double) k / sub;
                double v = lanczosInterp(t.value, n, pos);
                double sx = (xc + traceOffset(v, t.media, zf, clip, stepCh) - cx) * zoom + w / 2.0;
                double sy = (pos * stepT - cy) * zoom + h / 2.0;
                if (k == 0) {
                    curve.moveTo(sx, sy);
                    firstY = sy;
                } else {
                    curve.lineTo(sx, sy);
                }
                lastY = sy;
            }

            // Lobi positivi: poligono chiuso sull'asse, ritagliato al semipiano destro
            Path2D.Double lobes = new Path2D.Double(curve);
            lobes.lineTo(axisX, lastY);
            lobes.lineTo(axisX, firstY);
            lobes.closePath();
            Shape oldClip = g2.getClip();
            g2.clip(new Rectangle2D.Double(axisX, 0, w, h));
            g2.setColor(fillColor);
            g2.fill(lobes);
            g2.setClip(oldClip);

            g2.setStroke(lineStroke);
            g2.setColor(lineColor);
            g2.draw(curve);

            if (showSamples) {
                g2.setColor(dotColor);
                for (int i = Math.max(i0, 0); i <= Math.min(i1, n - 1); i++) {
                    double sx = (xc + traceOffset(t.value[i], t.media, zf, clip, stepCh) - cx) * zoom + w / 2.0;
                    double sy = (i * stepT - cy) * zoom + h / 2.0;
                    g2.fill(new java.awt.geom.Ellipse2D.Double(sx - 2.5, sy - 2.5, 5, 5));
                }
            }
        }

        // Pick correnti, con le stesse posizioni usate da drawPick
        try {
            g2.setStroke(new BasicStroke(2f));
            for (int j = 0; j < nTr; j++) {
                double xc = j * stepCh + stepCh / 2 + margine_X;
                double y = obj.fb.fb[j].time / 1000 * stepT / obj.tr[0].sampleInterval;
                double sy = (y - cy) * zoom + h / 2.0;
                double sx1 = (xc - stepCh / 3 - cx) * zoom + w / 2.0;
                double sx2 = (xc + stepCh / 3 - cx) * zoom + w / 2.0;
                g2.setColor(obj.fb.fb[j].enabled ? Color.red : Color.DARK_GRAY);
                g2.draw(new Line2D.Double(sx1, sy, sx2, sy));
            }
        } catch (Exception ex) {
            // nessun pick disponibile
        }
    }

    /** Valore del segnale in posizione frazionaria pos, con kernel di Lanczos (a = 3). */
    private static double lanczosInterp(double[] v, int n, double pos) {
        int base = (int) Math.floor(pos);
        if (pos == base) {
            return v[Math.max(0, Math.min(n - 1, base))];
        }
        double sum = 0, wsum = 0;
        for (int k = base - 2; k <= base + 3; k++) {
            double x = pos - k;
            double px = Math.PI * x;
            double wt = 3 * Math.sin(px) * Math.sin(px / 3) / (px * px);
            sum += v[Math.max(0, Math.min(n - 1, k))] * wt;
            wsum += wt;
        }
        return sum / wsum;
    }

    /**
     * Aggiorna la lente con la posizione del mouse. Canale e tempo sono calcolati
     * con le stesse formule usate per il picking, cosi' l'etichetta coincide con
     * il valore che verra' effettivamente scritto.
     */
    private void updateMagnifier(java.awt.event.MouseEvent evt) {
        if (magnifier == null || !magnifier.isVisible()) {
            return;
        }
        String info = null;
        try {
            double stepCh = (this.getWidth() - (2 * margine_X)) / obj.tr.length;
            double stepT = (double) (this.getHeight()) / (double) (obj.tr[0].length);
            if (evt.getX() > margine_X && evt.getX() < (margine_X + (this.getWidth() - (2 * margine_X)))) {
                int ch = (int) ((evt.getX() - margine_X) / stepCh);
                double ms = (evt.getY() / stepT) * obj.tr[0].sampleInterval * 1000;
                info = String.format("Canale %d  tempo %.2f ms", ch, ms);
            }
        } catch (Exception ex) {
            // nessun dato caricato: la lente mostra solo l'immagine
        }
        magnifier.setCenter(evt.getPoint(), info);
    }

    FirstBrakeList ArrFB;
    Indagine proj;

    private void draw_all_Pick(Graphics g) {
        try {
            float[] dash1 = {5.0f};
            final BasicStroke dashed = new BasicStroke(0.0f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10.0f, dash1,
                    0.0f);
            if (obj.tr.length > 0) {

                Graphics2D g2 = (Graphics2D) g;
                g2.setStroke(dashed);
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);

                // double maxV = obj.tr[i].getMaxValue();
                double stepT = (double) (this.getHeight()) / (double) (obj.tr[0].length);
                double stepCh = (this.getWidth() - 2 * margine_X) / obj.tr.length;
                // double stepV = (double) stepCh / (double) maxV;

                for (int i = 0; i < proj.stesa.size(); i++) {
                    if (i != obj.trace_index) {
                        FirstBrakeList fbl = proj.stesa.get(i);
                        Path2D p = new Path2D.Double();
                        p.moveTo(0 * stepCh + stepCh / 2 + margine_X,
                                (fbl.fb[0].time * stepT / obj.tr[0].sampleInterval) / 1000);
                        for (int j = 0; j < fbl.fb.length; j++) {

                            int x1 = (int) ((((j) * stepCh) + stepCh / 2) - stepCh / 3) + margine_X;
                            int y1 = (int) (fbl.fb[j].time * stepT / obj.tr[0].sampleInterval) / 1000;

                            int x2 = (int) ((((j) * stepCh) + stepCh / 2) + stepCh / 3) + margine_X;
                            int y2 = (int) (fbl.fb[j].time * stepT / obj.tr[0].sampleInterval) / 1000;
                            g2.setColor(Color.GREEN);

                            x1 = (int) (x1 + stepCh / 3);

                            if ((fbl.scoppio - fbl.spaz_in) / fbl.spaz > j
                                    && (fbl.scoppio - fbl.spaz_in) / fbl.spaz < j + 1) {

                                p.lineTo(x1, y1);
                                p.lineTo(((j + 0.5) * stepCh) + stepCh / 2 + margine_X, 0);
                            } else {
                                p.lineTo(x1, y1);
                            }
                            // g2.drawLine(x1, y1, x2, y2);
                            g2.drawRect(x1 - 3, y1 - 3, 6, 6);
                            g2.draw(p);
                        }
                    }
                }
            }
        } catch (Exception e) {
        }
    }

    void setRuler(Rule columnView, Rule rowView) {
        cView = columnView;
        rView = rowView;
        // throw new UnsupportedOperationException("Not supported yet."); //To change
        // body of generated methods, choose Tools | Templates.
    }

    public boolean getSelectionMode() {
        return selectionMode;
    }

    public void setSelectionMode(boolean selected) {

        this.selectionMode = selected;
        // throw new UnsupportedOperationException("Not supported yet."); //To change
        // body of generated methods, choose Tools | Templates.
    }

    private void drawMousePosition(Graphics offg, int n_canale) {
        double stepCh = (this.getWidth() - (2 * margine_X)) / obj.tr.length;
        Color prev_colot = offg.getColor();
        offg.setColor(Color.yellow);
        offg.drawRect((int) (n_canale * stepCh), 0, (int) stepCh, this.getHeight());
        offg.setColor(prev_colot);
        // throw new UnsupportedOperationException("Not supported yet."); //To change
        // body of generated methods, choose Tools | Templates.
    }

    private void drawSelected(Graphics offg) {
        double stepCh = (this.getWidth() - (2 * margine_X)) / obj.tr.length;
        Color prev_colot = offg.getColor();
        offg.setColor(new Color(255, 255, 0, 120));
        for (int i = 0; i < obj.TraceGroup.get(obj.trace_index).zoomTr.length; i++) {
            if (obj.TraceGroup.get(obj.trace_index).zoomTr[i].is_selected) {
                offg.fillRect((int) (i * stepCh), 0, (int) stepCh, this.getHeight());
            }

        }

        // throw new UnsupportedOperationException("Not supported yet."); //To change
        // body of generated methods, choose Tools | Templates.
    }

    private void drawDisabled(Graphics2D g2, int w, int h, int x1, int x2) {
        g2.setColor(Color.ORANGE);
        g2.drawLine(x1, 0, x2, h);
        g2.drawLine(x2, 0, x1, h);
        // To change body of generated methods, choose Tools | Templates.
    }
}
