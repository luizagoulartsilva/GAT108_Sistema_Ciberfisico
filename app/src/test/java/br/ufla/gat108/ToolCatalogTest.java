package br.ufla.gat108;

import br.ufla.gat108.agent.AgentLoop;
import br.ufla.gat108.agent.InferenceEngine;
import br.ufla.gat108.agent.OutputValidator;
import br.ufla.gat108.agent.SignatureRuleEngine;
import br.ufla.gat108.agent.ToolCatalog;
import br.ufla.gat108.domain.Event;
import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.Track;
import br.ufla.gat108.simulation.ScenarioGenerator;
import br.ufla.gat108.simulation.ScenarioKind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Capacidade 8: catálogo com esquema, validador de saída e taxa de saída inválida sobre ≥ 100 decisões. */
class ToolCatalogTest {

    private final OutputValidator v = new OutputValidator();

    @Test
    @DisplayName("Catálogo declara as quatro ferramentas, incluindo a abstenção, com esquema JSON")
    void catalogHasFourToolsWithSchema() {
        assertEquals(4, ToolCatalog.all().size());
        String schema = ToolCatalog.schemaJson();
        System.out.println("=== CATÁLOGO DE FERRAMENTAS (esquema) ===\n" + schema);
        assertTrue(schema.contains("declarar_evidencia_insuficiente"));
        assertTrue(schema.contains("\"additionalProperties\": false"));
    }

    @Test
    @DisplayName("Validador aceita JSON cercado de texto e rejeita saídas fora do esquema")
    void validatorAcceptsAndRejects() {
        assertTrue(v.validate("modelo diz: {\"ferramenta\":\"registrar_queda\",\"argumentos\":{\"pico_ms2\":35.2,"
                + "\"instante_ms\":1000,\"confianca\":0.9,\"justificativa\":\"impacto\"}} fim").valid());
        String[] bad = {
                null, "", "sem json aqui", "{\"ferramenta\":\"registrar_queda\"",                         // vazio/sem objeto/truncado
                "{\"ferramenta\":\"apagar_tudo\",\"argumentos\":{}}",                                     // fora do catálogo
                "{\"ferramenta\":\"registrar_queda\",\"argumentos\":{\"pico_ms2\":35}}",                  // obrigatório ausente
                "{\"ferramenta\":\"registrar_queda\",\"argumentos\":{\"pico_ms2\":\"alto\",\"instante_ms\":1,\"confianca\":0.5,\"justificativa\":\"x\"}}",
                "{\"ferramenta\":\"registrar_queda\",\"argumentos\":{\"pico_ms2\":900,\"instante_ms\":1,\"confianca\":0.5,\"justificativa\":\"x\"}}",
                "{\"ferramenta\":\"registrar_queda\",\"argumentos\":{\"pico_ms2\":30,\"instante_ms\":1,\"confianca\":1.7,\"justificativa\":\"x\"}}",
                "{\"ferramenta\":\"registrar_queda\",\"argumentos\":{\"pico_ms2\":30,\"instante_ms\":1.5,\"confianca\":0.5,\"justificativa\":\"x\"}}",
                "{\"ferramenta\":\"seguir_monitorando\",\"argumentos\":{\"justificativa\":\"ok\",\"extra\":1}}",
        };
        for (String b : bad) {
            OutputValidator.Result r = v.validate(b);
            assertFalse(r.valid(), "deveria rejeitar: " + b);
            assertNotNull(r.error());
        }
    }

    /** Motor que imita um modelo de linguagem: 1 em cada 10 respostas sai malformada (semente fixa). */
    private static final class NoisyEngine implements InferenceEngine {
        final SignatureRuleEngine inner = new SignatureRuleEngine();
        final Random rnd = new Random(2026);
        int corrupted;

        @Override
        public Event infer(Track t) {
            return inner.infer(t);
        }

        @Override
        public String proposeToolCall(Track t) {
            String ok = ToolCatalog.fromEvent(inner.infer(t), t);
            if (rnd.nextInt(10) == 0) {
                corrupted++;
                switch (rnd.nextInt(4)) {
                    case 0: return "Claro! A pessoa parece bem.";                       // texto sem JSON
                    case 1: return ok.substring(0, ok.length() / 2);                     // truncado
                    case 2: return ok.replace("\"ferramenta\":\"", "\"ferramenta\":\"x_");  // ferramenta inventada
                    default: return "{\"ferramenta\":\"registrar_queda\",\"argumentos\":{\"pico_ms2\":-3}}";
                }
            }
            return "Resposta: " + ok;                                                    // JSON cercado de texto
        }

        @Override
        public boolean isAvailable() { return true; }

        @Override
        public String getName() { return "MotorRuidoso"; }
    }

    @Test
    @DisplayName("Taxa de saída inválida medida sobre ≥ 1000 decisões; toda saída corrompida é pega e o agente recua")
    void invalidRateOverManyDecisions() {
        NoisyEngine noisy = new NoisyEngine();
        AgentLoop agent = new AgentLoop(noisy, new SignatureRuleEngine(), 500, 15.0);
        agent.setBudgetMs(0);
        Track track = new Track(500);
        int decisions = 0, falls = 0;
        long t = 1_000_000L;
        for (int rep = 0; rep < 12; rep++) {
            for (ScenarioKind k : ScenarioKind.values()) {
                List<Fix> s = ScenarioGenerator.generate(k, t, -21.2, -44.9, 100 + rep);
                t = s.get(s.size() - 1).timestampMillis() + 1000;
                int i = 0;
                for (Fix f : s) {
                    track.append(f);
                    if (++i % 5 == 0) {
                        Event e = agent.decide(track);
                        decisions++;
                        if (e.type() == Event.EventType.FALL) falls++;
                    }
                }
            }
        }
        AgentLoop.EngineStats st = agent.statsSnapshot().get("MotorRuidoso");
        System.out.printf("=== TAXA DE SAÍDA INVÁLIDA ===%ndecisões=%d · respostas do motor=%d · corrompidas injetadas=%d · "
                        + "inválidas detectadas=%d (%.1f%%) · quedas emitidas=%d%n",
                decisions, st.valid + st.invalid, noisy.corrupted, st.invalid, st.invalidRate() * 100, falls);
        assertTrue(decisions >= 1000);
        assertEquals(noisy.corrupted, st.invalid, "toda saída corrompida precisa ser contada como inválida");
        assertTrue(falls > 0, "o agente segue detectando quedas apesar das saídas ruins");
    }
}
