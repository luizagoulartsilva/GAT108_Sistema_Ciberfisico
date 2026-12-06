package br.ufla.gat108;

import br.ufla.gat108.simulation.BlindTrial;
import br.ufla.gat108.simulation.SpeedupBenchmark;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Capacidade 10: ensaio cego com as quatro métricas nos dois motores e speedup medido com 5 repetições. */
class BlindTrialAndSpeedupTest {

    @Test
    @DisplayName("Ensaio cego: 400 cenários retidos, quatro métricas por motor, separação congelada")
    void blindTrialBothEngines(@TempDir Path dir) throws Exception {
        List<BlindTrial.Metrics> ms = BlindTrial.run(dir.resolve("modelo.json").toFile(), 400);
        System.out.println("=== ENSAIO CEGO (ajuste: sementes " + BlindTrial.TRAIN_FROM + "–" + (BlindTrial.TRAIN_TO - 1)
                + "; avaliação: " + BlindTrial.TEST_FROM + "–" + (BlindTrial.TEST_FROM + 399) + "; congelado em " + BlindTrial.FROZEN_AT + ") ===");
        System.out.println(BlindTrial.HEADER);
        for (BlindTrial.Metrics m : ms) {
            System.out.println(m.row());
            assertEquals(400, m.n());
            assertTrue(m.decisions() >= 100);
        }
        BlindTrial.Metrics rule = ms.get(1), model = ms.get(2);
        assertTrue(rule.f1() > 0.5 && model.f1() > 0.5);
    }

    @Test
    @DisplayName("Speedup: 1/2/4 threads × 5 repetições, P estimado em [0, 1]")
    void speedupFiveReps(@TempDir Path dir) throws Exception {
        File f = dir.resolve("modelo.json").toFile();
        BlindTrial.run(f, 5);
        SpeedupBenchmark.Result r = SpeedupBenchmark.measure(new int[]{1, 2, 4}, 5, 60, f);
        System.out.println(r.table());
        for (SpeedupBenchmark.Point p : r.points()) {
            assertEquals(5, p.wallMs().length);
        }
        assertTrue(r.parallelFraction() >= 0 && r.parallelFraction() <= 1);
    }
}
