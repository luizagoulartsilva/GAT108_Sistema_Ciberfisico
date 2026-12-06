package br.ufla.gat108.agent;

import br.ufla.gat108.domain.Event;
import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.Track;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Catálogo de ferramentas do agente (Capacidade 8). É o ÚNICO caminho pelo qual um motor age: todo motor
 * (regra ou modelo) devolve uma chamada JSON {@code {"ferramenta": ..., "argumentos": {...}}} que o
 * {@link OutputValidator} confere contra o esquema declarado aqui antes de virar {@link Event}.
 *
 * <p>Quatro ferramentas. A quarta, {@code declarar_evidencia_insuficiente}, é a abstenção por limiar
 * (não é abstenção calibrada por predição conforme, como no paper; ver DECISIONS D-16).</p>
 */
public final class ToolCatalog {

    public static final String QUEDA = "registrar_queda";
    public static final String IMOBILIDADE = "registrar_imobilidade";
    public static final String SEGUIR = "seguir_monitorando";
    public static final String ABSTER = "declarar_evidencia_insuficiente";

    public enum Type { NUMBER, INTEGER, STRING }

    public record Param(String name, Type type, boolean required, double min, double max, String description) { }

    public record Tool(String name, String description, Event.EventType eventType, List<Param> params) {
        public Param param(String n) {
            for (Param p : params) {
                if (p.name().equals(n)) {
                    return p;
                }
            }
            return null;
        }
    }

    private static final double TEXT_MAX = 240;
    /** O acelerômetro de celular satura perto de 16 g ≈ 157 m/s²; acima disso a saída é fisicamente impossível. */
    public static final double MAX_PHYSICAL_ACCEL = 160.0;

    private static final Map<String, Tool> TOOLS = new LinkedHashMap<>();

    static {
        add(new Tool(QUEDA, "Registra uma queda: impacto seguido de imobilidade. Abre a confirmação \"você está bem?\".",
                Event.EventType.FALL, List.of(
                new Param("pico_ms2", Type.NUMBER, true, 0, MAX_PHYSICAL_ACCEL, "|a| máxima do impacto, m/s²"),
                new Param("instante_ms", Type.INTEGER, true, 0, Long.MAX_VALUE, "carimbo do impacto (relógio do aparelho)"),
                new Param("confianca", Type.NUMBER, true, 0, 1, "probabilidade/força da evidência, 0..1"),
                new Param("justificativa", Type.STRING, true, 1, TEXT_MAX, "explicação legível"))));
        add(new Tool(IMOBILIDADE, "Registra imobilidade prolongada sem impacto.",
                Event.EventType.IMMOBILITY, List.of(
                new Param("duracao_s", Type.NUMBER, true, 0, 3600, "duração observada, s"),
                new Param("confianca", Type.NUMBER, true, 0, 1, "0..1"),
                new Param("justificativa", Type.STRING, true, 1, TEXT_MAX, "explicação legível"))));
        add(new Tool(SEGUIR, "Nada a fazer: movimento normal ou impacto ainda em análise.",
                Event.EventType.INSUFFICIENT_EVIDENCE, List.of(
                new Param("justificativa", Type.STRING, true, 1, TEXT_MAX, "explicação legível"))));
        add(new Tool(ABSTER, "Abstenção: a evidência é fraca ou contraditória para decidir. O agente recua para o piso determinístico.",
                Event.EventType.INSUFFICIENT_EVIDENCE, List.of(
                new Param("motivo", Type.STRING, true, 1, TEXT_MAX, "por que não decidir"),
                new Param("confianca", Type.NUMBER, false, 0, 1, "0..1, opcional"))));
    }

    private ToolCatalog() { }

    private static void add(Tool t) {
        TOOLS.put(t.name(), t);
    }

    public static Tool get(String name) {
        return name == null ? null : TOOLS.get(name);
    }

    public static Map<String, Tool> all() {
        return java.util.Collections.unmodifiableMap(TOOLS);
    }

    /** Esquema do catálogo em JSON (no estilo JSON Schema) — é o que vai para o relatório e para a tela. */
    public static String schemaJson() {
        try {
            JSONArray arr = new JSONArray();
            for (Tool t : TOOLS.values()) {
                JSONObject props = new JSONObject();
                JSONArray required = new JSONArray();
                for (Param p : t.params()) {
                    JSONObject o = new JSONObject();
                    o.put("type", p.type() == Type.NUMBER ? "number" : p.type() == Type.INTEGER ? "integer" : "string");
                    if (p.type() == Type.STRING) {
                        o.put("minLength", (int) p.min());
                        o.put("maxLength", (int) p.max());
                    } else {
                        o.put("minimum", p.min());
                        if (p.max() < Long.MAX_VALUE / 2) {
                            o.put("maximum", p.max());
                        }
                    }
                    o.put("description", p.description());
                    props.put(p.name(), o);
                    if (p.required()) {
                        required.put(p.name());
                    }
                }
                JSONObject params = new JSONObject();
                params.put("type", "object");
                params.put("properties", props);
                params.put("required", required);
                params.put("additionalProperties", false);
                JSONObject tool = new JSONObject();
                tool.put("name", t.name());
                tool.put("description", t.description());
                tool.put("parameters", params);
                arr.put(tool);
            }
            return arr.toString(2);
        } catch (JSONException e) {
            return "[]";
        }
    }

    /**
     * Converte a decisão tipada de um motor determinístico numa chamada de ferramenta JSON, para que regra e
     * modelo passem pelo MESMO validador. O pico é lido do próprio Track (±300 ms do instante do evento).
     */
    public static String fromEvent(Event e, Track track) {
        if (e == null) {
            return null;
        }
        try {
            JSONObject args = new JSONObject();
            String tool;
            switch (e.type()) {
                case FALL -> {
                    tool = QUEDA;
                    args.put("pico_ms2", round(peakAround(track, e.occurredAtMillis())));
                    args.put("instante_ms", e.occurredAtMillis());
                    args.put("confianca", 1.0);
                    args.put("justificativa", clip(e.explanation()));
                }
                case IMMOBILITY -> {
                    tool = IMOBILIDADE;
                    args.put("duracao_s", 0.0);
                    args.put("confianca", 1.0);
                    args.put("justificativa", clip(e.explanation()));
                }
                default -> {
                    String why = clip(e.explanation());
                    if (why.startsWith("Abstenção") || why.contains("vazio") || why.contains("inválida") || why.contains("poucas amostras")) {
                        tool = ABSTER;
                        args.put("motivo", why);
                    } else {
                        tool = SEGUIR;
                        args.put("justificativa", why);
                    }
                }
            }
            return call(tool, args);
        } catch (JSONException ex) {
            return null;
        }
    }

    public static String call(String tool, JSONObject args) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("ferramenta", tool);
        o.put("argumentos", args);
        return o.toString();
    }

    static String clip(String s) {
        if (s == null || s.isBlank()) {
            return "-";
        }
        return s.length() > TEXT_MAX ? s.substring(0, (int) TEXT_MAX) : s;
    }

    static double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double peakAround(Track track, long t) {
        if (track == null) {
            return 0;
        }
        double best = 0;
        for (Fix f : track.snapshot()) {
            if (Math.abs(f.timestampMillis() - t) <= 300) {
                double x = f.reading().accelerationX(), y = f.reading().accelerationY(), z = f.reading().accelerationZ();
                best = Math.max(best, Math.sqrt(x * x + y * y + z * z));
            }
        }
        return Math.min(best, MAX_PHYSICAL_ACCEL);
    }
}
