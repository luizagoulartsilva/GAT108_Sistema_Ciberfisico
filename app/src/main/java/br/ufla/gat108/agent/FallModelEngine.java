package br.ufla.gat108.agent;

import br.ufla.gat108.domain.Event;
import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.Track;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * Motor COM MODELO (Capacidade 8): carrega o arquivo do {@link FallModel} em tempo de execução e responde
 * com uma chamada de ferramenta JSON. Se o arquivo some (apagado pelo botão "Desligar modelo", corrompido,
 * ou a malha térmica pausou o motor), {@link #isAvailable()} vira false e o {@link AgentLoop} segue pelo
 * motor determinístico, sem exceção.
 *
 * <p>Não é um modelo de linguagem: é um classificador logístico de 8 características físicas. A troca por um
 * LLM local (LiteRT-LM) manteria a mesma interface, o mesmo catálogo e o mesmo validador (D-16).</p>
 */
public final class FallModelEngine implements InferenceEngine {

    private volatile File modelFile;
    private volatile boolean paused;
    private volatile String pauseReason = "";
    private FallModel cached;
    private long cachedStamp = -1;
    private volatile double lastProbability = Double.NaN;

    public FallModelEngine(File modelFile) {
        this.modelFile = modelFile;
    }

    public File modelFile() { return modelFile; }

    /** O caminho só é conhecido depois que o Android entrega o diretório do app. */
    public synchronized void setModelFile(File f) {
        this.modelFile = f;
        this.cached = null;
        this.cachedStamp = -1;
    }

    /** Modelo carregado (ou null) — para a tela mostrar data de treino e pesos. */
    public FallModel currentModel() { return model(); }
    public double lastProbability() { return lastProbability; }
    public boolean isPaused() { return paused; }
    public String pauseReason() { return pauseReason; }

    /** Pausa pedida pela malha térmica (proteção do aparelho). */
    public void setPaused(boolean p, String reason) {
        paused = p;
        pauseReason = reason == null ? "" : reason;
    }

    private synchronized FallModel model() {
        File modelFile = this.modelFile;
        if (modelFile == null || !modelFile.isFile()) {
            cached = null;
            cachedStamp = -1;
            return null;
        }
        long stamp = modelFile.lastModified() ^ modelFile.length();
        if (cached == null || stamp != cachedStamp) {
            try {
                cached = FallModel.load(modelFile);
                cachedStamp = stamp;
            } catch (Exception e) {
                cached = null;
                cachedStamp = -1;
            }
        }
        return cached;
    }

    @Override
    public boolean isAvailable() {
        return !paused && model() != null;
    }

    @Override
    public String getName() {
        return "Modelo (logístico)";
    }

    @Override
    public String proposeToolCall(Track track) {
        FallModel mdl = model();
        if (paused || mdl == null) {
            return null;
        }
        try {
            Fix[] snap = track.snapshot();
            if (snap.length == 0) {
                return ToolCatalog.call(ToolCatalog.ABSTER, new JSONObject().put("motivo", "Buffer vazio"));
            }
            List<FallFeatures.Candidate> cands = FallFeatures.extract(snap);
            FallFeatures.Candidate best = null;
            double bestP = -1;
            boolean pending = false;
            for (FallFeatures.Candidate c : cands) {
                if (!c.complete()) {
                    pending = true;
                    continue;
                }
                double p = mdl.probability(c.vector());
                if (p > bestP) {
                    bestP = p;
                    best = c;
                }
            }
            lastProbability = best == null ? Double.NaN : bestP;
            if (best == null) {
                return ToolCatalog.call(ToolCatalog.SEGUIR, new JSONObject().put("justificativa",
                        pending ? "Modelo: impacto em análise, aguardando a janela de imobilidade" : "Modelo: sem impacto no horizonte"));
            }
            String desc = String.format(Locale.US, "pico %.1f m/s², queda livre %.0f ms, var pós %.2f, orient. %.0f°",
                    best.peak(), best.freeFallMs(), best.postVar(), best.orientChangeDeg());
            if (bestP >= mdl.fallThreshold()) {
                JSONObject a = new JSONObject();
                a.put("pico_ms2", ToolCatalog.round(Math.min(best.peak(), ToolCatalog.MAX_PHYSICAL_ACCEL)));
                a.put("instante_ms", best.impactAtMs());
                a.put("confianca", ToolCatalog.round(bestP));
                a.put("justificativa", ToolCatalog.clip(String.format(Locale.US, "QUEDA (modelo, p=%.2f): %s", bestP, desc)));
                return ToolCatalog.call(ToolCatalog.QUEDA, a);
            }
            if (bestP <= mdl.normalThreshold()) {
                return ToolCatalog.call(ToolCatalog.SEGUIR, new JSONObject().put("justificativa",
                        ToolCatalog.clip(String.format(Locale.US, "Modelo: sem queda (p=%.2f): %s", bestP, desc))));
            }
            JSONObject a = new JSONObject();
            a.put("motivo", ToolCatalog.clip(String.format(Locale.US, "Modelo incerto (p=%.2f): %s", bestP, desc)));
            a.put("confianca", ToolCatalog.round(bestP));
            return ToolCatalog.call(ToolCatalog.ABSTER, a);
        } catch (JSONException e) {
            return null;
        }
    }

    /** Uso direto (sem validador): converte a chamada em evento. O caminho normal é pelo {@link AgentLoop}. */
    @Override
    public Event infer(Track track) {
        String raw = proposeToolCall(track);
        OutputValidator.Result r = new OutputValidator().validate(raw);
        if (!r.valid()) {
            return null;
        }
        Fix latest = track.latest();
        return r.call().toEvent(latest != null ? latest.timestampMillis() : 0);
    }
}
