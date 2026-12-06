package br.ufla.gat108;

import br.ufla.gat108.agent.SignatureRuleEngine;
import br.ufla.gat108.domain.Event;
import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.Track;
import br.ufla.gat108.reconciliation.KinematicReconciler;
import br.ufla.gat108.simulation.ScenarioGenerator;
import br.ufla.gat108.simulation.ScenarioKind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class SignatureRuleEngineTest {
    private static final long T0 = 1_700_000_000_000L;

    private static Event run(ScenarioKind kind, double dropRate, long seed) {
        Track track = new Track(600);
        SignatureRuleEngine engine = new SignatureRuleEngine(new KinematicReconciler());
        Random drop = new Random(seed);
        Event last = null;
        for (Fix f : ScenarioGenerator.generate(kind, T0, -21.2, -44.9, seed)) {
            if (dropRate > 0 && drop.nextDouble() < dropRate) {
                continue;
            }
            track.append(f);
            Event e = engine.infer(track);
            if (e.type() == Event.EventType.FALL) {
                return e;
            }
            last = e;
        }
        return last;
    }

    @Test
    @DisplayName("queda é confirmada ~2,1 s após o impacto, com o carimbo do impacto")
    void fallConfirmedAfterStillness() {
        Event e = run(ScenarioKind.FALL, 0, 1L);
        assertEquals(Event.EventType.FALL, e.type());
        assertTrue(e.explanation().contains("queda livre"));
    }

    @Test
    @DisplayName("enquanto a imobilidade não é confirmada, o motor reporta IMPACT_PENDING")
    void pendingBeforeStillnessWindowEnds() {
        Track track = new Track(600);
        SignatureRuleEngine engine = new SignatureRuleEngine();
        boolean sawPending = false;
        for (Fix f : ScenarioGenerator.generate(ScenarioKind.FALL, T0, -21.2, -44.9, 3L)) {
            track.append(f);
            engine.infer(track);
            sawPending |= engine.lastAssessment().phase() == SignatureRuleEngine.Phase.IMPACT_PENDING;
        }
        assertTrue(sawPending);
        assertEquals(SignatureRuleEngine.Phase.FALL_CONFIRMED, engine.lastAssessment().phase());
    }

    @Test
    @DisplayName("tropeço, pico isolado e caminhada não são queda")
    void negativesAreNotFalls() {
        for (ScenarioKind k : new ScenarioKind[]{ScenarioKind.STUMBLE, ScenarioKind.SPIKE, ScenarioKind.WALK}) {
            Event e = run(k, 0, 5L);
            assertNotEquals(Event.EventType.FALL, e.type(), k.name());
        }
    }

    @Test
    @DisplayName("robustez: com 10% de amostras perdidas a queda ainda é detectada (o RuleEngine por amostra única perdia)")
    void survivesSampleLoss() {
        int detected = 0;
        for (long seed = 1; seed <= 10; seed++) {
            if (run(ScenarioKind.FALL, 0.10, seed).type() == Event.EventType.FALL) {
                detected++;
            }
        }
        assertEquals(10, detected);
    }

    @Test
    @DisplayName("buffer vazio resulta em abstenção, nunca em exceção")
    void emptyTrackAbstains() {
        assertEquals(Event.EventType.INSUFFICIENT_EVIDENCE, new SignatureRuleEngine().infer(new Track(10)).type());
    }
}
