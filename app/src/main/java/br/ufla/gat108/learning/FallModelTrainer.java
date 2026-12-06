package br.ufla.gat108.learning;

import br.ufla.gat108.agent.FallFeatures;
import br.ufla.gat108.agent.FallModel;
import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.simulation.BlindTrial;
import br.ufla.gat108.simulation.VariedScenarioGenerator;

import java.util.ArrayList;
import java.util.List;

/**
 * Treino do {@link FallModel} (regressão logística, gradiente em lote com regularização L2) SOMENTE sobre as
 * sementes de ajuste do {@link BlindTrial}. Roda em ~1 s no aparelho; o arquivo resultante é o "modelo" que o
 * botão "Desligar modelo" apaga em tempo de execução.
 */
public final class FallModelTrainer {

    private FallModelTrainer() { }

    public record Example(double[] x, int y) { }

    public static List<Example> examples(long fromSeed, long toSeed) {
        List<Example> out = new ArrayList<>();
        for (long s = fromSeed; s < toSeed; s++) {
            VariedScenarioGenerator.Labeled sc = VariedScenarioGenerator.generate(s, 1_000_000L, BlindTrial.PERIOD_MS);
            List<Fix> all = sc.samples();
            Fix[] snap = all.subList(Math.max(0, all.size() - 500), all.size()).toArray(new Fix[0]);
            for (FallFeatures.Candidate c : FallFeatures.extract(snap)) {
                if (!c.complete()) {
                    continue;
                }
                boolean pos = sc.fall() && Math.abs(c.impactAtMs() - sc.impactAtMs()) <= 300;
                out.add(new Example(c.vector(), pos ? 1 : 0));
            }
        }
        return out;
    }

    public static FallModel train(long fromSeed, long toSeed, String stamp) {
        List<Example> ex = examples(fromSeed, toSeed);
        int d = FallFeatures.NAMES.length;
        int n = ex.size();
        double[] mean = new double[d], std = new double[d];
        for (Example e : ex) {
            for (int j = 0; j < d; j++) mean[j] += e.x()[j] / n;
        }
        for (Example e : ex) {
            for (int j = 0; j < d; j++) std[j] += Math.pow(e.x()[j] - mean[j], 2) / n;
        }
        for (int j = 0; j < d; j++) std[j] = Math.max(1e-6, Math.sqrt(std[j]));
        double[][] z = new double[n][d];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < d; j++) z[i][j] = (ex.get(i).x()[j] - mean[j]) / std[j];
        }
        // pesos de classe balanceados (há mais negativos que positivos)
        int pos = 0;
        for (Example e : ex) pos += e.y();
        double wPos = n / (2.0 * Math.max(1, pos)), wNeg = n / (2.0 * Math.max(1, n - pos));
        double[] w = new double[d];
        double b = 0, lr = 0.3, l2 = 1e-3;
        for (int it = 0; it < 3000; it++) {
            double[] g = new double[d];
            double gb = 0;
            for (int i = 0; i < n; i++) {
                double s = b;
                for (int j = 0; j < d; j++) s += w[j] * z[i][j];
                double p = 1 / (1 + Math.exp(-s));
                double err = (p - ex.get(i).y()) * (ex.get(i).y() == 1 ? wPos : wNeg);
                for (int j = 0; j < d; j++) g[j] += err * z[i][j] / n;
                gb += err / n;
            }
            for (int j = 0; j < d; j++) w[j] -= lr * (g[j] + l2 * w[j]);
            b -= lr * gb;
        }
        return new FallModel(mean, std, w, b, 0.65, 0.35, stamp, n);
    }
}
