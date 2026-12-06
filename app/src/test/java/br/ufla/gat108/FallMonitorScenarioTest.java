package br.ufla.gat108;

import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.Track;
import br.ufla.gat108.reconciliation.KinematicReconciler;
import br.ufla.gat108.realtime.Profiler;
import br.ufla.gat108.safety.AlertRequest;
import br.ufla.gat108.safety.AlertResult;
import br.ufla.gat108.safety.CheckInSession;
import br.ufla.gat108.safety.FallMonitor;
import br.ufla.gat108.safety.MonitorState;
import br.ufla.gat108.simulation.ScenarioGenerator;
import br.ufla.gat108.simulation.ScenarioKind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Fluxo completo dado → motor → confirmação → alerta, com relógio injetado (determinístico, semente fixa). */
class FallMonitorScenarioTest {

    private static final long T0 = 1_700_000_000_000L;

    private static class Spy implements FallMonitor.Callbacks {
        final List<AlertRequest> alerts = new ArrayList<>();
        int checkIns;
        final List<CheckInSession.Phase> outcomes = new ArrayList<>();
        public void onLog(String line) { }
        public void onCheckInStarted(long timeoutMs, String reason, boolean simulated) { checkIns++; }
        public void onCheckInFinished(CheckInSession.Phase outcome) { outcomes.add(outcome); }
        public AlertResult dispatchAlert(AlertRequest r) { alerts.add(r); return new AlertResult(1, 0, "ok"); }
    }

    private final Track track = new Track(500);
    private final Spy spy = new Spy();
    private final FallMonitor monitor = new FallMonitor(track, new KinematicReconciler(), new Profiler());

    /** Alimenta amostras e chama tick a cada 5 amostras (100 ms). Retorna o relógio ao final. */
    private long feed(List<Fix> samples, long respondSafeAtMs) {
        long now = 0;
        int i = 0;
        for (Fix f : samples) {
            track.append(f);
            now = f.timestampMillis();
            if (++i % 5 == 0) {
                monitor.tick(now);
                if (respondSafeAtMs > 0 && now >= respondSafeAtMs) {
                    monitor.userIsSafe(now);
                }
            }
        }
        return now;
    }

    @Test
    @DisplayName("queda real: abre a confirmação uma única vez e, sem resposta, envia exatamente um alerta")
    void fallWithoutResponseSendsExactlyOneAlert() {
        monitor.setCallbacks(spy);
        monitor.setTimeoutMs(5_000);
        monitor.start(T0);
        List<Fix> s = ScenarioGenerator.generate(ScenarioKind.FALL, T0, -21.225, -44.978, 42L);
        long end = feed(s, -1);
        // continua o relógio sem novas amostras relevantes até vencer o prazo
        for (long t = end; t < end + 8_000; t += 100) {
            monitor.tick(t);
        }
        assertEquals(1, spy.checkIns);
        assertEquals(1, spy.alerts.size());
        assertEquals(AlertRequest.Cause.TIMEOUT, spy.alerts.get(0).cause());
        assertTrue(spy.alerts.get(0).peakMs2() >= 28.0);
        assertNotNull(spy.alerts.get(0).location());
        assertEquals(MonitorState.ALERT_SENT, monitor.snapshot().state());
    }

    @Test
    @DisplayName("queda real: 'estou bem' dentro do prazo cancela o alerta")
    void fallWithSafeResponseSendsNothing() {
        monitor.setCallbacks(spy);
        monitor.setTimeoutMs(20_000);
        monitor.start(T0);
        List<Fix> s = ScenarioGenerator.generate(ScenarioKind.FALL, T0, -21.225, -44.978, 42L);
        long end = feed(s, T0 + 7_000);
        for (long t = end; t < end + 25_000; t += 100) {
            monitor.tick(t);
        }
        assertEquals(1, spy.checkIns);
        assertEquals(0, spy.alerts.size());
        assertEquals(List.of(CheckInSession.Phase.SAFE), spy.outcomes);
    }

    @Test
    @DisplayName("queda real: 'preciso de ajuda' dispara o alerta na hora, sem esperar o prazo")
    void manualHelpSendsImmediately() {
        monitor.setCallbacks(spy);
        monitor.setTimeoutMs(60_000);
        monitor.start(T0);
        List<Fix> s = ScenarioGenerator.generate(ScenarioKind.FALL, T0, -21.225, -44.978, 42L);
        long end = feed(s, -1);
        assertEquals(MonitorState.AWAITING_RESPONSE, monitor.snapshot().state());
        assertTrue(monitor.userNeedsHelp(end));
        assertEquals(1, spy.alerts.size());
        assertEquals(AlertRequest.Cause.MANUAL_HELP, spy.alerts.get(0).cause());
    }

    @Test
    @DisplayName("tropeço (impacto forte, mas continua andando) NÃO abre a confirmação")
    void stumbleDoesNotTrigger() {
        monitor.setCallbacks(spy);
        monitor.start(T0);
        feed(ScenarioGenerator.generate(ScenarioKind.STUMBLE, T0, -21.225, -44.978, 42L), -1);
        assertEquals(0, spy.checkIns);
        assertEquals(0, spy.alerts.size());
    }

    @Test
    @DisplayName("pico isolado de uma amostra (erro grosseiro) NÃO abre a confirmação, mesmo com o aparelho parado depois")
    void isolatedSpikeDoesNotTrigger() {
        monitor.setCallbacks(spy);
        monitor.start(T0);
        feed(ScenarioGenerator.generate(ScenarioKind.SPIKE, T0, -21.225, -44.978, 42L), -1);
        assertEquals(0, spy.checkIns);
    }

    @Test
    @DisplayName("caminhada normal não gera evento")
    void walkDoesNotTrigger() {
        monitor.setCallbacks(spy);
        monitor.start(T0);
        feed(ScenarioGenerator.generate(ScenarioKind.WALK, T0, -21.225, -44.978, 42L), -1);
        assertEquals(0, spy.checkIns);
        assertEquals(MonitorState.MONITORING, monitor.snapshot().state());
    }

    @Test
    @DisplayName("reprodução determinística: mesma semente, mesmo resultado em duas execuções")
    void deterministicReplay() {
        List<Fix> a = ScenarioGenerator.generate(ScenarioKind.FALL, T0, -21.225, -44.978, 7L);
        List<Fix> b = ScenarioGenerator.generate(ScenarioKind.FALL, T0, -21.225, -44.978, 7L);
        assertEquals(a, b);
    }

    @Test
    @DisplayName("exceção em callback nunca derruba o laço do agente")
    void callbackFailureIsContained() {
        monitor.setCallbacks(new Spy() {
            @Override public AlertResult dispatchAlert(AlertRequest r) { throw new IllegalStateException("sms falhou"); }
        });
        monitor.setTimeoutMs(5_000);
        monitor.start(T0);
        long end = feed(ScenarioGenerator.generate(ScenarioKind.FALL, T0, -21.225, -44.978, 42L), -1);
        for (long t = end; t < end + 8_000; t += 100) {
            monitor.tick(t);
        }
        assertEquals(MonitorState.ALERT_SENT, monitor.snapshot().state());
    }
}
