package br.ufla.gat108.safety;

import java.text.Normalizer;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Monta o texto do SMS de alerta. Somente ASCII: acentos forçam codificação UCS-2 (70 caracteres por
 * segmento em vez de 160) e encarecem/fragmentam a mensagem. Sem posição GNSS válida a mensagem DIZ
 * que a posição é desconhecida, em vez de enviar (0,0).
 */
public final class AlertMessageComposer {
    private AlertMessageComposer() { }

    public static String compose(String workerName, AlertRequest req) {
        return compose(workerName, req, ZoneId.systemDefault());
    }

    public static String compose(String workerName, AlertRequest req, ZoneId zone) {
        String hour = DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(req.impactAtMillis()).atZone(zone));
        String who = (workerName == null || workerName.isBlank()) ? "O trabalhador" : workerName.trim();
        StringBuilder sb = new StringBuilder();
        if (req.simulated()) {
            sb.append("[SIMULACAO] ");
        }
        sb.append("[GAT108] ALERTA: ").append(who);
        if (req.cause() == AlertRequest.Cause.MANUAL_HELP) {
            sb.append(" pediu ajuda pelo app (queda detectada as ").append(hour).append("). ");
        } else {
            sb.append(" pode ter sofrido uma queda as ").append(hour).append(" e nao confirmou que esta bem. ");
        }
        LocationEvidence loc = req.location();
        if (loc != null && LocationEvidence.isValid(loc.latitude(), loc.longitude())) {
            long ageS = Math.max(0, (req.createdAtMillis() - loc.timestampMillis()) / 1000);
            sb.append(String.format(Locale.US, "Local: https://maps.google.com/?q=%.5f,%.5f (precisao ~%.0f m, ha %d s). ",
                    loc.latitude(), loc.longitude(), loc.accuracyMeters(), ageS));
        } else {
            sb.append("Localizacao indisponivel (sem sinal de GPS). ");
        }
        sb.append("Tente contato agora.");
        return Normalizer.normalize(sb.toString(), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
    }
}
