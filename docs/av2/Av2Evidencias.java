import br.ufla.gat108.agent.*;
import br.ufla.gat108.cooperation.FleetNode;
import br.ufla.gat108.domain.*;
import br.ufla.gat108.learning.FallModelTrainer;
import br.ufla.gat108.realtime.ThermalGovernor;
import br.ufla.gat108.reconciliation.KinematicReconciler;
import br.ufla.gat108.simulation.*;

import java.io.*;
import java.util.*;
import java.util.function.Supplier;

/**
 * Gera os CSV de evidência da AV2 (ensaio cego, speedup, malha térmica, frota, troca de motor).
 * Uso (a partir das classes compiladas do app + org.json):
 *   java -cp <classes>:json.jar Av2Evidencias docs/av2/dados
 * Depois: python docs/av2/gerar_graficos_av2.py
 */
public class Av2Evidencias {
    static PrintWriter csv(File dir, String name) throws IOException {
        return new PrintWriter(new FileWriter(new File(dir, name)));
    }

    public static void main(String[] a) throws Exception {
        File dir = new File(a.length > 0 ? a[0] : "dados");
        dir.mkdirs();
        File model = new File(dir, "modelo_queda.json");
        model.delete();
        FallModelTrainer.train(BlindTrial.TRAIN_FROM, BlindTrial.TRAIN_TO, BlindTrial.FROZEN_AT).save(model);

        // 1. ensaio cego
        List<VariedScenarioGenerator.Labeled> data = BlindTrial.heldOut(400);
        try (PrintWriter w = csv(dir, "ensaio_cego.csv"); PrintWriter k = csv(dir, "ensaio_cego_por_tipo.csv")) {
            w.println("motor,vp,fp,vn,fn,acuracia,precisao,sensibilidade,f1,decisoes,invalidas,abstencoes,ms_por_decisao");
            k.println("motor,tipo,queda_real,n,alertas");
            for (Map.Entry<String, Supplier<AgentLoop>> e : BlindTrial.engines(model).entrySet()) {
                BlindTrial.Metrics m = BlindTrial.evaluate(e.getKey(), data, e.getValue(), 4);
                w.printf(Locale.US, "%s,%d,%d,%d,%d,%.4f,%.4f,%.4f,%.4f,%d,%d,%d,%.4f%n", e.getKey(), m.tp(), m.fp(), m.tn(), m.fn(),
                        m.accuracy(), m.precision(), m.recall(), m.f1(), m.decisions(), m.invalid(), m.abstentions(), m.meanDecisionMs());
                Map<VariedScenarioGenerator.Kind, int[]> by = new TreeMap<>();
                for (VariedScenarioGenerator.Labeled sc : data) {
                    int[] c = by.computeIfAbsent(sc.kind(), z -> new int[2]);
                    c[0]++;
                    if (BlindTrial.replay(sc, e.getValue()).alerted()) c[1]++;
                }
                for (var x : by.entrySet()) k.printf("%s,%s,%b,%d,%d%n", e.getKey(), x.getKey(), x.getKey().fall, x.getValue()[0], x.getValue()[1]);
                System.out.println(m.row());
            }
        }
        // 2. speedup
        SpeedupBenchmark.Result r = SpeedupBenchmark.measure(new int[]{1, 2, 3, 4, 6, 8}, 5, 200, model);
        try (PrintWriter w = csv(dir, "speedup.csv")) {
            w.println("threads,repeticao,ms");
            for (SpeedupBenchmark.Point p : r.points())
                for (int i = 0; i < p.wallMs().length; i++) w.printf(Locale.US, "%d,%d,%.3f%n", p.threads(), i + 1, p.wallMs()[i]);
        }
        try (PrintWriter w = csv(dir, "speedup_resumo.txt")) { w.print(r.table()); }
        System.out.println(r.table());

        // 3. malha térmica: curva estática (rampa de subida e descida) e simulação de 60 min
        try (PrintWriter w = csv(dir, "termica_curva.csv")) {
            w.println("sentido,temp_c,periodo_ms,modelo");
            ThermalGovernor g = new ThermalGovernor();
            for (double t = 34; t <= 45.001; t += 0.1) { var l = g.update(t, 0); w.printf(Locale.US, "subida,%.1f,%d,%b%n", t, l.t1PeriodMs, l.modelAllowed); }
            for (double t = 45; t >= 34 - 1e-9; t -= 0.1) { var l = g.update(t, 0); w.printf(Locale.US, "descida,%.1f,%d,%b%n", t, l.t1PeriodMs, l.modelAllowed); }
        }
        try (PrintWriter w = csv(dir, "termica_simulacao.csv")) {
            w.println("t_s,externo_c,temp_aberta,temp_fechada,periodo_ms,modelo");
            ThermalGovernor.Plant open = new ThermalGovernor.Plant(33, 30, 120, 7.0), closed = new ThermalGovernor.Plant(33, 30, 120, 7.0);
            ThermalGovernor g = new ThermalGovernor();
            for (int s = 0; s <= 3600; s += 2) {
                double ext = s >= 600 && s < 2400 ? 6.0 : 0.0;
                open.step(2, 20, true, ext);
                var l = g.update(closed.temp, s * 1000L);
                closed.step(2, l.t1PeriodMs, l.modelAllowed, ext);
                w.printf(Locale.US, "%d,%.1f,%.3f,%.3f,%d,%b%n", s, ext, open.temp, closed.temp, l.t1PeriodMs, l.modelAllowed);
            }
        }
        // 4. frota: 20 sincronizações com deriva injetada de +3 s (sockets reais em localhost)
        try (PrintWriter w = csv(dir, "frota_deriva.csv")) {
            w.println("rodada,deriva_injetada_ms,deriva_medida_ms,atraso_ms");
            FleetNode A = new FleetNode("A", 0, System::currentTimeMillis), B = new FleetNode("B", 0, () -> System.currentTimeMillis() + 3000);
            A.start(); B.start();
            for (int i = 1; i <= 20; i++) {
                var c = A.syncWith("127.0.0.1", B.port(), 8);
                w.printf("%d,3000,%d,%d%n", i, c.offsetMs(), c.delayMs());
            }
            A.stop(); B.stop();
        }
        // 5. linha do tempo: modelo ligado → arquivo apagado no meio → RuleEngine
        try (PrintWriter w = csv(dir, "troca_motor.csv")) {
            w.println("t_s,mag,motor,ferramenta,valida");
            FallModelEngine me = new FallModelEngine(model);
            AgentLoop ag = new AgentLoop(me, new SignatureRuleEngine(new KinematicReconciler()), 500, 15.0);
            ag.setBudgetMs(50);
            Track tr = new Track(500);
            long t0 = 1_000_000L, t = t0;
            ScenarioKind[] seq = {ScenarioKind.WALK, ScenarioKind.FALL, ScenarioKind.STUMBLE, ScenarioKind.FALL, ScenarioKind.SPIKE};
            File copy = new File(dir, "modelo_tmp.json");
            java.nio.file.Files.copy(model.toPath(), copy.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            me.setModelFile(copy);
            int i = 0;
            for (int s = 0; s < seq.length; s++) {
                if (s == 3) copy.delete();             // DESLIGAR o modelo em execução
                for (Fix f : ScenarioGenerator.generate(seq[s], t, -21.2, -44.9, 42L + s)) {
                    tr.append(f);
                    t = f.timestampMillis() + 20;
                    double m = Math.sqrt(Math.pow(f.reading().accelerationX(), 2) + Math.pow(f.reading().accelerationY(), 2) + Math.pow(f.reading().accelerationZ(), 2));
                    String eng = "", tool = "";
                    boolean ok = true;
                    if (++i % 5 == 0) {
                        Event e = ag.decide(tr);
                        AgentLoop.Trace tc = ag.lastTrace();
                        eng = ag.getLastUsedEngineName();
                        tool = e.type() == Event.EventType.FALL ? "registrar_queda" : (tc.rawOutput().contains("declarar_evidencia") ? "abstencao" : "seguir");
                        ok = tc.valid();
                    }
                    w.printf(Locale.US, "%.2f,%.3f,%s,%s,%b%n", (f.timestampMillis() - t0) / 1000.0, m, eng, tool, ok);
                }
            }
            ag.shutdown();
        }
        try (PrintWriter w = csv(dir, "catalogo_ferramentas.json")) { w.print(ToolCatalog.schemaJson()); }
        System.out.println("CSV em " + dir.getAbsolutePath());
    }
}
