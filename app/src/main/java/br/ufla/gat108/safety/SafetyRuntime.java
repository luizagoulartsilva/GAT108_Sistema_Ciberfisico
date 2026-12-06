package br.ufla.gat108.safety;

import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.InvalidDomainException;
import br.ufla.gat108.domain.Track;
import br.ufla.gat108.realtime.Profiler;
import br.ufla.gat108.reconciliation.KinematicReconciler;
import br.ufla.gat108.simulation.ScenarioGenerator;
import br.ufla.gat108.simulation.ScenarioKind;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Estado compartilhado do processo: o MESMO Track, o MESMO monitor e o MESMO profiler são vistos pelo serviço
 * em primeiro plano, pela tela principal, pela tela de confirmação e pelo receptor da notificação.
 *
 * <p>Laboratório de cenários: enquanto um cenário sintético roda, as amostras reais do sensor são suspensas
 * (dois produtores no mesmo Track violariam a monotonicidade do carimbo) e o cenário percorre EXATAMENTE o
 * mesmo caminho do dado real — Track → reconciliação → agente → confirmação → alerta. O que muda é só a
 * origem das amostras, e tudo que sai dele é rotulado como simulação.</p>
 */
public final class SafetyRuntime {

    public static final double DEFAULT_LAT = -21.2250;   // Lavras/MG — só para cenários sem GPS real
    public static final double DEFAULT_LON = -44.9780;
    public static final long SCENARIO_SEED = 42L;

    private static final SafetyRuntime INSTANCE = new SafetyRuntime();

    public static SafetyRuntime get() {
        return INSTANCE;
    }

    private final Track track = new Track(500);          // 10 s a 50 Hz
    private final Profiler profiler = new Profiler();
    private final FallMonitor monitor = new FallMonitor(track, new KinematicReconciler(), profiler);
    private final AtomicInteger droppedSamples = new AtomicInteger();

    private final Object scenarioLock = new Object();
    private ScheduledExecutorService scenarioExecutor;
    private ScheduledFuture<?> scenarioFuture;
    private volatile boolean simulating;
    private volatile ScenarioKind activeScenario;
    private volatile double scenarioProgress;

    private SafetyRuntime() { }

    public Track track() { return track; }
    public Profiler profiler() { return profiler; }
    public FallMonitor monitor() { return monitor; }
    public int droppedSamples() { return droppedSamples.get(); }
    public boolean isSimulating() { return simulating; }
    public ScenarioKind activeScenario() { return activeScenario; }
    public double scenarioProgress() { return scenarioProgress; }

    /** Entrada das amostras reais. Retorna false se foram suspensas (cenário) ou se o carimbo não avançou. */
    public boolean appendReal(Fix fix) {
        if (simulating) {
            return false;
        }
        return appendSafely(fix);
    }

    private boolean appendSafely(Fix fix) {
        try {
            track.append(fix);
            return true;
        } catch (InvalidDomainException e) {
            droppedSamples.incrementAndGet();
            return false;
        }
    }

    /** Inicia um cenário em tempo real (50 Hz). Retorna false se já houver um em andamento. */
    public boolean startScenario(ScenarioKind kind) {
        synchronized (scenarioLock) {
            if (simulating) {
                return false;
            }
            Fix last = track.latest();
            long now = System.currentTimeMillis();
            long base = Math.max(now + 60, last == null ? 0 : last.timestampMillis() + ScenarioGenerator.PERIOD_MS);
            LocationEvidence loc = monitor.snapshot().lastLocation();
            double lat = loc != null ? loc.latitude() : DEFAULT_LAT;
            double lon = loc != null ? loc.longitude() : DEFAULT_LON;
            List<Fix> samples = ScenarioGenerator.generate(kind, base, lat, lon, SCENARIO_SEED);

            simulating = true;
            activeScenario = kind;
            scenarioProgress = 0;
            monitor.setSimulated(true);
            if (scenarioExecutor == null) {
                scenarioExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "scenario-feeder");
                    t.setDaemon(true);
                    return t;
                });
            }
            final int total = samples.size();
            final int[] idx = {0};
            scenarioFuture = scenarioExecutor.scheduleAtFixedRate(() -> {
                try {
                    if (idx[0] >= total) {
                        finishScenario();
                        return;
                    }
                    appendSafely(samples.get(idx[0]++));
                    scenarioProgress = idx[0] / (double) total;
                } catch (Throwable t) {
                    finishScenario();
                }
            }, Math.max(0, base - now), ScenarioGenerator.PERIOD_MS, TimeUnit.MILLISECONDS);
            return true;
        }
    }

    public void stopScenario() {
        finishScenario();
    }

    private void finishScenario() {
        synchronized (scenarioLock) {
            if (scenarioFuture != null) {
                scenarioFuture.cancel(false);
                scenarioFuture = null;
            }
            simulating = false;
            activeScenario = null;
            scenarioProgress = 0;
            monitor.setSimulated(false);
        }
    }
}
