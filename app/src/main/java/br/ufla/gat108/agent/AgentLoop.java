package br.ufla.gat108.agent;

import br.ufla.gat108.contracts.AgentContract;
import br.ufla.gat108.domain.Event;
import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.Track;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Laço de agente de alto nível: Decidir -> Validar -> Abster-se (Capacidade 8).
 *
 * <ol>
 *   <li><b>Decidir</b>: o motor primário (modelo) roda numa thread própria com ORÇAMENTO de latência
 *       ({@link #budgetMs}); estourou, lançou exceção, sumiu o arquivo ou está pausado → recua para o motor
 *       determinístico, sem propagar exceção.</li>
 *   <li><b>Validar a saída</b>: toda resposta é uma chamada JSON do {@link ToolCatalog}, conferida pelo
 *       {@link OutputValidator}; saída inválida é CONTADA e descartada (recuo para o determinístico).</li>
 *   <li><b>Validar fisicamente</b>: queda precisa de pico corroborado no buffer; imobilidade precisa de
 *       velocidade baixa. Senão, abstenção.</li>
 *   <li><b>Abster-se</b>: se o modelo chama {@code declarar_evidencia_insuficiente}, a decisão passa ao piso
 *       determinístico.</li>
 * </ol>
 */
public class AgentLoop implements AgentContract {

    /** Contadores por motor — a "taxa de saída inválida" do relatório sai daqui. */
    public static final class EngineStats {
        public long calls, valid, invalid, timeouts, errors, declined, abstentions, falls;
        public long totalNanos;

        public double invalidRate() {
            long answered = valid + invalid;
            return answered == 0 ? 0.0 : invalid / (double) answered;
        }

        public double meanMs() {
            return calls == 0 ? 0.0 : totalNanos / 1e6 / calls;
        }

        EngineStats copy() {
            EngineStats c = new EngineStats();
            c.calls = calls; c.valid = valid; c.invalid = invalid; c.timeouts = timeouts; c.errors = errors;
            c.declined = declined; c.abstentions = abstentions; c.falls = falls; c.totalNanos = totalNanos;
            return c;
        }
    }

    /** Rastro da última decisão: o JSON que aparece na tela. */
    public record Trace(String engine, String rawOutput, boolean valid, String error, double latencyMs,
                        String note, String shadowEngine, String shadowOutput) { }

    private final InferenceEngine primaryEngine;
    private final InferenceEngine fallbackEngine;
    private final OutputValidator validator = new OutputValidator();
    private volatile String lastUsedEngineName = "None";
    private final int corroborationWindowSamples;
    private final double corroborationThreshold;
    private volatile long budgetMs = 50L;
    private volatile boolean shadowFallback;
    private volatile Trace lastTrace = new Trace("None", "", true, null, 0, "", null, null);
    private final Map<String, EngineStats> stats = new LinkedHashMap<>();
    private ExecutorService primaryExecutor;

    public AgentLoop() {
        this(null, new RuleEngine());
    }

    public AgentLoop(InferenceEngine primaryEngine, InferenceEngine fallbackEngine) {
        this(primaryEngine, fallbackEngine, 10, 20.0);
    }

    /**
     * @param corroborationWindowSamples quantas amostras recentes a validação consulta em busca do pico de impacto
     *                                   (padrão 10; um motor que decide ~2 s após o impacto precisa de janela maior)
     * @param corroborationThreshold     |a| mínima, em m/s², para corroborar uma queda (padrão 20)
     */
    public AgentLoop(InferenceEngine primaryEngine, InferenceEngine fallbackEngine,
                     int corroborationWindowSamples, double corroborationThreshold) {
        this.primaryEngine = primaryEngine;
        this.fallbackEngine = fallbackEngine != null ? fallbackEngine : new RuleEngine();
        this.corroborationWindowSamples = Math.max(1, corroborationWindowSamples);
        this.corroborationThreshold = corroborationThreshold;
    }

    /** Orçamento de latência do motor primário, em ms (0 = sem orçamento, chamada direta). */
    public void setBudgetMs(long ms) { this.budgetMs = Math.max(0, ms); }
    public long getBudgetMs() { return budgetMs; }

    /** Quando o modelo decide, roda também o determinístico "à sombra" para comparação na tela. */
    public void setShadowFallback(boolean on) { this.shadowFallback = on; }

    public Trace lastTrace() { return lastTrace; }

    public Map<String, EngineStats> statsSnapshot() {
        synchronized (stats) {
            Map<String, EngineStats> c = new LinkedHashMap<>();
            for (Map.Entry<String, EngineStats> e : stats.entrySet()) {
                c.put(e.getKey(), e.getValue().copy());
            }
            return c;
        }
    }

    public void resetStats() {
        synchronized (stats) {
            stats.clear();
        }
    }

    private EngineStats st(InferenceEngine e) {
        synchronized (stats) {
            return stats.computeIfAbsent(e.getName(), k -> new EngineStats());
        }
    }

    @Override
    public Event decide(Track track) {
        try {
            return doDecide(track);
        } catch (Throwable t) {
            // o laço nunca propaga exceção
            lastUsedEngineName = "None";
            return new Event(Event.EventType.INSUFFICIENT_EVIDENCE, Math.max(0, System.currentTimeMillis()),
                    "Abstenção: falha interna do agente (" + t.getClass().getSimpleName() + ")");
        }
    }

    private Event doDecide(Track track) {
        // Estágio 0: Verificação de evidência mínima no buffer
        if (track == null || track.size() == 0) {
            lastUsedEngineName = "None";
            return new Event(Event.EventType.INSUFFICIENT_EVIDENCE, System.currentTimeMillis(),
                    "Abstenção: Buffer de trajetória ausente ou vazio");
        }
        Fix latest = track.latest();
        if (latest == null || latest.reading() == null) {
            lastUsedEngineName = "None";
            return new Event(Event.EventType.INSUFFICIENT_EVIDENCE, System.currentTimeMillis(),
                    "Abstenção: Amostra inercial mais recente é nula");
        }
        long ts = latest.timestampMillis();

        // Estágio 1: Decidir (primário com orçamento) e validar a saída estruturada
        Event candidate = null;
        InferenceEngine activeEngine = null;
        String note = "";

        if (primaryEngine != null) {
            Attempt a = attempt(primaryEngine, track, true);
            if (a.result != null && a.result.valid()) {
                OutputValidator.ToolCall call = a.result.call();
                if (call.isAbstention()) {
                    note = "modelo absteve-se → piso determinístico";
                    lastTrace = new Trace(primaryEngine.getName(), a.raw, true, null, a.ms, note, null, null);
                } else {
                    candidate = call.toEvent(ts);
                    activeEngine = primaryEngine;
                    lastTrace = new Trace(primaryEngine.getName(), a.raw, true, null, a.ms, "", null, null);
                }
            } else if (a.reason != null) {
                note = a.reason + " → recuo para " + fallbackEngine.getName();
                lastTrace = new Trace(primaryEngine.getName(), a.raw == null ? "" : a.raw, false, a.reason, a.ms, note, null, null);
            }
        }

        if (candidate == null) {
            Attempt b = attempt(fallbackEngine, track, false);
            activeEngine = fallbackEngine;
            if (b.result != null && b.result.valid()) {
                candidate = b.result.call().toEvent(ts);
            }
            lastTrace = new Trace(fallbackEngine.getName(), b.raw == null ? "" : b.raw,
                    b.result != null && b.result.valid(), b.reason, b.ms, note, null, null);
        } else if (shadowFallback) {
            Attempt s = attempt(fallbackEngine, track, false);
            Trace t = lastTrace;
            lastTrace = new Trace(t.engine(), t.rawOutput(), t.valid(), t.error(), t.latencyMs(), t.note(),
                    fallbackEngine.getName(), s.raw);
        }

        lastUsedEngineName = activeEngine != null ? activeEngine.getName() : "None";

        if (candidate == null) {
            return new Event(Event.EventType.INSUFFICIENT_EVIDENCE, ts,
                    "Abstenção: Nenhum motor de inferência produziu candidato válido");
        }

        // Estágio 2: Validação física e corroboração de sensores
        return validateCandidate(candidate, track);
    }

    private static final class Attempt {
        String raw;
        OutputValidator.Result result;
        String reason;
        double ms;
    }

    private Attempt attempt(InferenceEngine engine, Track track, boolean withBudget) {
        Attempt a = new Attempt();
        EngineStats s = st(engine);
        long t0 = System.nanoTime();
        try {
            if (!engine.isAvailable()) {
                a.reason = "motor indisponível (modelo removido ou pausado)";
                synchronized (stats) { s.declined++; }
                return a;
            }
            if (withBudget && budgetMs > 0) {
                Future<String> f = executor().submit(() -> engine.proposeToolCall(track));
                try {
                    a.raw = f.get(budgetMs, TimeUnit.MILLISECONDS);
                } catch (TimeoutException te) {
                    f.cancel(true);
                    a.reason = "orçamento de " + budgetMs + " ms estourado";
                    synchronized (stats) { s.calls++; s.timeouts++; }
                    return a;
                }
            } else {
                a.raw = engine.proposeToolCall(track);
            }
        } catch (Throwable e) {
            Throwable c = e.getCause() != null ? e.getCause() : e;
            a.reason = "exceção no motor: " + c.getClass().getSimpleName();
            synchronized (stats) { s.calls++; s.errors++; }
            return a;
        } finally {
            a.ms = (System.nanoTime() - t0) / 1e6;
        }
        synchronized (stats) {
            s.calls++;
            s.totalNanos += (long) (a.ms * 1e6);
        }
        if (a.raw == null) {
            a.reason = "motor não respondeu";
            synchronized (stats) { s.declined++; }
            return a;
        }
        a.result = validator.validate(a.raw);
        synchronized (stats) {
            if (a.result.valid()) {
                s.valid++;
                if (a.result.call().isAbstention()) {
                    s.abstentions++;
                } else if (ToolCatalog.QUEDA.equals(a.result.call().tool())) {
                    s.falls++;
                }
            } else {
                s.invalid++;
                a.reason = "saída inválida: " + a.result.error();
            }
        }
        return a;
    }

    private synchronized ExecutorService executor() {
        if (primaryExecutor == null) {
            primaryExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "agent-model");
                t.setDaemon(true);
                return t;
            });
        }
        return primaryExecutor;
    }

    /** Recria a thread do modelo (usada após estouro de orçamento que deixou a thread presa). */
    public synchronized void shutdown() {
        if (primaryExecutor != null) {
            primaryExecutor.shutdownNow();
            primaryExecutor = null;
        }
    }

    /**
     * Valida a decisão candidata contra as evidências cinemáticas reais do sensor no Track.
     */
    private Event validateCandidate(Event candidate, Track track) {
        if (candidate.type() == Event.EventType.FALL) {
            List<Fix> window = track.getLatestWindow(Math.min(corroborationWindowSamples, track.size()));
            boolean hasImpactCorroboration = false;
            for (Fix f : window) {
                double ax = f.reading().accelerationX();
                double ay = f.reading().accelerationY();
                double az = f.reading().accelerationZ();
                double mag = Math.sqrt(ax * ax + ay * ay + az * az);
                if (mag >= corroborationThreshold) {
                    hasImpactCorroboration = true;
                    break;
                }
            }
            if (!hasImpactCorroboration) {
                return new Event(Event.EventType.INSUFFICIENT_EVIDENCE, candidate.occurredAtMillis(),
                        "Abstenção por validação: Modelo indicou queda, mas os sensores não registraram pico de impacto");
            }
        } else if (candidate.type() == Event.EventType.IMMOBILITY) {
            Fix latest = track.latest();
            if (latest != null && latest.reading() != null && latest.reading().speedMetersPerSecond() > 1.2) {
                return new Event(Event.EventType.INSUFFICIENT_EVIDENCE, candidate.occurredAtMillis(),
                        "Abstenção por validação: Modelo indicou imobilidade, mas a velocidade GNSS é > 1.2 m/s");
            }
        }
        return candidate;
    }

    public String getLastUsedEngineName() {
        return lastUsedEngineName;
    }

    public InferenceEngine getPrimaryEngine() {
        return primaryEngine;
    }

    public InferenceEngine getFallbackEngine() {
        return fallbackEngine;
    }
}
