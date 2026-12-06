package br.ufla.gat108.agent;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Modelo de queda: regressão logística sobre as características de {@link FallFeatures}.
 * Vive num ARQUIVO (JSON) fora do código — o arquivo pode ser apagado com o app rodando, e o agente recua
 * para o motor determinístico. O arquivo não é versionado: é gerado no aparelho pelo {@code FallModelTrainer}.
 */
public final class FallModel {

    public static final String FORMAT = "gat108-queda-logistica";

    private final double[] mean;
    private final double[] std;
    private final double[] w;
    private final double bias;
    private final double fallThreshold;
    private final double normalThreshold;
    private final String trainedAt;
    private final int trainSamples;

    public FallModel(double[] mean, double[] std, double[] w, double bias, double fallThreshold,
                     double normalThreshold, String trainedAt, int trainSamples) {
        if (mean.length != FallFeatures.NAMES.length || std.length != mean.length || w.length != mean.length) {
            throw new IllegalArgumentException("dimensão do modelo incompatível");
        }
        this.mean = mean.clone();
        this.std = std.clone();
        this.w = w.clone();
        this.bias = bias;
        this.fallThreshold = fallThreshold;
        this.normalThreshold = normalThreshold;
        this.trainedAt = trainedAt;
        this.trainSamples = trainSamples;
    }

    public double probability(double[] x) {
        double z = bias;
        for (int i = 0; i < w.length; i++) {
            z += w[i] * (x[i] - mean[i]) / std[i];
        }
        return 1.0 / (1.0 + Math.exp(-z));
    }

    public double fallThreshold() { return fallThreshold; }
    public double normalThreshold() { return normalThreshold; }
    public String trainedAt() { return trainedAt; }
    public int trainSamples() { return trainSamples; }
    public double[] weights() { return w.clone(); }
    public double bias() { return bias; }

    public String toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("formato", FORMAT);
            o.put("versao", 1);
            o.put("treinado_em", trainedAt);
            o.put("amostras_treino", trainSamples);
            o.put("caracteristicas", new JSONArray(FallFeatures.NAMES));
            o.put("media", arr(mean));
            o.put("desvio", arr(std));
            o.put("pesos", arr(w));
            o.put("vies", bias);
            o.put("limiar_queda", fallThreshold);
            o.put("limiar_normal", normalThreshold);
            return o.toString(2);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    public static FallModel fromJson(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        if (!FORMAT.equals(o.optString("formato"))) {
            throw new JSONException("formato de modelo desconhecido");
        }
        return new FallModel(vec(o.getJSONArray("media")), vec(o.getJSONArray("desvio")), vec(o.getJSONArray("pesos")),
                o.getDouble("vies"), o.optDouble("limiar_queda", 0.65), o.optDouble("limiar_normal", 0.35),
                o.optString("treinado_em", "?"), o.optInt("amostras_treino", 0));
    }

    public void save(File f) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        Files.write(tmp.toPath(), toJson().getBytes(StandardCharsets.UTF_8));
        if (!tmp.renameTo(f)) {
            Files.write(f.toPath(), toJson().getBytes(StandardCharsets.UTF_8));
            tmp.delete();
        }
    }

    public static FallModel load(File f) throws IOException, JSONException {
        return fromJson(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
    }

    private static JSONArray arr(double[] v) throws JSONException {
        JSONArray a = new JSONArray();
        for (double d : v) {
            a.put(d);
        }
        return a;
    }

    private static double[] vec(JSONArray a) throws JSONException {
        double[] v = new double[a.length()];
        for (int i = 0; i < v.length; i++) {
            v[i] = a.getDouble(i);
        }
        return v;
    }
}
