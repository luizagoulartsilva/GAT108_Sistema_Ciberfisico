package br.ufla.gat108.platform;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.telephony.SmsManager;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import br.ufla.gat108.safety.AlertMessageComposer;
import br.ufla.gat108.safety.AlertRequest;
import br.ufla.gat108.safety.AlertResult;
import br.ufla.gat108.safety.CheckInSession;
import br.ufla.gat108.safety.EmergencyContact;
import br.ufla.gat108.safety.FallMonitor;
import br.ufla.gat108.ui.CheckInActivity;

import java.util.ArrayList;
import java.util.List;

/**
 * Efeitos de plataforma do monitor: notificação de confirmação (tela cheia, funciona com o aparelho bloqueado)
 * e envio do SMS.
 *
 * <p>PRIVACIDADE (D-11): este é o ÚNICO caminho pelo qual dado de localização sai do aparelho. Não é telemetria nem
 * nuvem: é um SMS para número que o próprio trabalhador cadastrou, disparado só após queda confirmada sem resposta
 * (ou pedido manual). Nenhum servidor intermediário, nenhuma conexão IP.</p>
 */
public final class AndroidMonitorCallbacks implements FallMonitor.Callbacks {

    public static final String ACTION_SAFE = "br.ufla.gat108.action.CHECKIN_SAFE";
    public static final String ACTION_HELP = "br.ufla.gat108.action.CHECKIN_HELP";
    private static final String CHANNEL_ID = "checkin_alert";
    private static final int NOTIFICATION_ID = 202;

    private final Context ctx;

    public AndroidMonitorCallbacks(Context context) {
        this.ctx = context.getApplicationContext();
        createChannel();
    }

    @Override
    public void onLog(String line) {
        // o painel lê o log pelo FallMonitor.recentLog()
    }

    @Override
    public void onCheckInStarted(long timeoutMs, String reason, boolean simulated) {
        try {
            Intent open = new Intent(ctx, CheckInActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent openPi = PendingIntent.getActivity(ctx, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            PendingIntent safePi = broadcast(ACTION_SAFE, 2);
            PendingIntent helpPi = broadcast(ACTION_HELP, 3);

            Notification n = new NotificationCompat.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle((simulated ? "[SIMULAÇÃO] " : "") + "Queda detectada — você está bem?")
                    .setContentText("Sem resposta em " + (timeoutMs / 1000) + " s, seus contatos serão avisados.")
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(reason))
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setOngoing(true)
                    .setAutoCancel(false)
                    .setContentIntent(openPi)
                    .setFullScreenIntent(openPi, true)
                    .addAction(0, "ESTOU BEM", safePi)
                    .addAction(0, "PRECISO DE AJUDA", helpPi)
                    .build();
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, n);
            }
        } catch (RuntimeException ignored) {
            // sem notificação, a tela de confirmação ainda abre quando o app está visível
        }
    }

    @Override
    public void onCheckInFinished(CheckInSession.Phase outcome) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(NOTIFICATION_ID);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public AlertResult dispatchAlert(AlertRequest req) {
        AppSettings settings = new AppSettings(ctx);
        List<EmergencyContact> contacts = new ContactStore(ctx).load();
        String name = new SecureStore(ctx).getString("worker_name", "");
        String text = AlertMessageComposer.compose(name, req);

        if (req.simulated() || settings.dryRun()) {
            return AlertResult.none("SMS NÃO enviado (" + (req.simulated() ? "simulação" : "modo ensaio") + ") a "
                    + contacts.size() + " contato(s). Texto: " + text);
        }
        if (contacts.isEmpty()) {
            return AlertResult.none("NENHUM contato cadastrado — o alerta NÃO foi enviado");
        }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return AlertResult.none("Permissão de SMS não concedida — o alerta NÃO foi enviado");
        }
        SmsManager sms = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                ? ctx.getSystemService(SmsManager.class) : SmsManager.getDefault();
        int ok = 0, fail = 0;
        for (EmergencyContact c : contacts) {
            try {
                ArrayList<String> parts = sms.divideMessage(text);
                sms.sendMultipartTextMessage(c.phone(), null, parts, null, null);
                ok++;
            } catch (RuntimeException e) {
                fail++;
            }
        }
        return new AlertResult(ok, fail, "SMS enviado a " + ok + " contato(s)" + (fail > 0 ? "; FALHOU para " + fail : ""));
    }

    private PendingIntent broadcast(String action, int requestCode) {
        Intent i = new Intent(ctx, CheckInReceiver.class).setAction(action);
        return PendingIntent.getBroadcast(ctx, requestCode, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void createChannel() {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Confirmação de queda", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("Pergunta se você está bem após uma queda detectada");
        ch.enableVibration(true);
        ch.setVibrationPattern(new long[]{0, 600, 300, 600, 300, 600});
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        Uri sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
        if (sound == null) {
            sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
        }
        ch.setSound(sound, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
        nm.createNotificationChannel(ch);
    }
}
