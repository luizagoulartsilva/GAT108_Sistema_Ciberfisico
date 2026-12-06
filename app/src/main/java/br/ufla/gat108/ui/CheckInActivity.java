package br.ufla.gat108.ui;

import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.WindowManager;
import androidx.appcompat.app.AppCompatActivity;
import br.ufla.gat108.databinding.ActivityCheckinBinding;
import br.ufla.gat108.safety.FallMonitor;
import br.ufla.gat108.safety.MonitorSnapshot;
import br.ufla.gat108.safety.MonitorState;
import br.ufla.gat108.safety.SafetyRuntime;

import java.util.Locale;

/**
 * Tela "Você está bem?" — abre SOBRE o bloqueio de tela (a queda real acontece com o aparelho no bolso).
 * Ela só observa e responde: o relógio do prazo e o envio do alerta vivem no {@link FallMonitor}/serviço,
 * então o alerta sai mesmo que esta tela nunca seja tocada ou seja fechada.
 */
public class CheckInActivity extends AppCompatActivity {

    private ActivityCheckinBinding binding;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Ringtone ringtone;
    private Vibrator vibrator;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            MonitorSnapshot s = SafetyRuntime.get().monitor().snapshot();
            if (s.state() != MonitorState.AWAITING_RESPONSE) {
                finish();
                return;
            }
            long sec = (s.remainingMs() + 999) / 1000;
            binding.tvCountdown.setText(String.format(Locale.US, "%d", sec));
            binding.tvReason.setText(s.detail());
            binding.tvSimBadge.setVisibility(s.simulated() ? android.view.View.VISIBLE : android.view.View.GONE);
            binding.progressCountdown.setMax(Math.max(1, (int) (s.timeoutMs() / 100)));
            binding.progressCountdown.setProgress((int) (s.remainingMs() / 100));
            handler.postDelayed(this, 200);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        binding = ActivityCheckinBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        final FallMonitor monitor = SafetyRuntime.get().monitor();
        binding.btnImOk.setOnClickListener(v -> {
            monitor.userIsSafe(System.currentTimeMillis());
            finish();
        });
        binding.btnNeedHelp.setOnClickListener(v -> {
            monitor.userNeedsHelp(System.currentTimeMillis());
            finish();
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        startAlarm();
        handler.post(poll);
    }

    @Override
    protected void onStop() {
        handler.removeCallbacks(poll);
        stopAlarm();
        super.onStop();
    }

    @SuppressWarnings("deprecation")
    private void startAlarm() {
        try {
            vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (vibrator != null && vibrator.hasVibrator()) {
                vibrator.vibrate(VibrationEffect.createWaveform(new long[]{0, 600, 300}, 0));
            }
            Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (uri == null) {
                uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            }
            ringtone = RingtoneManager.getRingtone(this, uri);
            if (ringtone != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    ringtone.setLooping(true);
                }
                ringtone.play();
            }
        } catch (RuntimeException ignored) {
            // alarme sonoro/vibração são reforços; a tela e a notificação continuam funcionando
        }
    }

    private void stopAlarm() {
        try {
            if (vibrator != null) {
                vibrator.cancel();
            }
            if (ringtone != null && ringtone.isPlaying()) {
                ringtone.stop();
            }
        } catch (RuntimeException ignored) {
            // nada a fazer
        }
    }
}
