package br.ufla.gat108.safety;

import br.ufla.gat108.agent.AgentLoop;
import br.ufla.gat108.agent.FallModelEngine;
import br.ufla.gat108.agent.SignatureRuleEngine;
import br.ufla.gat108.contracts.ReconciliationContract;
import br.ufla.gat108.domain.Event;
import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.Place;
import br.ufla.gat108.domain.RoutinePrediction;
import br.ufla.gat108.domain.Track;
import br.ufla.gat108.learning.LeaderClusterer;
import br.ufla.gat108.realtime.Profiler;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Camada 3 em campo: liga Track → reconciliação → agente → confirmação do usuário → alerta.
 * {@link #tick(long)} é chamado a cada 100 ms (tarefa T3). Todo o tempo de parede é injetado
 * ({@code nowMs}); as decisões de queda usam o carimbo das amostras, de modo que o mesmo código
 * roda em campo, no emulador e em testes de unidade determinísticos.
 *
 * <p>Nunca propaga exceção: falha interna vira linha de log e o laço segue (requisito da Capacidade 8).</p>
 */
public final class FallMonitor {

    /** Efeitos colaterais da plataforma (notificação, SMS, log) atrás de uma interface — testável com fakes. */
    public interface Callbacks {
        void onLog(String line);
        void onCheckInStarted(long timeoutMs, String reason, boolean simulated);
        void onCheckInFinished(CheckInSession.Phase outcome);
        AlertResult dispatchAlert(AlertRequest request);
    }

    /** Ouvinte de queda confirmada pelo agente (a frota usa para avisar os outros nós). */
    public interface FallListener {
        void onFall(long impactAtMs, double peakMs2, LocationEvidence where, boolean simulated);
    }

    private static final Callbacks NO_OP = new Callbacks() {
        public void onLog(String line) { }
        public void onCheckInStarted(long timeoutMs, String reason, boolean simulated) { }
        public void onCheckInFinished(CheckInSession.Phase outcome) { }
        public AlertResult dispatchAlert(AlertRequest request) { return AlertResult.none("sem despachante"); }
    };

    private static final int LOG_CAPACITY = 120;
    private static final long SAFE_BANNER_MS = 6_000L;
    private static final long ALERT_BANNER_MS = 60_000L;
    private static final long COOLDOWN_MS = 10_000L;
    private static final int RECON_WINDOW = 25;

    private final Track track;
    private final SignatureRuleEngine engine;
    private final FallModelEngine modelEngine;
    private final AgentLoop agent;
    private volatile FallListener fallListener;
    private String lastEngineLogged = "";
    private final ReconciliationContract reconciler;
    private final Profiler profiler;
    private final LeaderClusterer clusterer = new LeaderClusterer();
    private final ArrayDeque<String> log = new ArrayDeque<>();
    private final DateTimeFormatter clock = DateTimeFormatter.ofPattern("HH:mm:ss");

    private volatile Callbacks callbacks = NO_OP;
    private volatile MonitorSnapshot snapshot;
    private volatile boolean simulated;
    private volatile long timeoutMs = 30_000L;

    private boolean running;
    private CheckInSession session;
    private long lastHandledImpactMs = Long.MIN_VALUE;
    private MonitorState bannerState = MonitorState.MONITORING;
    private String bannerHeadline = "";
    private String bannerDetail = "";
    private long bannerUntilMs;
    /** Última posição REAL do GNSS. Amostras de cenário simulado nunca a sobrescrevem. */
    private LocationEvidence lastLocation;
    /** Posição dos cenários simulados (só para alertas marcados como [SIMULAÇÃO]). */
    private LocationEvidence simLocation;
    private String lastAlert = "Nenhum alerta enviado";
    private long lastTickMs = -1;
    private long stationaryMs;
    private long lastLearnAtMs;
    private String learning = "Rotina: aguardando parada ≥ 10 s com GPS";

    public FallMonitor(Track track, ReconciliationContract reconciler, Profiler profiler) {
        this(track, reconciler, profiler, null);
    }

    /**
     * @param modelEngine motor com modelo (primário). null = só o determinístico (como na AV1).
     */
    public FallMonitor(Track track, ReconciliationContract reconciler, Profiler profiler, FallModelEngine modelEngine) {
        this.track = track;
        this.reconciler = reconciler;
        this.profiler = profiler;
        this.engine = new SignatureRuleEngine(reconciler);
        this.modelEngine = modelEngine;
        // janela de corroboração = o buffer inteiro; a decisão sai ~2 s depois do impacto.
        // Corroboração física: 18 m/s², como na AV1 (com 15 m/s² o app ficou sensível demais no aparelho real).
        this.agent = new AgentLoop(modelEngine, engine, Math.max(1, track.capacity()), 18.0);
        this.agent.setBudgetMs(50);
        this.agent.setShadowFallback(true);
        this.snapshot = MonitorSnapshot.stopped(track.capacity());
    }

    public FallModelEngine modelEngine() { return modelEngine; }
    public void setFallListener(FallListener l) { this.fallListener = l; }

    public void setCallbacks(Callbacks cb) { this.callbacks = cb != null ? cb : NO_OP; }
    public void setSimulated(boolean value) { this.simulated = value; }
    public void setTimeoutMs(long ms) { this.timeoutMs = Math.max(5_000L, ms); }
    public long timeoutMs() { return timeoutMs; }
    public MonitorSnapshot snapshot() { return snapshot; }
    public AgentLoop agent() { return agent; }
    public SignatureRuleEngine engine() { return engine; }

    public List<String> recentLog() {
        synchronized (log) {
            return new ArrayList<>(log);
        }
    }

    public void clearLog() {
        synchronized (log) {
            log.clear();
        }
    }

    /** Registra uma nota no log do pipeline (usada pela UI para marcar o início de um cenário). */
    public void note(String message, long nowMs) {
        log(message, nowMs);
    }

    public synchronized void start(long nowMs) {
        running = true;
        lastTickMs = -1;
        log("Monitoramento iniciado (motor: " + engine.getName() + ")", nowMs);
    }

    public synchronized void stop(long nowMs) {
        running = false;
        if (session != null && session.phase() == CheckInSession.Phase.AWAITING) {
            // parar durante a confirmação não pode engolir um possível acidente: dispara o alerta
            finishSession(CheckInSession.Phase.TIMED_OUT, nowMs);
        }
        log("Monitoramento parado", nowMs);
        snapshot = MonitorSnapshot.stopped(track.capacity());
    }

    /** "Estou bem" — chamado pela tela de confirmação ou pela ação da notificação. */
    public synchronized boolean userIsSafe(long nowMs) {
        if (session != null && session.userIsSafe(nowMs)) {
            finishSession(CheckInSession.Phase.SAFE, nowMs);
            return true;
        }
        return false;
    }

    /** "Preciso de ajuda" — alerta imediato. */
    public synchronized boolean userNeedsHelp(long nowMs) {
        if (session != null && session.userNeedsHelp(nowMs)) {
            finishSession(CheckInSession.Phase.HELP_REQUESTED, nowMs);
            return true;
        }
        return false;
    }

    public synchronized MonitorSnapshot tick(long nowMs) {
        try {
            doTick(nowMs);
        } catch (Throwable t) {
            log("Falha interna no agente (ignorada): " + t, nowMs);
        }
        return snapshot;
    }

    private void doTick(long nowMs) {
        if (!running) {
            return;
        }
        long t0 = System.nanoTime();
        Fix[] snap = track.snapshot();
        if (snap.length == 0) {
            publish(nowMs, null, 0, 0, 0, 0, 0);
            return;
        }
        Fix latest = snap[snap.length - 1];
        long dt = lastTickMs < 0 ? 100 : Math.max(0, nowMs - lastTickMs);
        lastTickMs = nowMs;

        double magNow = magnitude(latest);
        double peak = 0;
        long from = latest.timestampMillis() - 5_000L;
        for (Fix f : snap) {
            if (f.timestampMillis() >= from) {
                peak = Math.max(peak, magnitude(f));
            }
        }

        // reconciliação ao vivo (telemetria do resíduo antes/depois e erros grosseiros)
        double before = 0, after = 0;
        int gross = 0;
        long r0 = System.nanoTime();
        List<Fix> recent = track.getLatestWindow(Math.min(RECON_WINDOW, snap.length));
        if (recent.size() >= 3) {
            ReconciliationContract.ReconciliationResult rr = reconciler.reconcile(recent);
            before = rr.residualBefore();
            after = rr.residualAfter();
            gross = rr.grossErrorsDetected();
        }
        profiler.recordExecution("T4 WLS", System.nanoTime() - r0);

        double lat = latest.reading().latitude();
        double lon = latest.reading().longitude();
        if (LocationEvidence.isValid(lat, lon)) {
            LocationEvidence here = new LocationEvidence(lat, lon, latest.reading().positionAccuracyMeters(), latest.timestampMillis());
            if (simulated) {
                simLocation = here;
            } else {
                lastLocation = here;
            }
        }

        try {
            updateLearning(latest, snap, dt, nowMs);
        } catch (RuntimeException e) {
            // o aprendizado de rotina é acessório: sua falha jamais pode atrasar a detecção de queda
            log("Aprendizado de rotina falhou (ignorado): " + e.getMessage(), nowMs);
        }

        if (session != null) {
            CheckInSession.Phase ph = session.poll(nowMs);
            if (ph == CheckInSession.Phase.TIMED_OUT) {
                finishSession(ph, nowMs);
            }
        }

        if (session == null) {
            Event decision = agent.decide(track);
            String used = agent.getLastUsedEngineName();
            if (!used.equals(lastEngineLogged)) {
                AgentLoop.Trace tr = agent.lastTrace();
                String why = tr.note() == null || tr.note().isEmpty() ? "" : " (" + tr.note() + ")";
                log("Motor ativo: " + (lastEngineLogged.isEmpty() ? "—" : lastEngineLogged) + " → " + used + why, nowMs);
                lastEngineLogged = used;
            }
            if (decision.type() == Event.EventType.FALL
                    && decision.occurredAtMillis() > lastHandledImpactMs + COOLDOWN_MS) {
                startSession(decision, nowMs);
            }
        }

        publish(nowMs, latest, magNow, peak, before, after, gross);
        profiler.recordExecution("T3 Agente", System.nanoTime() - t0);
    }

    private void startSession(Event decision, long nowMs) {
        lastHandledImpactMs = decision.occurredAtMillis();
        double peak = 0;
        for (Fix f : track.snapshot()) {
            if (Math.abs(f.timestampMillis() - decision.occurredAtMillis()) <= 300) {
                peak = Math.max(peak, magnitude(f));
            }
        }
        session = new CheckInSession(nowMs, timeoutMs, decision.occurredAtMillis(), peak, simulated, decision.explanation());
        log((simulated ? "[SIMULAÇÃO] " : "") + decision.explanation(), nowMs);
        log("Aguardando confirmação do usuário por " + (timeoutMs / 1000) + " s", nowMs);
        AgentLoop.Trace tr = agent.lastTrace();
        log("Chamada de ferramenta (" + tr.engine() + "): " + tr.rawOutput(), nowMs);
        callbacks.onCheckInStarted(timeoutMs, decision.explanation(), simulated);
        FallListener fl = fallListener;
        if (fl != null) {
            try {
                fl.onFall(decision.occurredAtMillis(), session.peakMs2(), locationFor(simulated), simulated);
            } catch (RuntimeException e) {
                log("Aviso à frota falhou (ignorado): " + e.getMessage(), nowMs);
            }
        }
    }

    private void finishSession(CheckInSession.Phase outcome, long nowMs) {
        CheckInSession s = session;
        session = null;
        if (s == null) {
            return;
        }
        callbacks.onCheckInFinished(outcome);
        if (outcome == CheckInSession.Phase.SAFE) {
            log("Usuário confirmou que está bem — nenhum alerta enviado", nowMs);
            setBanner(MonitorState.SAFE_CONFIRMED, "Tudo bem registrado",
                    "Você confirmou que está bem. Nenhum alerta foi enviado.", nowMs + SAFE_BANNER_MS);
            return;
        }
        AlertRequest.Cause cause = outcome == CheckInSession.Phase.HELP_REQUESTED
                ? AlertRequest.Cause.MANUAL_HELP : AlertRequest.Cause.TIMEOUT;
        AlertRequest req = new AlertRequest(cause, s.impactAtMs(), s.peakMs2(), locationFor(s.simulated()), nowMs, s.simulated());
        AlertResult res;
        try {
            res = callbacks.dispatchAlert(req);
        } catch (Throwable t) {
            res = AlertResult.none("falha no despacho: " + t);
        }
        String why = cause == AlertRequest.Cause.TIMEOUT ? "sem resposta em " + (s.deadlineMs() - s.startedAtMs()) / 1000 + " s" : "pedido manual";
        lastAlert = String.format(Locale.US, "%s — %s: %s", stamp(nowMs), why, res.detail());
        log((s.simulated() ? "[SIMULAÇÃO] " : "") + "ALERTA (" + why + "): " + res.detail(), nowMs);
        setBanner(MonitorState.ALERT_SENT, s.simulated() ? "Alerta simulado" : "Alerta enviado",
                res.detail(), nowMs + ALERT_BANNER_MS);
    }

    private void setBanner(MonitorState st, String headline, String detail, long until) {
        bannerState = st;
        bannerHeadline = headline;
        bannerDetail = detail;
        bannerUntilMs = until;
    }

    private void updateLearning(Fix latest, Fix[] snap, long dtMs, long nowMs) {
        int n = Math.min(RECON_WINDOW, snap.length);
        double sum = 0, sumSq = 0, speed = 0;
        for (int i = snap.length - n; i < snap.length; i++) {
            double m = magnitude(snap[i]);
            sum += m;
            sumSq += m * m;
            speed += snap[i].reading().speedMetersPerSecond();
        }
        double mean = sum / n;
        double var = Math.max(0, sumSq / n - mean * mean);
        boolean stationary = n >= 10 && var <= 0.3 && speed / n <= 0.3;
        stationaryMs = stationary ? stationaryMs + dtMs : 0;
        if (stationaryMs >= 10_000L && lastLocation != null && nowMs - lastLearnAtMs >= 10_000L) {
            lastLearnAtMs = nowMs;
            Place place = new Place(lastLocation.latitude(), lastLocation.longitude(), latest.timestampMillis());
            RoutinePrediction p = clusterer.predict(place, stationaryMs / 1000.0);
            clusterer.trainIncremental(place, stationaryMs / 1000.0);
            learning = String.format(Locale.US, "Rotina: %d lugar(es) aprendido(s) — parada atual %s",
                    clusterer.activeClusterCount(), p.isRoutine() ? "rotineira" : "nova/incomum");
        }
    }

    private void publish(long nowMs, Fix latest, double magNow, double peak, double before, double after, int gross) {
        MonitorState st;
        String headline;
        String detail;
        long remaining = 0;
        SignatureRuleEngine.Assessment a = engine.lastAssessment();
        if (session != null) {
            st = MonitorState.AWAITING_RESPONSE;
            headline = "Queda detectada — você está bem?";
            detail = session.reason();
            remaining = session.remainingMs(nowMs);
        } else if (nowMs < bannerUntilMs) {
            st = bannerState;
            headline = bannerHeadline;
            detail = bannerDetail;
        } else if (a.phase() == SignatureRuleEngine.Phase.IMPACT_PENDING) {
            st = MonitorState.IMPACT_PENDING;
            headline = "Impacto detectado";
            detail = a.text();
        } else {
            st = MonitorState.MONITORING;
            headline = latest == null ? "Aguardando primeira leitura" : "Monitorando";
            detail = a.phase() == SignatureRuleEngine.Phase.IMPACT_REJECTED ? "Último impacto descartado: " + a.text() : a.text();
        }
        double speed = latest == null ? 0 : latest.reading().speedMetersPerSecond();
        snapshot = new MonitorSnapshot(st, headline, detail, magNow, peak, speed, before, after, gross,
                agent.getLastUsedEngineName(), track.size(), track.capacity(), remaining, timeoutMs,
                session != null ? session.simulated() : simulated, locationFor(session != null ? session.simulated() : simulated), learning, lastAlert);
    }

    /** Alerta real usa só a posição real; alerta simulado usa a do cenário (ou a real, se não houver). */
    private LocationEvidence locationFor(boolean sim) {
        if (sim && simLocation != null) {
            return simLocation;
        }
        return lastLocation;
    }

    private void log(String msg, long nowMs) {
        String line = stamp(nowMs) + "  " + msg;
        synchronized (log) {
            if (log.size() >= LOG_CAPACITY) {
                log.removeFirst();
            }
            log.addLast(line);
        }
        callbacks.onLog(line);
    }

    private String stamp(long ms) {
        return clock.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()));
    }

    private static double magnitude(Fix f) {
        double x = f.reading().accelerationX(), y = f.reading().accelerationY(), z = f.reading().accelerationZ();
        return Math.sqrt(x * x + y * y + z * z);
    }
}
