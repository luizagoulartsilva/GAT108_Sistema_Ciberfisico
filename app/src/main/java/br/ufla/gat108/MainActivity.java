// Versão Final
package br.ufla.gat108;

import android.Manifest;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import br.ufla.gat108.acquisition.AcquisitionStats;
import br.ufla.gat108.acquisition.SensorService;
import br.ufla.gat108.databinding.ActivityMainBinding;
import br.ufla.gat108.domain.Fix;
import br.ufla.gat108.domain.InvalidDomainException;
import br.ufla.gat108.domain.Worker;
import br.ufla.gat108.platform.AppSettings;
import br.ufla.gat108.platform.ContactStore;
import br.ufla.gat108.platform.SecureStore;
import br.ufla.gat108.realtime.Profiler;
import br.ufla.gat108.realtime.RateMonotonicAnalyzer;
import br.ufla.gat108.safety.EmergencyContact;
import br.ufla.gat108.safety.FallMonitor;
import br.ufla.gat108.safety.LocationEvidence;
import br.ufla.gat108.safety.MonitorSnapshot;
import br.ufla.gat108.safety.MonitorState;
import br.ufla.gat108.safety.SafetyRuntime;
import br.ufla.gat108.simulation.ScenarioKind;
import br.ufla.gat108.ui.CheckInActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Painel de operação. Tudo o que aparece aqui vem do pipeline real (SafetyRuntime): estado do monitor, sinal do
 * acelerômetro, reconciliação, tabela de tarefas MEDIDA. Esta tela é a tarefa T5 (T = 100 ms, na thread principal).
 */
public class MainActivity extends AppCompatActivity {

    private static final int PERMISSION_REQUEST_CODE = 1001;
    private static final long UI_PERIOD_MS = 100L;
    private static final String LEGACY_PREFS = "gat108_operator_prefs";
    private static final String KEY_WORKER_NAME = "worker_name";
    private static final String KEY_WORKER_PLACE = "worker_place";
    private static final String DEFAULT_NAME = "Luiza Goulart Silva";
    private static final String DEFAULT_PLACE = "Vigilância Norte";

    private ActivityMainBinding binding;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final SafetyRuntime runtime = SafetyRuntime.get();
    private SecureStore secure;
    private AppSettings settings;
    private ContactStore contactStore;
    private final float[] waveBuf = new float[512];
    private boolean checkInLaunched;
    private int uiTick;
    private boolean bindingTimeout;

    private final Runnable uiRunnable = new Runnable() {
        @Override
        public void run() {
            long t0 = System.nanoTime();
            runtime.profiler().recordRelease("T5 UI", t0, UI_PERIOD_MS * 1_000_000L);
            try {
                refresh();
            } catch (RuntimeException ignored) {
                // a interface nunca deve derrubar o app
            }
            runtime.profiler().recordExecution("T5 UI", System.nanoTime() - t0);
            uiHandler.postDelayed(this, UI_PERIOD_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        secure = new SecureStore(this);
        settings = new AppSettings(this);
        contactStore = new ContactStore(this);

        setupWorkerInfo();
        setupServiceButton();
        setupLab();
        setupContacts();
        binding.btnClearLog.setOnClickListener(v -> runtime.monitor().clearLog());
        requestRequiredPermissions();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshReadiness();
        renderContacts();
        uiHandler.post(uiRunnable);
    }

    @Override
    protected void onPause() {
        uiHandler.removeCallbacks(uiRunnable);
        super.onPause();
    }

    // ------------------------------------------------------------------ operador

    private void setupWorkerInfo() {
        String name = secure.getString(KEY_WORKER_NAME, null);
        String place = secure.getString(KEY_WORKER_PLACE, null);
        if (name == null) {
            // migração: versões anteriores guardavam nome e posto em claro
            SharedPreferences legacy = getSharedPreferences(LEGACY_PREFS, MODE_PRIVATE);
            name = legacy.getString(KEY_WORKER_NAME, DEFAULT_NAME);
            place = legacy.getString(KEY_WORKER_PLACE, DEFAULT_PLACE);
            if (secure.putString(KEY_WORKER_NAME, name) && secure.putString(KEY_WORKER_PLACE, place)) {
                legacy.edit().clear().apply();
            }
        }
        updateOperatorDisplay(name, place != null ? place : DEFAULT_PLACE);
        binding.btnEditWorker.setOnClickListener(v -> showEditWorkerDialog());
    }

    private void updateOperatorDisplay(String name, String place) {
        binding.tvWorkerInfo.setText(String.format(Locale.US, "Operador: %s", name));
        binding.tvWorkerPlace.setText(String.format(Locale.US, "Posto: %s", place));
    }

    private void showEditWorkerDialog() {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_edit_worker, null);
        EditText etName = dialogView.findViewById(R.id.etWorkerName);
        EditText etPlace = dialogView.findViewById(R.id.etWorkerPlace);
        etName.setText(secure.getString(KEY_WORKER_NAME, DEFAULT_NAME));
        etPlace.setText(secure.getString(KEY_WORKER_PLACE, DEFAULT_PLACE));
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_title_operator)
                .setView(dialogView)
                .setPositiveButton(R.string.btn_save, (d, w) -> {
                    String newName = etName.getText().toString().trim();
                    String newPlace = etPlace.getText().toString().trim();
                    try {
                        Worker worker = new Worker(newName);
                        String place = newPlace.isEmpty() ? DEFAULT_PLACE : newPlace;
                        boolean saved = secure.putString(KEY_WORKER_NAME, worker.workerId())
                                & secure.putString(KEY_WORKER_PLACE, place);
                        if (!saved) {
                            Toast.makeText(this, "Não foi possível gravar o operador de forma cifrada.", Toast.LENGTH_LONG).show();
                        }
                        updateOperatorDisplay(worker.workerId(), place);
                    } catch (InvalidDomainException e) {
                        Toast.makeText(this, R.string.error_empty_worker, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    // ------------------------------------------------------------------ serviço

    private void setupServiceButton() {
        binding.btnToggleService.setOnClickListener(v -> {
            if (SensorService.isRunning()) {
                stopService(new Intent(this, SensorService.class));
            } else {
                startMonitoring();
            }
        });
    }

    private boolean hasLocationPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean startMonitoring() {
        if (!hasLocationPermission()) {
            // iniciar um serviço do tipo "location" sem a permissão derruba o app no Android 14
            Toast.makeText(this, "Conceda a permissão de localização para iniciar.", Toast.LENGTH_LONG).show();
            requestRequiredPermissions();
            return false;
        }
        ContextCompat.startForegroundService(this, new Intent(this, SensorService.class));
        return true;
    }

    // ------------------------------------------------------------------ laboratório

    private void setupLab() {
        binding.btnSimFall.setOnClickListener(v -> launchScenario(ScenarioKind.FALL));
        binding.btnSimStumble.setOnClickListener(v -> launchScenario(ScenarioKind.STUMBLE));
        binding.btnSimSpike.setOnClickListener(v -> launchScenario(ScenarioKind.SPIKE));
        binding.btnSimWalk.setOnClickListener(v -> launchScenario(ScenarioKind.WALK));
    }

    private void launchScenario(ScenarioKind kind) {
        if (runtime.isSimulating()) {
            Toast.makeText(this, "Já há um cenário em execução.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (SensorService.isRunning()) {
            runScenario(kind);
        } else if (startMonitoring()) {
            // o serviço leva um instante para criar o monitor e os executores
            uiHandler.postDelayed(() -> runScenario(kind), 1200);
        }
    }

    private void runScenario(ScenarioKind kind) {
        if (runtime.startScenario(kind)) {
            runtime.monitor().note("[SIMULAÇÃO] " + kind.label() + " — esperado: "
                    + (kind.expectsCheckIn() ? "abrir a confirmação \"você está bem?\"" : "NENHUM alerta"), System.currentTimeMillis());
        }
    }

    // ------------------------------------------------------------------ contatos e ajustes

    private void setupContacts() {
        binding.btnAddContact.setOnClickListener(v -> showAddContactDialog());

        long t = settings.timeoutMs();
        bindingTimeout = true;
        binding.toggleTimeout.check(t <= 15_000 ? R.id.btnTimeout15 : (t >= 60_000 ? R.id.btnTimeout60 : R.id.btnTimeout30));
        bindingTimeout = false;
        binding.toggleTimeout.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked || bindingTimeout) {
                return;
            }
            long ms = checkedId == R.id.btnTimeout15 ? 15_000L : (checkedId == R.id.btnTimeout60 ? 60_000L : 30_000L);
            settings.setTimeoutMs(ms);
            runtime.monitor().setTimeoutMs(ms);
        });

        binding.switchDryRun.setChecked(settings.dryRun());
        binding.switchDryRun.setOnCheckedChangeListener((b, checked) -> settings.setDryRun(checked));
        binding.tvSmsPermission.setOnClickListener(v -> fixReadiness());
    }

    private void showAddContactDialog() {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_add_contact, null);
        EditText etName = dialogView.findViewById(R.id.etContactName);
        EditText etPhone = dialogView.findViewById(R.id.etContactPhone);
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_title_contact)
                .setView(dialogView)
                .setPositiveButton(R.string.btn_save, (d, w) -> {
                    try {
                        EmergencyContact c = new EmergencyContact(etName.getText().toString(), etPhone.getText().toString());
                        boolean duplicate = false;
                        for (EmergencyContact x : contactStore.load()) {
                            duplicate |= x.phone().equals(c.phone());
                        }
                        if (duplicate) {
                            Toast.makeText(this, "Este telefone já está cadastrado.", Toast.LENGTH_SHORT).show();
                        } else if (contactStore.add(c)) {
                            Toast.makeText(this, "Contato salvo (cifrado).", Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(this, "FALHA ao gravar o contato de forma cifrada — veja o logcat (SecureStore).", Toast.LENGTH_LONG).show();
                        }
                        renderContacts();
                        if (!smsGranted()) {
                            requestRequiredPermissions();
                        }
                    } catch (InvalidDomainException e) {
                        Toast.makeText(this, R.string.error_invalid_contact, Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private void renderContacts() {
        LinearLayout box = binding.containerContacts;
        box.removeAllViews();
        List<EmergencyContact> list = contactStore.load();
        binding.tvContactsEmpty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
        for (EmergencyContact c : list) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView label = new TextView(this);
            label.setText(String.format(Locale.US, "%s  ·  %s", c.name(), c.phone()));
            label.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
            label.setTextSize(14f);
            row.addView(label, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            com.google.android.material.button.MaterialButton remove = new com.google.android.material.button.MaterialButton(
                    this, null, android.R.attr.borderlessButtonStyle);
            remove.setText("Remover");
            remove.setOnClickListener(v -> {
                contactStore.remove(c.phone());
                renderContacts();
            });
            row.addView(remove);
            box.addView(row);
        }
    }

    // ------------------------------------------------------------------ permissões

    private boolean smsGranted() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean fullScreenAllowed() {
        if (Build.VERSION.SDK_INT < 34) {
            return true;
        }
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        return nm == null || nm.canUseFullScreenIntent();
    }

    private void refreshReadiness() {
        StringBuilder sb = new StringBuilder();
        sb.append(smsGranted() ? "SMS: permissão concedida" : "SMS: permissão NÃO concedida — toque aqui para conceder");
        if (!fullScreenAllowed()) {
            sb.append("\nTela cheia sobre o bloqueio: NÃO permitida — toque aqui para permitir");
        }
        binding.tvSmsPermission.setText(sb.toString());
    }

    private void fixReadiness() {
        if (!smsGranted()) {
            requestRequiredPermissions();
        } else if (!fullScreenAllowed() && Build.VERSION.SDK_INT >= 34) {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + getPackageName())));
        }
    }

    private void requestRequiredPermissions() {
        List<String> permissions = new ArrayList<>();
        permissions.add(Manifest.permission.ACCESS_FINE_LOCATION);
        permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        permissions.add(Manifest.permission.SEND_SMS);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        List<String> needed = new ArrayList<>();
        for (String perm : permissions) {
            if (ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED) {
                needed.add(perm);
            }
        }
        if (!needed.isEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toArray(new String[0]), PERMISSION_REQUEST_CODE);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refreshReadiness();
    }

    // ------------------------------------------------------------------ atualização periódica (T5)

    private void refresh() {
        uiTick++;
        FallMonitor monitor = runtime.monitor();
        MonitorSnapshot s = monitor.snapshot();
        boolean running = SensorService.isRunning();

        renderStatus(s, running);
        renderWave(s);
        renderLab();

        if (s.state() == MonitorState.AWAITING_RESPONSE) {
            if (!checkInLaunched) {
                checkInLaunched = true;
                startActivity(new Intent(this, CheckInActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
            }
        } else {
            checkInLaunched = false;
        }

        if (uiTick % 5 == 0) {            // 2 Hz
            renderPipeline(s, running);
            renderLog(monitor);
        }
        if (uiTick % 10 == 0) {           // 1 Hz
            renderTaskTable();
        }
    }

    private void renderStatus(MonitorSnapshot s, boolean running) {
        int bg, fg;
        String label;
        switch (s.state()) {
            case MONITORING:
                bg = R.color.state_ok_bg; fg = R.color.state_ok_fg; label = "MONITORANDO";
                break;
            case IMPACT_PENDING:
                bg = R.color.state_warn_bg; fg = R.color.state_warn_fg; label = "IMPACTO DETECTADO";
                break;
            case AWAITING_RESPONSE:
                bg = R.color.state_danger_bg; fg = R.color.state_danger_fg; label = "AGUARDANDO RESPOSTA";
                break;
            case SAFE_CONFIRMED:
                bg = R.color.state_info_bg; fg = R.color.state_info_fg; label = "TUDO BEM";
                break;
            case ALERT_SENT:
                bg = R.color.state_alert_bg; fg = R.color.state_alert_fg; label = "ALERTA";
                break;
            default:
                bg = R.color.state_stopped_bg; fg = R.color.state_stopped_fg; label = "PARADO";
        }
        int bgc = ContextCompat.getColor(this, bg), fgc = ContextCompat.getColor(this, fg);
        binding.cardStatus.setCardBackgroundColor(bgc);
        for (TextView t : new TextView[]{binding.tvStateLabel, binding.tvHeadline, binding.tvDetail, binding.tvChips}) {
            t.setTextColor(fgc);
        }
        binding.tvStateLabel.setText(label);
        binding.tvHeadline.setText(s.headline());
        String detail = s.detail();
        if (s.state() == MonitorState.AWAITING_RESPONSE) {
            detail = String.format(Locale.US, "%s\nAlerta automático em %d s.", detail, (s.remainingMs() + 999) / 1000);
        }
        binding.tvDetail.setText(detail);

        StringBuilder chips = new StringBuilder();
        if (settings.dryRun()) {
            chips.append("●  MODO ENSAIO (sem SMS)   ");
        }
        if (s.simulated() || runtime.isSimulating()) {
            chips.append("●  SIMULAÇÃO   ");
        }
        if (running) {
            chips.append("●  Motor: ").append(s.engineName());
        }
        binding.tvChips.setText(chips.toString());
        binding.tvChips.setVisibility(chips.length() == 0 ? View.GONE : View.VISIBLE);

        binding.btnToggleService.setText(running ? R.string.btn_stop_service : R.string.btn_start_service);
        binding.btnToggleService.setBackgroundTintList(ColorStateList.valueOf(
                ContextCompat.getColor(this, running ? R.color.status_error : R.color.primary)));
    }

    private void renderWave(MonitorSnapshot s) {
        Fix[] snap = runtime.track().snapshot();
        int n = Math.min(snap.length, waveBuf.length);
        int off = snap.length - n;
        for (int i = 0; i < n; i++) {
            double x = snap[off + i].reading().accelerationX();
            double y = snap[off + i].reading().accelerationY();
            double z = snap[off + i].reading().accelerationZ();
            waveBuf[i] = (float) Math.sqrt(x * x + y * y + z * z);
        }
        binding.waveView.setData(waveBuf, n, 28f);
        binding.tvMagNow.setText(String.format(Locale.US, "%.1f", s.magnitudeNow()));
        binding.tvPeak.setText(String.format(Locale.US, "%.1f", s.peakLast5s()));
        binding.tvSpeed.setText(String.format(Locale.US, "%.1f m/s", s.speedMs()));
    }

    private void renderLab() {
        boolean sim = runtime.isSimulating();
        for (View b : new View[]{binding.btnSimFall, binding.btnSimStumble, binding.btnSimSpike, binding.btnSimWalk}) {
            b.setEnabled(!sim);
        }
        if (sim && runtime.activeScenario() != null) {
            int pct = (int) Math.round(runtime.scenarioProgress() * 100);
            binding.progressScenario.setProgress(pct);
            binding.tvScenarioStatus.setText(String.format(Locale.US, "Executando: %s — %d%%", runtime.activeScenario().label(), pct));
        } else {
            binding.progressScenario.setProgress(0);
            binding.tvScenarioStatus.setText("Nenhum cenário em execução.");
        }
    }

    private void renderPipeline(MonitorSnapshot s, boolean running) {
        AcquisitionStats st = SensorService.getStats();
        LocationEvidence loc = s.lastLocation();
        String gps;
        if (loc == null) {
            gps = "sem fix (a posição será informada como indisponível no alerta)";
        } else {
            gps = String.format(Locale.US, "precisão ~%.0f m, há %d s", loc.accuracyMeters(),
                    Math.max(0, (System.currentTimeMillis() - loc.timestampMillis()) / 1000));
        }
        String rate = running
                ? String.format(Locale.US, "%.1f Hz (alvo 50) · jitter méd %.1f ms, máx %d ms",
                st.getActualFrequencyHz(), st.getAverageJitterMs(), st.getMaxJitterMs())
                : "—";
        String text = String.format(Locale.US,
                "Buffer        : %d/%d amostras (descartadas p/ carimbo: %d)\n"
                        + "Taxa          : %s\n"
                        + "Reconciliação : resíduo %.4f → %.4f · erros grosseiros: %d\n"
                        + "Motor ativo   : %s\n"
                        + "GPS           : %s\n"
                        + "%s\n"
                        + "Último alerta : %s",
                s.bufferSize(), s.bufferCapacity(), runtime.droppedSamples(), rate,
                s.residualBefore(), s.residualAfter(), s.grossErrors(), s.engineName(), gps, s.learning(), s.lastAlert());
        binding.tvPipeline.setText(text);
    }

    private void renderLog(FallMonitor monitor) {
        List<String> lines = monitor.recentLog();
        if (lines.isEmpty()) {
            binding.tvLogContent.setText("Nenhum evento ainda.");
            return;
        }
        StringBuilder sb = new StringBuilder();
        int from = Math.max(0, lines.size() - 40);
        for (int i = lines.size() - 1; i >= from; i--) {
            sb.append(lines.get(i)).append('\n');
        }
        binding.tvLogContent.setText(sb.toString().trim());
    }

    /** Tabela de tarefas com Ci MEDIDO (Profiler) e tempo de resposta CALCULADO (Rate Monotonic). */
    private void renderTaskTable() {
        Profiler p = runtime.profiler();
        Profiler.TaskStats t1 = p.stats("T1 Aquisição"), t3 = p.stats("T3 Agente"), t5 = p.stats("T5 UI"), t4 = p.stats("T4 WLS");
        StringBuilder sb = new StringBuilder();
        sb.append("Tarefa         T    D   Cméd  Cp99  Cmáx  Jmáx\n");
        sb.append(row("T1 Aquisição", 20, 20, t1));
        sb.append(row("T3 Agente", 100, 100, t3));
        sb.append(row("  └ T4 WLS", 0, 0, t4));
        sb.append(row("T5 UI", 100, 100, t5));
        binding.tvTaskTable.setText(sb.toString().trim());

        if (!t1.hasData() || !t3.hasData() || !t5.hasData()) {
            binding.tvTaskVerdict.setText("Aguardando medições — inicie o monitoramento.");
            return;
        }
        // Ci = MÁXIMO observado (estimativa conservadora do pior caso, NÃO uma prova de WCET)
        RateMonotonicAnalyzer.Analysis a = RateMonotonicAnalyzer.analyze(List.of(
                new RateMonotonicAnalyzer.TaskSpec("T1", 20, 20, t1.maxMs()),
                new RateMonotonicAnalyzer.TaskSpec("T3", 100, 100, t3.maxMs()),
                new RateMonotonicAnalyzer.TaskSpec("T5", 100, 100, t5.maxMs())));
        StringBuilder v = new StringBuilder();
        for (RateMonotonicAnalyzer.TaskResult r : a.results()) {
            v.append(String.format(Locale.US, "R(%s)=%.2f ms%s  ", r.spec().name(), r.responseMs(), r.meetsDeadline() ? "" : " (>D!)"));
        }
        v.append(String.format(Locale.US, "\nU=%.1f%% (limite Liu-Layland %.1f%%). ", a.utilization() * 100, a.liuLaylandBound() * 100));
        v.append(a.schedulable() ? "Conclusão: ESCALONÁVEL" : "Conclusão: NÃO escalonável");
        v.append(" (RM, 1 CPU, sem bloqueio; C = máx. observado).");
        binding.tvTaskVerdict.setText(v.toString());
    }

    private static String row(String name, double t, double d, Profiler.TaskStats s) {
        String td = t > 0 ? String.format(Locale.US, "%4.0f %4.0f", t, d) : "   —    —";
        if (!s.hasData()) {
            return String.format(Locale.US, "%-13s %s      —     —     —     —\n", name, td);
        }
        return String.format(Locale.US, "%-13s %s %5.2f %5.2f %5.2f %5.2f\n", name, td,
                s.meanMs(), s.p99Ms(), s.maxMs(), s.jitterMaxMs());
    }

    @Override
    protected void onDestroy() {
        uiHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
