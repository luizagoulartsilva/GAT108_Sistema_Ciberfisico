package br.ufla.gat108.safety;

import br.ufla.gat108.agent.FallModel;
import br.ufla.gat108.agent.FallModelEngine;
import br.ufla.gat108.cooperation.FleetNode;
import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.InvalidDomainException;
import br.ufla.gat108.domain.Track;
import br.ufla.gat108.learning.FallModelTrainer;
import br.ufla.gat108.realtime.Profiler;
import br.ufla.gat108.realtime.ThermalGovernor;
import br.ufla.gat108.reconciliation.KinematicReconciler;
import br.ufla.gat108.simulation.ScenarioGenerator;
import br.ufla.gat108.simulation.ScenarioKind;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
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
    public static final String MODEL_FILE = "modelo_queda.json";

    private final FallModelEngine modelEngine = new FallModelEngine(null);
    {
        // no aparelho real o modelo sintético passa pelo veto físico (ver FallModelEngine.setFieldVeto)
        modelEngine.setFieldVeto(true);
    }
    private final FallMonitor monitor = new FallMonitor(track, new KinematicReconciler(), profiler, modelEngine);
    private final ThermalGovernor thermal = new ThermalGovernor();
    private volatile double thermalSimOffsetC;
    private volatile FleetNode fleet;
    private volatile File filesDir;
    private final AtomicInteger droppedSamples = new AtomicInteger();

    private final Object scenarioLock = new Object();
    private ScheduledExecutorService scenarioExecutor;
    private ScheduledFuture<?> scenarioFuture;
    private volatile boolean simulating;
    private volatile ScenarioKind activeScenario;
    private volatile double scenarioProgress;

    private SafetyRuntime() { }

    /** Chamado pela Activity e pelo serviço com o diretório privado do app (onde mora o arquivo do modelo). */
    public synchronized void init(File appFilesDir, String deviceLabel) {
        if (filesDir != null) {
            return;
        }
        filesDir = appFilesDir;
        modelEngine.setModelFile(new File(appFilesDir, MODEL_FILE));
        String id = (deviceLabel == null || deviceLabel.isEmpty() ? "no" : deviceLabel.replaceAll("[^A-Za-z0-9]", ""))
                + "-" + Integer.toHexString((int) (System.nanoTime() & 0xfff));
        fleet = new FleetNode(id, FleetNode.DEFAULT_PORT, System::currentTimeMillis);
        fleet.setLog(line -> monitor.note(line, System.currentTimeMillis()));
        monitor.setFallListener((impactAt, peak, where, sim) -> {
            FleetNode f = fleet;
            if (f == null) {
                return;
            }
            double lat = where != null ? where.latitude() : DEFAULT_LAT;
            double lon = where != null ? where.longitude() : DEFAULT_LON;
            f.recordLocalAlert(impactAt, lat, lon, peak);
            if (!f.peers().isEmpty()) {
                // rede fora da thread do agente: o envio não pode atrasar a T3
                new Thread(() -> f.broadcastAlert(new FleetNode.Alert(f.id(), impactAt, lat, lon, peak)), "fleet-send").start();
            }
        });
    }

    public FallModelEngine modelEngine() { return modelEngine; }
    public ThermalGovernor thermal() { return thermal; }
    public FleetNode fleet() { return fleet; }
    public double thermalSimOffsetC() { return thermalSimOffsetC; }
    public void setThermalSimOffsetC(double c) { thermalSimOffsetC = Math.max(0, Math.min(15, c)); }

    private volatile boolean heatingSim;
    /** Aquecimento simulado para a demonstração: o deslocamento sobe 1 °C a cada leitura (2 s) até +12 °C. */
    public void setHeatingSim(boolean on) { heatingSim = on; }
    public boolean heatingSim() { return heatingSim; }

    /** Um passo da malha térmica (chamado pelo serviço a cada 2 s). Devolve o nível resultante. */
    public ThermalGovernor.Level thermalStep(double batteryTempC, long nowMs) {
        double off = thermalSimOffsetC;
        off = heatingSim ? Math.min(12, off + 1.0) : Math.max(0, off - 1.0);
        thermalSimOffsetC = off;
        ThermalGovernor.Level lv = thermal.update(batteryTempC + off, nowMs);
        modelEngine.setPaused(!lv.modelAllowed, lv.modelAllowed ? "" : "malha térmica (nível " + lv + ")");
        for (String line : thermal.drainTransitions()) {
            monitor.note(line + (off > 0 ? String.format(Locale.US, " [inclui +%.0f °C simulados]", off) : ""), nowMs);
        }
        return lv;
    }

    public boolean modelInstalled() {
        File f = modelEngine.modelFile();
        return f != null && f.isFile();
    }

    /**
     * "Ligar modelo": treina a regressão logística no aparelho (sementes de ajuste do ensaio cego, ~1 s) e grava
     * o arquivo. Chamar fora da thread principal.
     */
    public String installModel() {
        File f = modelEngine.modelFile();
        if (f == null) {
            return "Diretório do app ainda não conhecido";
        }
        try {
            long t0 = System.nanoTime();
            String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
            FallModel m = FallModelTrainer.train(br.ufla.gat108.simulation.BlindTrial.TRAIN_FROM,
                    br.ufla.gat108.simulation.BlindTrial.TRAIN_TO, stamp);
            m.save(f);
            String msg = String.format(Locale.US, "Modelo treinado no aparelho em %.0f ms (%d exemplos) e gravado em %s (%d bytes)",
                    (System.nanoTime() - t0) / 1e6, m.trainSamples(), f.getName(), f.length());
            monitor.note(msg, System.currentTimeMillis());
            return msg;
        } catch (Exception e) {
            return "Falha ao treinar/gravar o modelo: " + e.getMessage();
        }
    }

    /** "DESLIGAR o modelo em execução": apaga o arquivo. O agente recua para o determinístico no próximo ciclo. */
    public String removeModel() {
        File f = modelEngine.modelFile();
        boolean ok = f != null && f.isFile() && f.delete();
        String msg = ok ? "Arquivo do modelo APAGADO com o monitor rodando — próximo ciclo segue pelo motor determinístico"
                : "Nenhum arquivo de modelo para apagar";
        monitor.note(msg, System.currentTimeMillis());
        return msg;
    }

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
