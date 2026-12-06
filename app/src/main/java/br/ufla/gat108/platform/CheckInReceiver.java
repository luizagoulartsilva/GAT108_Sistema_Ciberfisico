package br.ufla.gat108.platform;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import br.ufla.gat108.safety.FallMonitor;
import br.ufla.gat108.safety.SafetyRuntime;

/** Botões "Estou bem" / "Preciso de ajuda" da notificação de confirmação. */
public final class CheckInReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        final String action = intent.getAction();
        final PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                FallMonitor monitor = SafetyRuntime.get().monitor();
                long now = System.currentTimeMillis();
                if (AndroidMonitorCallbacks.ACTION_SAFE.equals(action)) {
                    monitor.userIsSafe(now);
                } else if (AndroidMonitorCallbacks.ACTION_HELP.equals(action)) {
                    monitor.userNeedsHelp(now);
                }
            } finally {
                pending.finish();
            }
        }, "checkin-receiver").start();
    }
}
