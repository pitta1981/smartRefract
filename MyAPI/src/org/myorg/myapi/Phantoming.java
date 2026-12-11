package org.myorg.myapi;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Costruzione della dromocrona "phantom" di un rifrattore.
 *
 * <p>Le dromocrone rifratte dello stesso strato registrate da tiri diversi
 * nella stessa direzione sono (a meno di rumore) parallele: differiscono per
 * una costante. Il phantoming sceglie un tiro di riferimento (il piu' esterno
 * vicino allo stendimento), trasla ogni altro ramo della costante che lo
 * allinea alla retta di best-fit del phantom gia' costruito e ne usa i punti
 * per coprire i geofoni dove il tiro di riferimento non ha dati. I geofoni ancora scoperti
 * vengono interpolati (buchi interni) o estrapolati con una retta locale
 * (estremita').
 *
 * <p>Due metodi: {@link #build} (sequenziale, descritto sopra) e
 * {@link #buildJoint} (tutti i rami stimati insieme ai minimi quadrati
 * robusti, con rigidita' scelta automaticamente).
 *
 * <p>Convenzioni: indice di canale i a {@code spaz_in + i * spaz}; un tempo
 * mancante vale {@value #NO_PICK} (qualsiasi valore {@code <= -1}).
 */
public final class Phantoming {

    public static final double NO_PICK = -5.0;

    /**
     * Minimo di punti per la retta locale di estrapolazione; la finestra
     * effettiva e' max(EDGE_FIT_MIN, nch/2): abbastanza larga da essere
     * stabile col rumore di picking, abbastanza corta da seguire variazioni
     * laterali del rifrattore.
     */
    public static final int EDGE_FIT_MIN = 5;

    private Phantoming() {
    }

    public static boolean hasPick(double t) {
        return t > -1;
    }

    /**
     * Estrae dai tiri il ramo di un dato strato in una data direzione.
     *
     * @param direzione 0 = andata (geofoni a destra del tiro), 1 = ritorno
     * @return un FirstBrakeList per ogni tiro che ha almeno un picking valido
     */
    public static List<FirstBrakeList> collectBranches(List<FirstBrakeList> stesa, int layer, int direzione, int nch) {
        List<FirstBrakeList> out = new ArrayList<>();
        for (FirstBrakeList shot : stesa) {
            FirstBrakeList b = newEmpty(nch, shot.spaz_in, shot.spaz, shot.scoppio);
            boolean any = false;
            int n = Math.min(nch, shot.fb.length);
            for (int i = 0; i < n; i++) {
                FirstBrake f = shot.fb[i];
                if (f.layer == layer && f.ar == direzione && f.enabled && hasPick(f.time)) {
                    b.setFB(i, f.time);
                    any = true;
                }
            }
            if (any) {
                out.add(b);
            }
        }
        return out;
    }

    /**
     * Combina i rami in un'unica dromocrona phantom riferita al tiro esterno.
     *
     * @param forward true per l'andata (riferimento a sinistra dello stendimento)
     * @return il phantom completo, oppure null se non ci sono dati sufficienti
     */
    public static FirstBrakeList build(List<FirstBrakeList> branches, boolean forward, int nch, StringBuilder log) {
        if (branches.isEmpty()) {
            log.append("\nPhantom: nessun ramo disponibile");
            return null;
        }
        FirstBrakeList first = branches.get(0);
        double xFirst = first.spaz_in;
        double xLast = first.spaz_in + first.spaz * (nch - 1);

        FirstBrakeList ref = chooseReference(branches, forward, xFirst, xLast);
        log.append("\nTIRO DI RIFERIMENTO ").append(forward ? "A " : "R ").append(ref.scoppio);

        FirstBrakeList ph = newEmpty(nch, ref.spaz_in, ref.spaz, ref.scoppio);
        ph.xsc = ref.scoppio;
        for (int i = 0; i < nch; i++) {
            if (hasPick(ref.fb[i].time)) {
                ph.setFB(i, ref.fb[i].time);
            }
        }

        // Fonde gli altri rami partendo dai piu' vicini al riferimento, cosi'
        // ogni ramo trova la sovrapposizione piu' ampia possibile con quanto
        // gia' costruito.
        List<FirstBrakeList> others = new ArrayList<>(branches);
        others.remove(ref);
        final double xr = ref.scoppio;
        others.sort(Comparator.comparingDouble(b -> Math.abs(b.scoppio - xr)));

        for (FirstBrakeList b : others) {
            Double shift = computeShift(ph, b, nch);
            if (shift == null) {
                log.append("\n  tiro ").append(b.scoppio).append(": non agganciabile, scartato");
                continue;
            }
            int added = 0;
            for (int i = 0; i < nch; i++) {
                if (hasPick(b.fb[i].time) && !hasPick(ph.fb[i].time)) {
                    ph.setFB(i, b.fb[i].time + shift);
                    added++;
                }
            }
            log.append("\n  tiro ").append(b.scoppio).append(" shift ").append(shift)
                    .append(" punti aggiunti ").append(added);
        }

        if (countPicks(ph, nch) < 2) {
            log.append("\nPhantom: meno di 2 punti, impossibile completare");
            return null;
        }
        fillGaps(ph, nch);
        return ph;
    }

    // ------------------------------------------------------------------
    // Metodo congiunto (minimi quadrati regolarizzati, robusto)
    // ------------------------------------------------------------------

    /** Costante di Huber (95% di efficienza con rumore gaussiano). */
    static final double HUBER_K = 1.345;
    static final int OUTER_ROUNDS = 3;
    static final int IRLS_ITERATIONS = 15;

    /**
     * Phantom stimato con tutti i rami insieme.
     *
     * <p>Modello: t_ij = T_i + c_j, con T_i il phantom al geofono i e c_j la
     * traslazione del tiro j (c = 0 per il tiro di riferimento). Si minimizza
     *
     * <pre>  sum w_ij (t_ij - T_i - c_j)^2 + lambda * sum (T_{i-1} - 2 T_i + T_{i+1})^2</pre>
     *
     * <ul>
     * <li>Nessun ramo viene agganciato a un altro: tutte le traslazioni sono
     * stimate insieme, quindi non c'e' accumulo di errori ne' dipendenza
     * dall'ordine dei tiri.</li>
     * <li>T non e' vincolato a una retta: segue variazioni laterali di velocita'
     * del rifrattore; lambda ne regola la rigidita' (lambda grande = retta).
     * Nei buchi e alle estremita' la penalita' di curvatura produce
     * interpolazione ed estrapolazione lineari.</li>
     * <li>lambda e' scelto automaticamente minimizzando la validazione
     * incrociata generalizzata (GCV).</li>
     * <li>I pesi w_ij seguono la funzione di Huber (minimi quadrati
     * iterativamente ripesati): gli arrivi anomali contano meno.</li>
     * </ul>
     *
     * @return il phantom riferito al tiro esterno, oppure null se i dati non
     * bastano
     */
    public static FirstBrakeList buildJoint(List<FirstBrakeList> branches, boolean forward, int nch, StringBuilder log) {
        if (branches.isEmpty() || nch < 3) {
            log.append("\nPhantom congiunto: nessun ramo disponibile");
            return null;
        }
        FirstBrakeList first = branches.get(0);
        double xFirst = first.spaz_in;
        double xLast = first.spaz_in + first.spaz * (nch - 1);
        FirstBrakeList ref = chooseReference(branches, forward, xFirst, xLast);

        // Tiro di riferimento in posizione 0: la sua traslazione e' fissata a 0.
        List<FirstBrakeList> shots = new ArrayList<>(branches);
        shots.remove(ref);
        shots.add(0, ref);
        int m = shots.size();

        List<int[]> idx = new ArrayList<>();
        List<Double> tv = new ArrayList<>();
        boolean[] covered = new boolean[nch];
        int nCovered = 0;
        for (int j = 0; j < m; j++) {
            FirstBrakeList s = shots.get(j);
            for (int i = 0; i < nch; i++) {
                if (hasPick(s.fb[i].time)) {
                    idx.add(new int[]{i, j});
                    tv.add(s.fb[i].time);
                    if (!covered[i]) {
                        covered[i] = true;
                        nCovered++;
                    }
                }
            }
        }
        int nObs = idx.size();
        if (nCovered < 2) {
            log.append("\nPhantom congiunto: arrivi su meno di 2 geofoni");
            return null;
        }
        int[] node = new int[nObs];
        int[] shot = new int[nObs];
        double[] t = new double[nObs];
        for (int k = 0; k < nObs; k++) {
            node[k] = idx.get(k)[0];
            shot[k] = idx.get(k)[1];
            t[k] = tv.get(k);
        }

        double[] w = new double[nObs];
        java.util.Arrays.fill(w, 1.0);
        double lambda = Double.NaN;
        double[] p = null;
        for (int round = 0; round < OUTER_ROUNDS; round++) {
            lambda = selectLambda(node, shot, t, w, nch, m);
            if (Double.isNaN(lambda)) {
                log.append("\nPhantom congiunto: sistema singolare");
                return null;
            }
            for (int it = 0; it < IRLS_ITERATIONS; it++) {
                Solution sol = solve(node, shot, t, w, nch, m, lambda);
                if (sol == null) {
                    log.append("\nPhantom congiunto: sistema singolare");
                    return null;
                }
                p = sol.p;
                double[] nw = huberWeights(residuals(p, node, shot, t, nch));
                double change = 0;
                for (int k = 0; k < nObs; k++) {
                    change = Math.max(change, Math.abs(nw[k] - w[k]));
                }
                w = nw;
                if (change < 1e-4) {
                    break;
                }
            }
        }

        FirstBrakeList ph = newEmpty(nch, ref.spaz_in, ref.spaz, ref.scoppio);
        ph.xsc = ref.scoppio;
        for (int i = 0; i < nch; i++) {
            ph.setFB(i, p[i]);
        }

        // Diagnostica: traslazione e scarto quadratico medio per tiro, arrivi declassati.
        double[] r = residuals(p, node, shot, t, nch);
        log.append("\nPHANTOM CONGIUNTO ").append(forward ? "A" : "R")
                .append(" riferimento ").append(ref.scoppio)
                .append(" lambda ").append(lambda);
        for (int j = 0; j < m; j++) {
            double ss = 0;
            int n = 0;
            int down = 0;
            for (int k = 0; k < nObs; k++) {
                if (shot[k] == j) {
                    ss += r[k] * r[k];
                    n++;
                    if (w[k] < 0.5) {
                        down++;
                    }
                }
            }
            double c = j == 0 ? 0.0 : p[nch + j - 1];
            log.append("\n  tiro ").append(shots.get(j).scoppio)
                    .append(" shift ").append(-c)
                    .append(" rms ").append(Math.sqrt(ss / n))
                    .append(" arrivi ").append(n)
                    .append(" declassati ").append(down);
        }
        return ph;
    }

    private static final class Solution {

        final double[] p;
        final double gcv;

        Solution(double[] p, double gcv) {
            this.p = p;
            this.gcv = gcv;
        }
    }

    /**
     * lambda che minimizza la GCV su una griglia logaritmica, scalata sul
     * rapporto fra la parte dati e la parte di regolarizzazione del sistema
     * (cosi' la griglia non dipende da unita' di misura e numero di arrivi).
     */
    static double selectLambda(int[] node, int[] shot, double[] t, double[] w, int nch, int m) {
        double dataTrace = 0;
        for (double wk : w) {
            dataTrace += 2 * wk;
        }
        double regTrace = 6.0 * (nch - 2);
        double scale = dataTrace / regTrace;

        double best = Double.NaN;
        double bestGcv = Double.POSITIVE_INFINITY;
        for (int e = -16; e <= 16; e++) {
            double lambda = scale * Math.pow(10, e / 4.0);
            Solution sol = solve(node, shot, t, w, nch, m, lambda);
            if (sol != null && sol.gcv < bestGcv) {
                bestGcv = sol.gcv;
                best = lambda;
            }
        }
        return best;
    }

    /**
     * Risolve le equazioni normali (A'WA + lambda D'D) p = A'Wt con
     * p = [T_0..T_{nch-1}, c_1..c_{m-1}] e restituisce anche la GCV:
     * n * sum w r^2 / (n - tr H)^2, con tr H = nUnk - lambda tr(N^-1 D'D).
     */
    static Solution solve(int[] node, int[] shot, double[] t, double[] w, int nch, int m, double lambda) {
        int nUnk = nch + m - 1;
        double[][] a = new double[nUnk][nUnk];
        double[] b = new double[nUnk];
        for (int k = 0; k < node.length; k++) {
            int i = node[k];
            int c = shot[k] == 0 ? -1 : nch + shot[k] - 1;
            a[i][i] += w[k];
            b[i] += w[k] * t[k];
            if (c >= 0) {
                a[i][c] += w[k];
                a[c][i] += w[k];
                a[c][c] += w[k];
                b[c] += w[k] * t[k];
            }
        }
        double[][] reg = new double[nch][nch];
        for (int i = 1; i < nch - 1; i++) {
            int[] col = {i - 1, i, i + 1};
            double[] d = {1, -2, 1};
            for (int u = 0; u < 3; u++) {
                for (int v = 0; v < 3; v++) {
                    reg[col[u]][col[v]] += d[u] * d[v];
                }
            }
        }
        double maxDiag = 0;
        for (int i = 0; i < nch; i++) {
            for (int j = 0; j < nch; j++) {
                a[i][j] += lambda * reg[i][j];
            }
        }
        for (int i = 0; i < nUnk; i++) {
            maxDiag = Math.max(maxDiag, a[i][i]);
        }
        for (int i = 0; i < nUnk; i++) {
            a[i][i] += 1e-12 * maxDiag;
        }

        double[][] inv = invert(a);
        if (inv == null) {
            return null;
        }
        double[] p = new double[nUnk];
        for (int i = 0; i < nUnk; i++) {
            double s = 0;
            for (int j = 0; j < nUnk; j++) {
                s += inv[i][j] * b[j];
            }
            p[i] = s;
        }

        double trInvReg = 0;
        for (int i = 0; i < nch; i++) {
            for (int j = 0; j < nch; j++) {
                trInvReg += inv[i][j] * reg[j][i];
            }
        }
        double trH = nUnk - lambda * trInvReg;
        double[] r = residuals(p, node, shot, t, nch);
        double rss = 0;
        for (int k = 0; k < r.length; k++) {
            rss += w[k] * r[k] * r[k];
        }
        int n = node.length;
        double dof = n - trH;
        double gcv = dof > 1e-6 ? n * rss / (dof * dof) : Double.POSITIVE_INFINITY;
        return new Solution(p, gcv);
    }

    static double[] residuals(double[] p, int[] node, int[] shot, double[] t, int nch) {
        double[] r = new double[node.length];
        for (int k = 0; k < node.length; k++) {
            double c = shot[k] == 0 ? 0.0 : p[nch + shot[k] - 1];
            r[k] = t[k] - p[node[k]] - c;
        }
        return r;
    }

    /** Pesi di Huber con scala robusta 1.4826 * mediana(|r|). */
    static double[] huberWeights(double[] r) {
        double[] abs = new double[r.length];
        double maxAbs = 0;
        for (int k = 0; k < r.length; k++) {
            abs[k] = Math.abs(r[k]);
            maxAbs = Math.max(maxAbs, abs[k]);
        }
        double[] sorted = abs.clone();
        java.util.Arrays.sort(sorted);
        int n = sorted.length;
        double med = n % 2 == 1 ? sorted[n / 2] : 0.5 * (sorted[n / 2 - 1] + sorted[n / 2]);
        double sigma = Math.max(1.4826 * med, 1e-9 * (maxAbs + 1));
        double c = HUBER_K * sigma;
        double[] w = new double[n];
        for (int k = 0; k < n; k++) {
            w[k] = abs[k] <= c ? 1.0 : c / abs[k];
        }
        return w;
    }

    /** Inversa con Gauss-Jordan e pivot parziale; null se singolare. */
    static double[][] invert(double[][] src) {
        int n = src.length;
        double[][] a = new double[n][2 * n];
        for (int i = 0; i < n; i++) {
            System.arraycopy(src[i], 0, a[i], 0, n);
            a[i][n + i] = 1;
        }
        for (int col = 0; col < n; col++) {
            int piv = col;
            for (int i = col + 1; i < n; i++) {
                if (Math.abs(a[i][col]) > Math.abs(a[piv][col])) {
                    piv = i;
                }
            }
            if (Math.abs(a[piv][col]) < 1e-300) {
                return null;
            }
            double[] tmp = a[piv];
            a[piv] = a[col];
            a[col] = tmp;
            double d = a[col][col];
            for (int j = 0; j < 2 * n; j++) {
                a[col][j] /= d;
            }
            for (int i = 0; i < n; i++) {
                if (i != col && a[i][col] != 0) {
                    double f = a[i][col];
                    for (int j = 0; j < 2 * n; j++) {
                        a[i][j] -= f * a[col][j];
                    }
                }
            }
        }
        double[][] inv = new double[n][n];
        for (int i = 0; i < n; i++) {
            System.arraycopy(a[i], n, inv[i], 0, n);
        }
        return inv;
    }

    // ------------------------------------------------------------------
    // Metodo sequenziale
    // ------------------------------------------------------------------

    /**
     * Costante da sommare al ramo b per allinearlo al phantom: scarto medio
     * fra la retta di best-fit (OLS) di tutta la ricostruzione corrente e
     * tutti gli arrivi del ramo.
     *
     * <p>Volutamente NON si usano le differenze sui soli geofoni in comune:
     * pochi arrivi sovrapposti con errori di picking sistematici renderebbero
     * la procedura instabile, mentre la retta di best-fit li media.
     */
    static Double computeShift(FirstBrakeList ph, FirstBrakeList b, int nch) {
        double[] line = globalLine(ph, nch);
        if (line == null) {
            return null;
        }
        double sum = 0;
        int n = 0;
        for (int i = 0; i < nch; i++) {
            if (hasPick(b.fb[i].time)) {
                sum += (line[0] + line[1] * xOf(ph, i)) - b.fb[i].time;
                n++;
            }
        }
        return n > 0 ? sum / n : null;
    }

    /** Retta (a, b) con t = a + b x su tutti i punti validi; null se meno di 2. */
    static double[] globalLine(FirstBrakeList ph, int nch) {
        int k = countPicks(ph, nch);
        if (k < 2) {
            return null;
        }
        double[][] data = new double[k][2];
        int j = 0;
        for (int i = 0; i < nch; i++) {
            if (hasPick(ph.fb[i].time)) {
                data[j][0] = xOf(ph, i);
                data[j][1] = ph.fb[i].time;
                j++;
            }
        }
        try {
            return FirstBrakeList.getOLSRegression(data);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** Riempie i geofoni senza tempo: interpolazione dentro, retta locale ai bordi. */
    static void fillGaps(FirstBrakeList ph, int nch) {
        double[] t = new double[nch];
        for (int i = 0; i < nch; i++) {
            t[i] = ph.fb[i].time;
        }
        for (int i = 0; i < nch; i++) {
            if (hasPick(t[i])) {
                continue;
            }
            int l = i - 1;
            while (l >= 0 && !hasPick(t[l])) {
                l--;
            }
            int r = i + 1;
            while (r < nch && !hasPick(t[r])) {
                r++;
            }
            double v;
            if (l >= 0 && r < nch) {
                double w = (double) (i - l) / (r - l);
                v = t[l] + w * (t[r] - t[l]);
            } else {
                double[] line = edgeLine(ph, nch, i);
                v = line[0] + line[1] * xOf(ph, i);
            }
            ph.setFB(i, v);
        }
    }

    /**
     * Tempo del phantom nella posizione x: interpolato se x cade nello
     * stendimento, altrimenti estrapolato con la retta locale del bordo.
     * Usato per il tempo reciproco tAB.
     */
    public static double timeAt(FirstBrakeList ph, double x) {
        int nch = ph.fb.length;
        double x0 = ph.spaz_in;
        double xn = xOf(ph, nch - 1);
        if (x >= x0 && x <= xn && ph.spaz > 0) {
            int i = Math.min((int) Math.floor((x - x0) / ph.spaz), nch - 2);
            double w = (x - xOf(ph, i)) / ph.spaz;
            return ph.fb[i].time + w * (ph.fb[i + 1].time - ph.fb[i].time);
        }
        double[] line = edgeLine(ph, nch, x < x0 ? 0 : nch - 1);
        return line == null ? NO_PICK : line[0] + line[1] * x;
    }

    /**
     * Retta (a, b) con t = a + b x stimata sui punti validi del phantom piu'
     * vicini al canale ch (vedi {@link #EDGE_FIT_MIN}); null se sono meno di 2.
     */
    static double[] edgeLine(FirstBrakeList ph, int nch, int ch) {
        List<Integer> valid = new ArrayList<>();
        for (int i = 0; i < nch; i++) {
            if (hasPick(ph.fb[i].time)) {
                valid.add(i);
            }
        }
        if (valid.size() < 2) {
            return null;
        }
        valid.sort(Comparator.comparingInt(i -> Math.abs(i - ch)));
        int k = Math.min(Math.max(EDGE_FIT_MIN, nch / 2), valid.size());
        double[][] data = new double[k][2];
        for (int j = 0; j < k; j++) {
            int i = valid.get(j);
            data[j][0] = xOf(ph, i);
            data[j][1] = ph.fb[i].time;
        }
        try {
            return FirstBrakeList.getOLSRegression(data);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * Riferimento: per l'andata il tiro piu' vicino a sinistra del primo
     * geofono, per il ritorno il piu' vicino a destra dell'ultimo. Se non c'e'
     * un tiro esterno si prende quello piu' vicino all'estremo corretto.
     */
    static FirstBrakeList chooseReference(List<FirstBrakeList> branches, boolean forward, double xFirst, double xLast) {
        FirstBrakeList best = null;
        for (FirstBrakeList b : branches) {
            boolean external = forward ? b.scoppio <= xFirst : b.scoppio >= xLast;
            if (external && (best == null
                    || (forward ? b.scoppio > best.scoppio : b.scoppio < best.scoppio))) {
                best = b;
            }
        }
        if (best != null) {
            return best;
        }
        for (FirstBrakeList b : branches) {
            if (best == null || (forward ? b.scoppio < best.scoppio : b.scoppio > best.scoppio)) {
                best = b;
            }
        }
        return best;
    }

    static int countPicks(FirstBrakeList fbl, int nch) {
        int n = 0;
        for (int i = 0; i < nch; i++) {
            if (hasPick(fbl.fb[i].time)) {
                n++;
            }
        }
        return n;
    }

    static double xOf(FirstBrakeList fbl, int i) {
        return fbl.spaz_in + i * fbl.spaz;
    }

    static FirstBrakeList newEmpty(int nch, double spazIn, double spaz, double scoppio) {
        FirstBrakeList b = new FirstBrakeList(nch);
        b.spaz_in = spazIn;
        b.spaz = spaz;
        b.scoppio = scoppio;
        b.setChanel(nch);
        return b;
    }
}
