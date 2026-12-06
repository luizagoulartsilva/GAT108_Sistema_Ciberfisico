package br.ufla.gat108;

import br.ufla.gat108.agent.AgentLoop;
import br.ufla.gat108.agent.FallModel;
import br.ufla.gat108.agent.FallModelEngine;
import br.ufla.gat108.agent.InferenceEngine;
import br.ufla.gat108.agent.SignatureRuleEngine;
import br.ufla.gat108.domain.Event;
import br.ufla.gat108.domain.Fix;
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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Capacidade 8: o modelo real roda, é removido EM EXECUÇÃO e o sistema segue pelo determinístico. */
class ModelSubstitutionTest {

    @Test
    @DisplayName("Modelo decide; arquivo apagado no meio do fluxo; RuleEngine assume sem exceção")
    void removeModelWhileRunning(@TempDir Path dir) throws Exception {
        File f = dir.resolve("modelo_queda.json").toFile();
        FallModelTrainer.train(BlindTrial.TRAIN_FROM, 201, "teste").save(f);
        FallModelEngine model = new FallModelEngine(f);
        AgentLoop agent = new AgentLoop(model, new SignatureRuleEngine(), 500, 15.0);
        Track track = new Track(500);

        List<Fix> fall1 = ScenarioGenerator.generate(ScenarioKind.FALL, 1_000_000L, -21.2, -44.9, 42L);
        boolean modelFall = feed(agent, track, fall1);
        assertTrue(modelFall, "a queda deve ser detectada com o modelo ligado");
        assertTrue(agent.statsSnapshot().get(model.getName()).valid > 0);
        System.out.println("Com modelo: " + agent.lastTrace());

        assertTrue(f.delete(), "apaga o arquivo do modelo com o laço rodando");
        assertFalse(model.isAvailable());

        long t = fall1.get(fall1.size() - 1).timestampMillis() + 2000;
        List<Fix> fall2 = ScenarioGenerator.generate(ScenarioKind.FALL, t, -21.2, -44.9, 7L);
        boolean ruleFall = feed(agent, track, fall2);
        assertTrue(ruleFall, "sem o modelo, a queda continua sendo detectada pelo determinístico");
        assertEquals("RuleEngine (assinatura)", agent.getLastUsedEngineName());
        System.out.println("Sem modelo: " + agent.lastTrace());
    }

    private static boolean feed(AgentLoop agent, Track track, List<Fix> s) {
        boolean fall = false;
        int i = 0;
        for (Fix f : s) {
            track.append(f);
            if (++i % 5 == 0 && agent.decide(track).type() == Event.EventType.FALL) {
                fall = true;
            }
        }
        return fall;
    }

    @Test
    @DisplayName("Orçamento de latência: motor lento é cortado em 50 ms e o determinístico responde")
    void latencyBudgetCutsSlowEngine() {
        InferenceEngine slow = new InferenceEngine() {
            public Event infer(Track t) {
                try {
                    Thread.sleep(400);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return new Event(Event.EventType.FALL, 1, "lento");
            }
            public boolean isAvailable() { return true; }
            public String getName() { return "Lento"; }
        };
        AgentLoop agent = new AgentLoop(slow, new SignatureRuleEngine());
        agent.setBudgetMs(50);
        Track track = new Track(10);
        for (Fix f : ScenarioGenerator.generate(ScenarioKind.WALK, 1000, -21.2, -44.9, 1L).subList(0, 10)) {
            track.append(f);
        }
        long t0 = System.nanoTime();
        Event e = agent.decide(track);
        double ms = (System.nanoTime() - t0) / 1e6;
        assertTrue(ms < 200, "a decisão não pode esperar o motor lento: " + ms + " ms");
        assertEquals(1, agent.statsSnapshot().get("Lento").timeouts);
        assertEquals("RuleEngine (assinatura)", agent.getLastUsedEngineName());
        assertEquals(Event.EventType.INSUFFICIENT_EVIDENCE, e.type());
        System.out.printf("Orçamento: decisão em %.1f ms com motor de 400 ms → %s%n", ms, agent.lastTrace().note());
        agent.shutdown();
    }

    @Test
    @DisplayName("Arquivo de modelo corrompido = modelo indisponível (sem exceção)")
    void corruptedModelIsUnavailable(@TempDir Path dir) throws Exception {
        File f = dir.resolve("m.json").toFile();
        java.nio.file.Files.write(f.toPath(), "{lixo".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertFalse(new FallModelEngine(f).isAvailable());
        FallModel m = FallModelTrainer.train(1, 50, "x");
        assertEquals(m.toJson(), FallModel.fromJson(m.toJson()).toJson());
    }
}
