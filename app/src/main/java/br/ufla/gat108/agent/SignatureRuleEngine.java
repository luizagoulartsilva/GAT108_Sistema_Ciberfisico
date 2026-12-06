package br.ufla.gat108.agent;

import br.ufla.gat108.contracts.ReconciliationContract;
import br.ufla.gat108.domain.Event;
import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.Track;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Motor determinístico por ASSINATURA de queda (Capacidade 8 — baseline do sistema em campo).
 *
 * <p>O {@link RuleEngine} original decide pela última amostra (|a| &ge; 28 m/s²). Em campo isso falha
 * de dois modos: (1) a amostra do pico some se houver perda de uma única amostra (ver tabela de
 * sensibilidade da Capacidade 5) e (2) qualquer tropeço ou batida no aparelho vira "queda". Este motor
 * exige a sequência física completa de uma queda, avaliada numa janela do {@link Track}:</p>
 * <ol>
 *   <li><b>queda livre</b> (opcional, reforça): |a| &lt; 4 m/s² por &ge; 3 amostras antes do impacto;</li>
 *   <li><b>impacto</b>: |a| &ge; 28 m/s², ou &ge; 18 m/s² se precedido de queda livre;</li>
 *   <li><b>imobilidade pós-impacto</b>: após um intervalo de acomodação, a janela ancorada no impacto
 *       precisa ter variância baixa de |a|, |a| próxima de g e velocidade baixa.</li>
 * </ol>
 * <p>Um pico isolado (sem queda livre e sem amostras vizinhas elevadas) é tratado como erro grosseiro
 * de sensor e descartado. A reconciliação ({@link ReconciliationContract}) entra como filtro de erro
 * grosseiro dentro da janela de imobilidade: as estatísticas são calculadas sobre as leituras BRUTAS
 * das amostras que sobreviveram ao detector. Usar as leituras reescritas pelo WLS foi descartado: quando
 * a velocidade GNSS fixa v̇ = 0, o ajuste força |a| → g e apaga justamente a variância que mede a imobilidade.</p>
 */
public final class SignatureRuleEngine implements InferenceEngine {

    public static final double GRAVITY = 9.81;

    /** Fase da última avaliação — consumida pelo painel para explicar o que o motor "está pensando". */
    public enum Phase { NORMAL, IMPACT_PENDING, IMPACT_REJECTED, FALL_CONFIRMED }

    public record Assessment(Phase phase, double peakMs2, long impactAtMillis, String text) {
        static Assessment normal() {
            return new Assessment(Phase.NORMAL, 0.0, -1L, "Movimento normal — sem assinatura de queda");
        }
    }

    // --- parâmetros (registrados em D-12; ajustáveis por construtor) ---
    private final double impactStrong;
    private final double impactWithFreeFall;
    private final double freeFallBelow;
    private final int freeFallMinSamples;
    private final long freeFallLookbackMs;
    private final long settleMs;
    private final long stillWindowMs;
    private final double stillBand;
    private final double stillVarianceMax;
    private final double stillSpeedMax;
    private final long horizonMs;
    private final long burstGapMs = 300L;
    private final int minStillSamples = 15;
    private final ReconciliationContract reconciler;

    private volatile Assessment last = Assessment.normal();

    public SignatureRuleEngine() {
        this(null);
    }

    public SignatureRuleEngine(ReconciliationContract reconciler) {
        this(reconciler, 28.0, 18.0, 4.0, 3, 1000L, 600L, 1500L, 2.5, 0.6, 1.0, 8000L);
    }

    public SignatureRuleEngine(ReconciliationContract reconciler, double impactStrong, double impactWithFreeFall,
                               double freeFallBelow, int freeFallMinSamples, long freeFallLookbackMs,
                               long settleMs, long stillWindowMs, double stillBand, double stillVarianceMax,
                               double stillSpeedMax, long horizonMs) {
        this.reconciler = reconciler;
        this.impactStrong = impactStrong;
        this.impactWithFreeFall = impactWithFreeFall;
        this.freeFallBelow = freeFallBelow;
        this.freeFallMinSamples = freeFallMinSamples;
        this.freeFallLookbackMs = freeFallLookbackMs;
        this.settleMs = settleMs;
        this.stillWindowMs = stillWindowMs;
        this.stillBand = stillBand;
        this.stillVarianceMax = stillVarianceMax;
        this.stillSpeedMax = stillSpeedMax;
        this.horizonMs = horizonMs;
    }

    /** Última avaliação feita por {@link #infer(Track)} (nunca nula). */
    public Assessment lastAssessment() {
        return last;
    }

    /** Tempo entre o impacto e a decisão de queda: acomodação + janela de imobilidade. */
    public long decisionDelayMs() {
        return settleMs + stillWindowMs;
    }

    @Override
    public Event infer(Track track) {
        if (track == null || track.size() == 0) {
            last = Assessment.normal();
            return new Event(Event.EventType.INSUFFICIENT_EVIDENCE, System.currentTimeMillis(), "Buffer vazio ou ausente");
        }
        Fix[] snap = track.snapshot();
        int n = snap.length;
        long[] t = new long[n];
        double[] m = new double[n];
        for (int i = 0; i < n; i++) {
            t[i] = snap[i].timestampMillis();
            m[i] = magnitude(snap[i]);
        }
        long tEnd = t[n - 1];

        int horizonStart = 0;
        while (horizonStart < n && t[horizonStart] < tEnd - horizonMs) {
            horizonStart++;
        }

        Assessment strongest = null;
        int i = n - 1;
        while (i >= horizonStart) {
            if (m[i] < impactWithFreeFall) {
                i--;
                continue;
            }
            // agrupa amostras elevadas consecutivas (separadas por < burstGapMs) numa única rajada
            int peak = i;
            int lastElevated = i;
            int j = i;
            while (j >= horizonStart) {
                if (m[j] >= impactWithFreeFall) {
                    lastElevated = j;
                    if (m[j] > m[peak]) {
                        peak = j;
                    }
                } else if (t[lastElevated] - t[j] > burstGapMs) {
                    break;
                }
                j--;
            }
            Result r = evaluate(snap, t, m, n, peak, tEnd);
            if (r.fall != null) {
                last = r.assessment;
                return r.fall;
            }
            if (strongest == null || r.assessment.phase() == Phase.IMPACT_PENDING) {
                strongest = r.assessment;
            }
            i = j;
        }

        last = strongest != null ? strongest : Assessment.normal();
        long ts = tEnd;
        return new Event(Event.EventType.INSUFFICIENT_EVIDENCE, ts, last.text());
    }

    private Result evaluate(Fix[] snap, long[] t, double[] m, int n, int p, long tEnd) {
        double peak = m[p];
        long tp = t[p];

        boolean freeFall = hasFreeFall(t, m, p);
        boolean strong = peak >= impactStrong;
        boolean weakButBacked = peak >= impactWithFreeFall && freeFall;
        if (!strong && !weakButBacked) {
            return Result.of(new Assessment(Phase.IMPACT_REJECTED, peak, tp, String.format(Locale.US,
                    "Pico de %.1f m/s² sem queda livre prévia — abaixo do limiar de impacto (%.0f)", peak, impactStrong)));
        }

        int elevatedNeighbors = 0;
        for (int k = Math.max(0, p - 2); k <= Math.min(n - 1, p + 2); k++) {
            if (k != p && m[k] >= 12.0) {
                elevatedNeighbors++;
            }
        }
        if (!freeFall && elevatedNeighbors == 0) {
            return Result.of(new Assessment(Phase.IMPACT_REJECTED, peak, tp, String.format(Locale.US,
                    "Pico isolado de %.1f m/s² (1 amostra, sem queda livre) — tratado como erro grosseiro do sensor", peak)));
        }

        long decideAt = tp + settleMs + stillWindowMs;
        if (tEnd < decideAt) {
            return Result.of(new Assessment(Phase.IMPACT_PENDING, peak, tp, String.format(Locale.US,
                    "Impacto de %.1f m/s²%s — aguardando %.1f s de imobilidade para confirmar",
                    peak, freeFall ? " após queda livre" : "", (decideAt - tEnd) / 1000.0)));
        }

        List<Fix> window = new ArrayList<>();
        for (int k = p; k < n; k++) {
            if (t[k] >= tp + settleMs && t[k] <= decideAt) {
                window.add(snap[k]);
            }
        }
        if (window.size() < minStillSamples) {
            return Result.of(new Assessment(Phase.IMPACT_REJECTED, peak, tp,
                    "Impacto detectado, mas há poucas amostras para confirmar a imobilidade"));
        }

        // Reconciliação como FILTRO: descarta amostras apontadas como erro grosseiro.
        List<Fix> usable = window;
        if (reconciler != null) {
            List<Fix> corrected = reconciler.reconcile(window).corrected();
            if (corrected != null && corrected.size() >= minStillSamples) {
                Set<Long> survivors = new HashSet<>();
                for (Fix f : corrected) {
                    survivors.add(f.timestampMillis());
                }
                List<Fix> kept = new ArrayList<>();
                for (Fix f : window) {
                    if (survivors.contains(f.timestampMillis())) {
                        kept.add(f);
                    }
                }
                if (kept.size() >= minStillSamples) {
                    usable = kept;
                }
            }
        }

        double sum = 0, sumSq = 0, speedSum = 0;
        int within = 0;
        for (Fix f : usable) {
            double mag = magnitude(f);
            sum += mag;
            sumSq += mag * mag;
            speedSum += f.reading().speedMetersPerSecond();
            if (Math.abs(mag - GRAVITY) <= stillBand) {
                within++;
            }
        }
        int cnt = usable.size();
        double mean = sum / cnt;
        double variance = Math.max(0.0, sumSq / cnt - mean * mean);
        double fraction = within / (double) cnt;
        double meanSpeed = speedSum / cnt;

        boolean still = variance <= stillVarianceMax && fraction >= 0.9 && meanSpeed <= stillSpeedMax;
        if (still) {
            String text = String.format(Locale.US,
                    "QUEDA: impacto de %.1f m/s²%s seguido de %.1f s de imobilidade (var=%.2f, v=%.2f m/s)",
                    peak, freeFall ? " após queda livre" : "", stillWindowMs / 1000.0, variance, meanSpeed);
            Assessment a = new Assessment(Phase.FALL_CONFIRMED, peak, tp, text);
            return new Result(a, new Event(Event.EventType.FALL, tp, text));
        }
        return Result.of(new Assessment(Phase.IMPACT_REJECTED, peak, tp, String.format(Locale.US,
                "Impacto de %.1f m/s² seguido de movimento (var=%.2f, v=%.2f m/s) — sem queda (tropeço/pulo)",
                peak, variance, meanSpeed)));
    }

    private boolean hasFreeFall(long[] t, double[] m, int p) {
        int run = 0;
        int best = 0;
        for (int k = p - 1; k >= 0 && t[p] - t[k] <= freeFallLookbackMs; k--) {
            if (m[k] < freeFallBelow) {
                run++;
                best = Math.max(best, run);
            } else {
                run = 0;
            }
        }
        return best >= freeFallMinSamples;
    }

    private static double magnitude(Fix f) {
        double x = f.reading().accelerationX();
        double y = f.reading().accelerationY();
        double z = f.reading().accelerationZ();
        return Math.sqrt(x * x + y * y + z * z);
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public String getName() {
        return "RuleEngine (assinatura)";
    }

    private record Result(Assessment assessment, Event fall) {
        static Result of(Assessment a) {
            return new Result(a, null);
        }
    }
}
