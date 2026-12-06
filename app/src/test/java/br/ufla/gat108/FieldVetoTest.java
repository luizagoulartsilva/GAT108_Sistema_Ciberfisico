package br.ufla.gat108;

import br.ufla.gat108.agent.AgentLoop;
import br.ufla.gat108.agent.FallModelEngine;
import br.ufla.gat108.agent.SignatureRuleEngine;
import br.ufla.gat108.domain.Event;
import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.SensorReading;
import br.ufla.gat108.domain.Track;
import br.ufla.gat108.learning.FallModelTrainer;
import br.ufla.gat108.simulation.BlindTrial;
import br.ufla.gat108.simulation.ScenarioGenerator;
import br.ufla.gat108.simulation.ScenarioKind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Teste de campo: no celular real, girar o aparelho na mão e apoiá-lo com força na mesa disparava alertas
 * pelo modelo sintético. O veto físico bloqueia esse caso e mantém a queda de verdade.
 */
class FieldVetoTest {

    private static final double G = 9.81;

    /** 3 s na mão, giro de ~80° em 0,4 s com batida de 16–22 m/s² ao apoiar, 7 s parado na mesa. */
    static List<Fix> tiltAndSetDown(long t0, long seed) {
        Random r = new Random(seed);
        List<Fix> out = new ArrayList<>();
        long t = t0;
        for (int i = 0; i < 150; i++, t += 20) {                    // na mão: pequenas oscilações
            out.add(fix(t, 0.4 * r.nextGaussian(), G * Math.sin(Math.toRadians(40)) + 0.4 * r.nextGaussian(),
                    G * Math.cos(Math.toRadians(40)) + 0.4 * r.nextGaussian()));
        }
        for (int i = 0; i < 20; i++, t += 20) {                     // giro rápido de 40° para -40° (80°)
            double ang = Math.toRadians(40 - 80.0 * i / 19);
            double boost = 1.0 + 0.5 * Math.sin(Math.PI * i / 19);  // aceleração da mão durante o giro
            out.add(fix(t, 0.8 * r.nextGaussian(), G * boost * Math.sin(ang), G * boost * Math.cos(ang)));
        }
        double ang = Math.toRadians(-40);
        double peak = 16 + 6 * r.nextDouble();                       // batida ao apoiar: 16–22 m/s²
        out.add(fix(t, 1.0, 0.7 * peak * Math.sin(ang), 0.7 * peak * Math.cos(ang))); t += 20;
        out.add(fix(t, 1.0, peak * Math.sin(ang), peak * Math.cos(ang))); t += 20;
        out.add(fix(t, 0.5, 0.55 * peak * Math.sin(ang), 0.55 * peak * Math.cos(ang))); t += 20;
        for (int i = 0; i < 350; i++, t += 20) {                    // parado na mesa
            out.add(fix(t, 0.05 * r.nextGaussian(), G * Math.sin(ang) + 0.05 * r.nextGaussian(),
                    G * Math.cos(ang) + 0.05 * r.nextGaussian()));
        }
        return out;
    }

    private static Fix fix(long t, double ax, double ay, double az) {
        return new Fix(t, new SensorReading(t, ax, ay, az, 0, -21.5, -45.4, 0.15, 6.0, 0.1));
    }

    private static int falls(AgentLoop agent, List<Fix> s) {
        Track track = new Track(500);
        int n = 0, i = 0;
        long lastImpact = Long.MIN_VALUE;
        for (Fix f : s) {
            track.append(f);
            if (++i % 5 == 0) {
                Event e = agent.decide(track);
                if (e.type() == Event.EventType.FALL && e.occurredAtMillis() > lastImpact + 10_000) {
                    n++;
                    lastImpact = e.occurredAtMillis();
                }
            }
        }
        return n;
    }

    @Test
    @DisplayName("Girar e apoiar o celular: sem veto o modelo alerta; com veto (app) não alerta; queda real segue detectada")
    void vetoBlocksHandlingButKeepsRealFall(@TempDir Path dir) throws Exception {
        File f = dir.resolve("modelo_queda.json").toFile();
        FallModelTrainer.train(BlindTrial.TRAIN_FROM, BlindTrial.TRAIN_TO, "teste").save(f);

        int semVeto = 0, comVeto = 0;
        for (long seed = 1; seed <= 20; seed++) {
            List<Fix> handling = tiltAndSetDown(1_000_000L, seed);
            FallModelEngine raw = new FallModelEngine(f);
            semVeto += falls(new AgentLoop(raw, new SignatureRuleEngine(), 500, 15.0), handling);
            FallModelEngine vetoed = new FallModelEngine(f);
            vetoed.setFieldVeto(true);
            comVeto += falls(new AgentLoop(vetoed, new SignatureRuleEngine(), 500, 18.0), handling);
        }
        System.out.println("Manuseio (20 repetições): alertas sem veto = " + semVeto + ", com veto = " + comVeto);
        assertTrue(comVeto == 0, "com o veto físico, manusear o celular não pode gerar alerta");

        FallModelEngine vetoed = new FallModelEngine(f);
        vetoed.setFieldVeto(true);
        AgentLoop app = new AgentLoop(vetoed, new SignatureRuleEngine(), 500, 18.0);
        List<Fix> fall = ScenarioGenerator.generate(ScenarioKind.FALL, 1_000_000L, -21.5, -45.4, 42L);
        assertTrue(falls(app, fall) >= 1, "a queda simulada continua sendo detectada com o veto");
        assertFalse(falls(app, ScenarioGenerator.generate(ScenarioKind.WALK, 2_000_000L, -21.5, -45.4, 3L)) > 0);
    }
}
