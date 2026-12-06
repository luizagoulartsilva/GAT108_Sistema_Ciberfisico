package br.ufla.gat108.simulation;

import br.ufla.gat108.agent.AgentLoop;
import br.ufla.gat108.agent.FallModel;
import br.ufla.gat108.agent.FallModelEngine;
import br.ufla.gat108.agent.InferenceEngine;
import br.ufla.gat108.agent.RuleEngine;
import br.ufla.gat108.agent.SignatureRuleEngine;
import br.ufla.gat108.domain.Event;
import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.Track;
import br.ufla.gat108.reconciliation.KinematicReconciler;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

/**
 * Ensaio cego (Capacidade 10). Separação congelada ANTES de olhar resultados:
 * <ul>
 *   <li>ajuste (treino do modelo): sementes {@value #TRAIN_FROM} .. {@value #TRAIN_TO}-1;</li>
 *   <li>avaliação (retido): sementes {@value #TEST_FROM} .. {@value #TEST_FROM}+n-1, nunca usadas no ajuste;</li>
 *   <li>data de congelamento da separação: {@value #FROZEN_AT}.</li>
 * </ul>
 * Cada cenário é reproduzido amostra a amostra num {@link Track} de 500 posições e o motor decide a cada
 * 100 ms (como a T3). Um cenário "alertou" se alguma decisão foi FALL. Os mesmos dados para todos os motores.
 */
public final class BlindTrial {

    public static final long TRAIN_FROM = 1L;
    public static final long TRAIN_TO = 801L;
    public static final long TEST_FROM = 100_000L;
    public static final String FROZEN_AT = "2026-12-06";
    public static final long PERIOD_MS = 20L;

    public record Metrics(String engine, int tp, int fp, int tn, int fn, long decisions, long invalid,
                          long abstentions, double meanDecisionMs) {
        public int n() { return tp + fp + tn + fn; }
        public double accuracy() { return (tp + tn) / (double) Math.max(1, n()); }
        public double precision() { return tp + fp == 0 ? 0 : tp / (double) (tp + fp); }
        public double recall() { return tp + fn == 0 ? 0 : tp / (double) (tp + fn); }
        public double f1() {
            double p = precision(), r = recall();
            return p + r == 0 ? 0 : 2 * p * r / (p + r);
        }
        public double invalidRate() { return decisions == 0 ? 0 : invalid / (double) decisions; }

        public String row() {
            return String.format(Locale.US, "| %-34s | %3d | %3d | %3d | %3d | %5.1f%% | %5.1f%% | %5.1f%% | %5.1f%% | %6d | %4d | %.3f ms |",
                    engine, tp, fp, tn, fn, accuracy() * 100, precision() * 100, recall() * 100, f1() * 100,
                    decisions, invalid, meanDecisionMs);
        }
    }

    public static final String HEADER =
            "| Motor                              |  VP |  FP |  VN |  FN | Acurác.| Precis.| Sensib.|   F1   | decisões | inválid. | t/decisão |\n"
            + "|------------------------------------|-----|-----|-----|-----|--------|--------|--------|--------|----------|----------|-----------|";

    private BlindTrial() { }

    public static List<VariedScenarioGenerator.Labeled> heldOut(int n) {
        List<VariedScenarioGenerator.Labeled> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(VariedScenarioGenerator.generate(TEST_FROM + i, 1_000_000L, PERIOD_MS));
        }
        return out;
    }

    /** Resultado por cenário (para o speedup e para auditoria). */
    public record Outcome(boolean alerted, long decisions, long invalid, long abstentions, long nanos) { }

    /** Reproduz um cenário pelo agente criado por {@code agentFactory}. */
    public static Outcome replay(VariedScenarioGenerator.Labeled sc, Supplier<AgentLoop> agentFactory) {
        AgentLoop agent = agentFactory.get();
        Track track = new Track(500);
        boolean alerted = false;
        long decisions = 0;
        long t0 = System.nanoTime();
        int i = 0;
        for (Fix f : sc.samples()) {
            track.append(f);
            if (++i % 5 == 0) {
                Event e = agent.decide(track);
                decisions++;
                if (e.type() == Event.EventType.FALL) {
                    alerted = true;
                }
            }
        }
        long nanos = System.nanoTime() - t0;
        long inv = 0, abst = 0;
        for (AgentLoop.EngineStats s : agent.statsSnapshot().values()) {
            inv += s.invalid;
            abst += s.abstentions;
        }
        agent.shutdown();
        return new Outcome(alerted, decisions, inv, abst, nanos);
    }

    public static Metrics evaluate(String name, List<VariedScenarioGenerator.Labeled> data, Supplier<AgentLoop> factory, int threads) {
        List<Outcome> outs = new ArrayList<>();
        if (threads <= 1) {
            for (VariedScenarioGenerator.Labeled sc : data) {
                outs.add(replay(sc, factory));
            }
        } else {
            ExecutorService ex = Executors.newFixedThreadPool(threads);
            try {
                List<Future<Outcome>> fs = new ArrayList<>();
                for (VariedScenarioGenerator.Labeled sc : data) {
                    fs.add(ex.submit(() -> replay(sc, factory)));
                }
                for (Future<Outcome> f : fs) {
                    outs.add(f.get());
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            } finally {
                ex.shutdownNow();
            }
        }
        int tp = 0, fp = 0, tn = 0, fn = 0;
        long dec = 0, inv = 0, abst = 0, nanos = 0;
        for (int k = 0; k < data.size(); k++) {
            boolean truth = data.get(k).fall();
            Outcome o = outs.get(k);
            if (o.alerted() && truth) tp++;
            else if (o.alerted()) fp++;
            else if (truth) fn++;
            else tn++;
            dec += o.decisions();
            inv += o.invalid();
            abst += o.abstentions();
            nanos += o.nanos();
        }
        return new Metrics(name, tp, fp, tn, fn, dec, inv, abst, dec == 0 ? 0 : nanos / 1e6 / dec);
    }

    /** Fábricas dos motores comparados. {@code modelFile} precisa existir para os dois últimos. */
    public static Map<String, Supplier<AgentLoop>> engines(File modelFile) {
        Map<String, Supplier<AgentLoop>> m = new LinkedHashMap<>();
        m.put("RuleEngine AV1 (limiar 28 m/s²)", () -> loop(null, new RuleEngine()));
        m.put("SignatureRuleEngine (determinístico)", () -> loop(null, new SignatureRuleEngine(new KinematicReconciler())));
        m.put("Modelo logístico (sozinho)", () -> loop(null, new FallModelEngine(modelFile)));
        m.put("Modelo + piso determinístico (app)", () -> loop(new FallModelEngine(modelFile), new SignatureRuleEngine(new KinematicReconciler())));
        m.put("Modelo + veto físico + piso (app no celular)", () -> {
            FallModelEngine e = new FallModelEngine(modelFile);
            e.setFieldVeto(true);
            AgentLoop a = new AgentLoop(e, new SignatureRuleEngine(new KinematicReconciler()), 500, 18.0);
            a.setBudgetMs(0);
            return a;
        });
        return m;
    }

    private static AgentLoop loop(InferenceEngine primary, InferenceEngine fallback) {
        AgentLoop a = new AgentLoop(primary, fallback, 500, 15.0);
        a.setBudgetMs(0);   // no ensaio o tempo é medido à parte; orçamento é testado no AgentContractTest
        return a;
    }

    /** Roda o ensaio completo. Treina o modelo com as sementes de ajuste se o arquivo não existir. */
    public static List<Metrics> run(File modelFile, int n) throws Exception {
        if (!modelFile.isFile()) {
            FallModel m = br.ufla.gat108.learning.FallModelTrainer.train(TRAIN_FROM, TRAIN_TO, FROZEN_AT);
            m.save(modelFile);
        }
        List<VariedScenarioGenerator.Labeled> data = heldOut(n);
        List<Metrics> out = new ArrayList<>();
        int threads = Math.max(1, Runtime.getRuntime().availableProcessors());
        for (Map.Entry<String, Supplier<AgentLoop>> e : engines(modelFile).entrySet()) {
            out.add(evaluate(e.getKey(), data, e.getValue(), threads));
        }
        return out;
    }
}
