package br.ufla.gat108.realtime;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Malha térmica (requisito "Aquecimento" e "Proteção do aparelho"). Grandeza medida: temperatura da bateria
 * (°C, {@code BatteryManager.EXTRA_TEMPERATURE}). Parâmetro reconfigurado: período da tarefa T1 (aquisição)
 * e a liberação do motor com modelo. Controle por patamares com histerese, para não oscilar na fronteira:
 *
 * <pre>
 *  nível    sobe quando   desce quando   T1      modelo
 *  NORMAL        —          T &lt; 37,5    20 ms   liberado
 *  MORNO     T ≥ 39,0       T &lt; 40,5    40 ms   liberado
 *  QUENTE    T ≥ 42,0          —         50 ms   PAUSADO (só RuleEngine)
 * </pre>
 * Mesmo no nível QUENTE a detecção de queda continua (25→20 Hz bastam para o impacto de ~60 ms e para a janela
 * de imobilidade de 1,5 s); o que se sacrifica primeiro é o modelo, que é acessório.
 */
public final class ThermalGovernor {

    public enum Level {
        NORMAL(20, true), MORNO(40, true), QUENTE(50, false);

        public final long t1PeriodMs;
        public final boolean modelAllowed;

        Level(long p, boolean m) {
            this.t1PeriodMs = p;
            this.modelAllowed = m;
        }
    }

    public static final double UP_MORNO = 39.0, UP_QUENTE = 42.0, DOWN_NORMAL = 37.5, DOWN_MORNO = 40.5;

    public record Sample(long atMs, double tempC, Level level) { }

    private Level level = Level.NORMAL;
    private double lastTemp = Double.NaN;
    private final ArrayDeque<Sample> history = new ArrayDeque<>();
    private final ArrayDeque<String> transitions = new ArrayDeque<>();
    private static final int CAP = 720;

    /** Atualiza com uma nova leitura; devolve o nível (possivelmente novo). Leituras não finitas são ignoradas. */
    public synchronized Level update(double tempC, long nowMs) {
        if (!Double.isFinite(tempC)) {
            return level;
        }
        lastTemp = tempC;
        Level next = next(level, tempC);
        if (next != level) {
            String line = String.format(Locale.US, "Malha térmica: %.1f °C → %s (T1 %d → %d ms, modelo %s)",
                    tempC, next, level.t1PeriodMs, next.t1PeriodMs, next.modelAllowed ? "liberado" : "PAUSADO");
            transitions.addLast(line);
            if (transitions.size() > 50) {
                transitions.removeFirst();
            }
            level = next;
        }
        history.addLast(new Sample(nowMs, tempC, level));
        if (history.size() > CAP) {
            history.removeFirst();
        }
        return level;
    }

    /** Lei de controle pura (sem estado além do nível atual) — testável e plotável. */
    public static Level next(Level cur, double t) {
        switch (cur) {
            case NORMAL:
                if (t >= UP_QUENTE) return Level.QUENTE;
                if (t >= UP_MORNO) return Level.MORNO;
                return Level.NORMAL;
            case MORNO:
                if (t >= UP_QUENTE) return Level.QUENTE;
                if (t < DOWN_NORMAL) return Level.NORMAL;
                return Level.MORNO;
            default:
                if (t < DOWN_NORMAL) return Level.NORMAL;
                if (t < DOWN_MORNO) return Level.MORNO;
                return Level.QUENTE;
        }
    }

    public synchronized Level level() { return level; }
    public synchronized double lastTemp() { return lastTemp; }
    public synchronized List<Sample> history() { return new ArrayList<>(history); }

    /** Transições pendentes desde a última chamada (para o log do monitor). */
    public synchronized List<String> drainTransitions() {
        List<String> out = new ArrayList<>(transitions);
        transitions.clear();
        return out;
    }

    /**
     * Planta térmica de 1ª ordem para o ensaio em bancada (simulação, não medição):
     * τ·dT/dt = T_amb + Δ_ext + k_cpu·carga − T, com carga ∝ taxa de T1 e +1 se o modelo roda.
     * Usada para gerar a curva malha aberta × malha fechada do relatório.
     */
    public static final class Plant {
        public double temp;
        public final double ambient, tauS, kCpu;

        public Plant(double t0, double ambient, double tauS, double kCpu) {
            this.temp = t0;
            this.ambient = ambient;
            this.tauS = tauS;
            this.kCpu = kCpu;
        }

        public void step(double dtS, long t1PeriodMs, boolean modelOn, double externalC) {
            double load = (20.0 / t1PeriodMs) + (modelOn ? 0.6 : 0.0);
            double target = ambient + externalC + kCpu * load;
            temp += dtS / tauS * (target - temp);
        }
    }
}
