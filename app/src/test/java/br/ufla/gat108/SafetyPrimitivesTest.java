package br.ufla.gat108;

import br.ufla.gat108.domain.InvalidDomainException;
import br.ufla.gat108.realtime.Profiler;
import br.ufla.gat108.realtime.RateMonotonicAnalyzer;
import br.ufla.gat108.realtime.RateMonotonicAnalyzer.TaskSpec;
import br.ufla.gat108.safety.AlertMessageComposer;
import br.ufla.gat108.safety.AlertRequest;
import br.ufla.gat108.safety.CheckInSession;
import br.ufla.gat108.safety.EmergencyContact;
import br.ufla.gat108.safety.LocationEvidence;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SafetyPrimitivesTest {

    @Test
    void checkInTimesOutAndRejectsLateAnswer() {
        CheckInSession s = new CheckInSession(1_000, 30_000, 900, 40, false, "x");
        assertEquals(29_000, s.remainingMs(2_000));
        assertEquals(CheckInSession.Phase.AWAITING, s.poll(30_999));
        assertEquals(CheckInSession.Phase.TIMED_OUT, s.poll(31_000));
        assertFalse(s.userIsSafe(31_001));
        assertFalse(s.userNeedsHelp(31_001));
    }

    @Test
    void checkInSafeIsFinal() {
        CheckInSession s = new CheckInSession(0, 10_000, 0, 40, false, "x");
        assertTrue(s.userIsSafe(5_000));
        assertEquals(CheckInSession.Phase.SAFE, s.poll(60_000));
    }

    @Test
    void contactValidation() {
        assertEquals("+5535999998888", new EmergencyContact(" Maria ", "+55 (35) 99999-8888").phone());
        assertThrows(InvalidDomainException.class, () -> new EmergencyContact("", "35999998888"));
        assertThrows(InvalidDomainException.class, () -> new EmergencyContact("Ana", "abc"));
        assertThrows(InvalidDomainException.class, () -> new EmergencyContact("Ana", "123"));
    }

    @Test
    @DisplayName("SMS: ASCII puro, com link do mapa e acurácia; sem GPS diz que a posição é desconhecida")
    void messageComposition() {
        long impact = 1_700_000_000_000L;
        AlertRequest withGps = new AlertRequest(AlertRequest.Cause.TIMEOUT, impact, 41, new LocationEvidence(-21.225, -44.978, 8, impact + 1_000), impact + 33_000, false);
        String m = AlertMessageComposer.compose("João Antônio", withGps, ZoneOffset.UTC);
        assertTrue(m.contains("Joao Antonio"));
        assertTrue(m.contains("https://maps.google.com/?q=-21.22500,-44.97800"));
        assertTrue(m.contains("ha 32 s"));
        assertTrue(m.chars().allMatch(c -> c < 128), m);

        AlertRequest noGps = new AlertRequest(AlertRequest.Cause.MANUAL_HELP, impact, 41, new LocationEvidence(0, 0, 100, impact), impact, true);
        String n = AlertMessageComposer.compose("", noGps, ZoneOffset.UTC);
        assertTrue(n.startsWith("[SIMULACAO]"));
        assertTrue(n.contains("Localizacao indisponivel"));
        assertFalse(n.contains("maps.google.com"));
    }

    @Test
    void profilerComputesStatsAndJitterWithConstantMemory() {
        Profiler p = new Profiler();
        for (int i = 1; i <= 2000; i++) {
            p.recordExecution("T", i * 1_000_000L / 1000);  // 0.001..2.0 ms
        }
        Profiler.TaskStats s = p.stats("T");
        assertEquals(2000, s.count());
        assertEquals(1.0005, s.meanMs(), 1e-3);
        assertEquals(2.0, s.maxMs(), 1e-9);
        assertTrue(s.p99Ms() >= s.p95Ms() && s.p95Ms() <= s.maxMs());
        long period = 20_000_000L;
        p.recordRelease("R", 0 + 1, period);
        p.recordRelease("R", period + 1 + 3_000_000L, period);   // 3 ms de atraso
        assertEquals(3.0, p.stats("R").jitterMaxMs(), 1e-6);
        assertFalse(p.stats("inexistente").hasData());
    }

    @Test
    @DisplayName("Rate Monotonic: tempo de resposta pelo ponto fixo; resultados ordenados por prioridade (menor período primeiro)")
    void rateMonotonicResponseTime() {
        // (T=30,C=10) prio 1 -> R=10 ; (T=40,C=10) prio 2 -> R=20 ; (T=50,C=12) prio 3 -> R: 12,32,42,52,52 > D=50
        RateMonotonicAnalyzer.Analysis a = RateMonotonicAnalyzer.analyze(List.of(
                new TaskSpec("A", 50, 50, 12), new TaskSpec("B", 40, 40, 10), new TaskSpec("C", 30, 30, 10)));
        assertEquals("C", a.results().get(0).spec().name());
        assertEquals(10.0, a.results().get(0).responseMs(), 1e-9);
        assertEquals(20.0, a.results().get(1).responseMs(), 1e-9);
        assertEquals(52.0, a.results().get(2).responseMs(), 1e-9);
        assertTrue(a.results().get(0).meetsDeadline());
        assertTrue(a.results().get(1).meetsDeadline());
        assertFalse(a.results().get(2).meetsDeadline());
        assertFalse(a.schedulable());
        assertEquals(12 / 50.0 + 10 / 40.0 + 10 / 30.0, a.utilization(), 1e-12);
    }

    @Test
    void rateMonotonicAcceptsLightSet() {
        RateMonotonicAnalyzer.Analysis a = RateMonotonicAnalyzer.analyze(List.of(
                new TaskSpec("T1", 20, 20, 1.0), new TaskSpec("T3", 100, 100, 6.0), new TaskSpec("T5", 100, 100, 8.0)));
        assertTrue(a.schedulable());
    }

    @Test
    void rateMonotonicDetectsOverload() {
        RateMonotonicAnalyzer.Analysis a = RateMonotonicAnalyzer.analyze(List.of(new TaskSpec("A", 10, 10, 6), new TaskSpec("B", 14, 14, 7)));
        assertFalse(a.schedulable());
    }

    @Test
    @DisplayName("regressão: predict() sem nenhum cluster aprendido não lança exceção")
    void predictBeforeAnyTrainingDoesNotThrow() {
        var p = new br.ufla.gat108.learning.LeaderClusterer().predict(new br.ufla.gat108.domain.Place(-21.2, -44.9, 1_700_000_000_000L), 10);
        assertFalse(p.isRoutine());
    }
}
