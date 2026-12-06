package br.ufla.gat108.agent;

import br.ufla.gat108.domain.Event;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Iterator;
import java.util.Locale;

/**
 * Valida a saída de um motor contra o {@link ToolCatalog} (Capacidade 8). Segue a receita do enunciado:
 * extrai o trecho entre a primeira chave de abertura e a última de fechamento, interpreta como JSON, confere
 * ferramenta, campos obrigatórios, tipos, faixas e campos desconhecidos — e CONTA a falha.
 * Nunca lança exceção: saída ruim vira {@link Result#valid()} = false com o motivo.
 */
public final class OutputValidator {

    /** Chamada de ferramenta já validada. */
    public record ToolCall(String tool, JSONObject args, String json) {
        public double number(String k, double def) {
            return args.optDouble(k, def);
        }

        public String text(String k) {
            return args.optString(k, "");
        }

        /** Converte para o evento de domínio; {@code fallbackTs} é usado quando a ferramenta não traz instante. */
        public Event toEvent(long fallbackTs) {
            ToolCatalog.Tool t = ToolCatalog.get(tool);
            long ts = Math.max(0, fallbackTs);
            switch (tool) {
                case ToolCatalog.QUEDA:
                    ts = args.optLong("instante_ms", ts);
                    return new Event(t.eventType(), ts, text("justificativa"));
                case ToolCatalog.IMOBILIDADE:
                    return new Event(t.eventType(), ts, text("justificativa"));
                case ToolCatalog.ABSTER:
                    String m = text("motivo");
                    return new Event(t.eventType(), ts, m.startsWith("Abstenção") ? m : "Abstenção: " + m);
                default:
                    return new Event(t.eventType(), ts, text("justificativa"));
            }
        }

        public boolean isAbstention() {
            return ToolCatalog.ABSTER.equals(tool);
        }
    }

    public record Result(boolean valid, ToolCall call, String error, String raw) {
        static Result bad(String error, String raw) {
            return new Result(false, null, error, raw);
        }
    }

    public Result validate(String raw) {
        try {
            return doValidate(raw);
        } catch (RuntimeException e) {
            return Result.bad("exceção no validador: " + e.getClass().getSimpleName(), raw);
        }
    }

    private Result doValidate(String raw) {
        if (raw == null || raw.isBlank()) {
            return Result.bad("saída vazia", raw);
        }
        int a = raw.indexOf('{');
        int b = raw.lastIndexOf('}');
        if (a < 0 || b <= a) {
            return Result.bad("sem objeto JSON na saída", raw);
        }
        String body = raw.substring(a, b + 1);
        JSONObject o;
        try {
            o = new JSONObject(body);
        } catch (JSONException e) {
            return Result.bad("JSON malformado", raw);
        }
        String toolName = o.optString("ferramenta", null);
        ToolCatalog.Tool tool = ToolCatalog.get(toolName);
        if (tool == null) {
            return Result.bad("ferramenta fora do catálogo: " + toolName, raw);
        }
        JSONObject args = o.optJSONObject("argumentos");
        if (args == null) {
            return Result.bad("campo 'argumentos' ausente ou não é objeto", raw);
        }
        Iterator<String> keys = args.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            if (tool.param(k) == null) {
                return Result.bad("argumento desconhecido: " + k, raw);
            }
        }
        for (ToolCatalog.Param p : tool.params()) {
            if (!args.has(p.name()) || args.isNull(p.name())) {
                if (p.required()) {
                    return Result.bad("argumento obrigatório ausente: " + p.name(), raw);
                }
                continue;
            }
            Object v = args.opt(p.name());
            switch (p.type()) {
                case STRING -> {
                    if (!(v instanceof String s)) {
                        return Result.bad(p.name() + " deveria ser texto", raw);
                    }
                    if (s.trim().length() < p.min() || s.length() > p.max()) {
                        return Result.bad(p.name() + " com tamanho fora da faixa", raw);
                    }
                }
                case NUMBER, INTEGER -> {
                    if (!(v instanceof Number n)) {
                        return Result.bad(p.name() + " deveria ser número", raw);
                    }
                    double d = n.doubleValue();
                    if (Double.isNaN(d) || Double.isInfinite(d)) {
                        return Result.bad(p.name() + " não é finito", raw);
                    }
                    if (p.type() == ToolCatalog.Type.INTEGER && d != Math.rint(d)) {
                        return Result.bad(p.name() + " deveria ser inteiro", raw);
                    }
                    if (d < p.min() || d > p.max()) {
                        return Result.bad(String.format(Locale.US, "%s=%.3f fora da faixa [%.0f, %.0f]",
                                p.name(), d, p.min(), Math.min(p.max(), 1e12)), raw);
                    }
                }
            }
        }
        return new Result(true, new ToolCall(tool.name(), args, o.toString()), null, raw);
    }
}
