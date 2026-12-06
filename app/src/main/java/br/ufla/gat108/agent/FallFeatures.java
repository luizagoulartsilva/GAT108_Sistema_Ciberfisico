package br.ufla.gat108.agent;

import br.ufla.gat108.domain.Fix;

import java.util.ArrayList;
import java.util.List;

/**
 * Extração de características físicas de cada impacto candidato no buffer (entrada do motor com modelo).
 * Tudo é medido em unidades de tempo (ms), não em número de amostras, para continuar valendo quando a malha
 * térmica reduz a taxa de aquisição.
 */
public final class FallFeatures {

    public static final double G = 9.81;
    public static final double MIN_PEAK = 15.0;
    public static final long HORIZON_MS = 8_000L;
    public static final long SETTLE_MS = 600L;
    public static final long STILL_MS = 1_500L;
    private static final long BURST_GAP_MS = 300L;

    public static final String[] NAMES = {
            "ln_pico", "queda_livre_100ms", "ln_var_pos", "desvio_g_pos", "vel_pos", "dp_pre", "vizinhos", "mud_orient_10graus"
    };

    /** Um impacto candidato e suas características. {@code complete} = a janela pós-impacto já terminou. */
    public record Candidate(long impactAtMs, double peak, double freeFallMs, double postVar, double postMeanDev,
                            double postSpeed, double preStd, int neighbors, double orientChangeDeg, boolean complete) {
        public double[] vector() {
            return new double[]{
                    Math.log(Math.max(1.0, peak)),
                    freeFallMs / 100.0,
                    Math.log(postVar + 0.01),
                    postMeanDev,
                    postSpeed,
                    preStd,
                    neighbors,
                    orientChangeDeg / 10.0
            };
        }
    }

    private FallFeatures() { }

    /** Candidatos do mais recente para o mais antigo dentro do horizonte. */
    public static List<Candidate> extract(Fix[] s) {
        List<Candidate> out = new ArrayList<>();
        int n = s == null ? 0 : s.length;
        if (n == 0) {
            return out;
        }
        long[] t = new long[n];
        double[] m = new double[n];
        for (int i = 0; i < n; i++) {
            t[i] = s[i].timestampMillis();
            m[i] = mag(s[i]);
        }
        long tEnd = t[n - 1];
        int h0 = 0;
        while (h0 < n && t[h0] < tEnd - HORIZON_MS) {
            h0++;
        }
        int i = n - 1;
        while (i >= h0) {
            if (m[i] < MIN_PEAK) {
                i--;
                continue;
            }
            int peak = i, lastEl = i, j = i;
            while (j >= h0) {
                if (m[j] >= MIN_PEAK) {
                    lastEl = j;
                    if (m[j] > m[peak]) {
                        peak = j;
                    }
                } else if (t[lastEl] - t[j] > BURST_GAP_MS) {
                    break;
                }
                j--;
            }
            out.add(features(s, t, m, n, peak, tEnd));
            i = j;
        }
        return out;
    }

    private static Candidate features(Fix[] s, long[] t, double[] m, int n, int p, long tEnd) {
        long tp = t[p];
        boolean complete = tEnd >= tp + SETTLE_MS + STILL_MS;
        // queda livre: maior trecho contínuo com |a| < 4 m/s² no segundo anterior ao pico
        long ff = 0, runStart = -1;
        for (int k = p - 1; k >= 0 && tp - t[k] <= 1000; k--) {
            if (m[k] < 4.0) {
                if (runStart < 0) {
                    runStart = t[k];
                }
                ff = Math.max(ff, runStart - t[k] + periodAround(t, k));
            } else {
                runStart = -1;
            }
        }
        int nb = 0;
        for (int k = Math.max(0, p - 2); k <= Math.min(n - 1, p + 2); k++) {
            if (k != p && m[k] >= 12.0) {
                nb++;
            }
        }
        double sum = 0, sumSq = 0, sp = 0;
        double[] gPost = new double[3];
        int c = 0;
        for (int k = p; k < n; k++) {
            if (t[k] >= tp + SETTLE_MS && t[k] <= tp + SETTLE_MS + STILL_MS) {
                sum += m[k];
                sumSq += m[k] * m[k];
                sp += s[k].reading().speedMetersPerSecond();
                gPost[0] += s[k].reading().accelerationX();
                gPost[1] += s[k].reading().accelerationY();
                gPost[2] += s[k].reading().accelerationZ();
                c++;
            }
        }
        double mean = c > 0 ? sum / c : G;
        double var = c > 0 ? Math.max(0, sumSq / c - mean * mean) : 25.0;
        double speed = c > 0 ? sp / c : 1.5;
        // atividade antes do impacto: desvio de |a| em [tp-2,5 s, tp-0,5 s]
        double ps = 0, ps2 = 0;
        double[] gPre = new double[3];
        int pc = 0;
        for (int k = 0; k < p; k++) {
            if (t[k] >= tp - 2500 && t[k] <= tp - 500) {
                ps += m[k];
                ps2 += m[k] * m[k];
                gPre[0] += s[k].reading().accelerationX();
                gPre[1] += s[k].reading().accelerationY();
                gPre[2] += s[k].reading().accelerationZ();
                pc++;
            }
        }
        double preStd = pc > 1 ? Math.sqrt(Math.max(0, ps2 / pc - (ps / pc) * (ps / pc))) : 0.0;
        double orient = (pc > 0 && c > 0) ? angleDeg(gPre, gPost) : 0.0;
        return new Candidate(tp, m[p], ff, var, Math.abs(mean - G), speed, preStd, nb, orient, complete);
    }

    private static long periodAround(long[] t, int k) {
        return k + 1 < t.length ? Math.max(1, t[k + 1] - t[k]) : 20;
    }

    private static double angleDeg(double[] a, double[] b) {
        double na = Math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]);
        double nb = Math.sqrt(b[0] * b[0] + b[1] * b[1] + b[2] * b[2]);
        if (na < 1e-9 || nb < 1e-9) {
            return 0;
        }
        double cos = (a[0] * b[0] + a[1] * b[1] + a[2] * b[2]) / (na * nb);
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, cos))));
    }

    static double mag(Fix f) {
        double x = f.reading().accelerationX(), y = f.reading().accelerationY(), z = f.reading().accelerationZ();
        return Math.sqrt(x * x + y * y + z * z);
    }
}
