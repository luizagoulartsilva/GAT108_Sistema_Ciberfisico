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
import br.ufla.gat108.agent.AgentLoop;
import br.ufla.gat108.agent.FallModel;
import br.ufla.gat108.agent.FallModelEngine;
import br.ufla.gat108.cooperation.FleetNode;
import br.ufla.gat108.realtime.ThermalGovernor;
import br.ufla.gat108.simulation.BlindTrial;
import br.ufla.gat108.simulation.SpeedupBenchmark;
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

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
    /** Trabalho pesado ou de rede (treino, ensaio, speedup, frota) — nunca na thread da tela. */
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private volatile String validationText = "Nenhum ensaio executado nesta sessão.";
    private volatile String fleetResult = "";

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

        runtime.init(getFilesDir(), Build.MODEL);
        secure = new SecureStore(this);
        settings = new AppSettings(this);
        contactStore = new ContactStore(this);

        setupWorkerInfo();
        setupServiceButton();
        setupLab();
        setupContacts();
        setupAgentCard();
        setupThermalCard();
        setupFleetCard();
        setupValidationCard();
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

    // ------------------------------------------------------------------ agente / modelo (Cap. 8)

    private void setupAgentCard() {
        binding.btnModelOn.setOnClickListener(v -> {
            binding.btnModelOn.setEnabled(false);
            bg.submit(() -> {
                String msg = runtime.installModel();
                uiHandler.post(() -> {
                    binding.btnModelOn.setEnabled(true);
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                });
            });
        });
        binding.btnModelOff.setOnClickListener(v ->
                Toast.makeText(this, runtime.removeModel(), Toast.LENGTH_LONG).show());
    }

    private void renderAgentCard() {
        FallModelEngine me = runtime.modelEngine();
        FallModel m = me.currentModel();
        AgentLoop agent = runtime.monitor().agent();
        StringBuilder sb = new StringBuilder();
        if (m == null) {
            sb.append("Modelo: DESLIGADO (arquivo ausente) → decide o RuleEngine (assinatura)\n");
        } else if (me.isPaused()) {
            sb.append("Modelo: PAUSADO por ").append(me.pauseReason()).append(" → decide o RuleEngine\n");
        } else {
            sb.append(String.format(Locale.US, "Modelo: LIGADO · treinado %s · %d exemplos · limiar %.2f\n",
                    m.trainedAt(), m.trainSamples(), m.fallThreshold()));
        }
        sb.append(String.format(Locale.US, "Orçamento de latência do modelo: %d ms\n", agent.getBudgetMs()));
        sb.append("Motor   chamadas válidas inválid. estouros absten. quedas  t méd\n");
        for (Map.Entry<String, AgentLoop.EngineStats> e : agent.statsSnapshot().entrySet()) {
            AgentLoop.EngineStats st = e.getValue();
            String name = e.getKey().length() > 7 ? e.getKey().substring(0, 7) : e.getKey();
            sb.append(String.format(Locale.US, "%-7s %8d %7d %8d %8d %7d %6d %5.2f ms\n",
                    name, st.calls, st.valid, st.invalid, st.timeouts, st.abstentions, st.falls, st.meanMs()));
        }
        binding.tvModelStatus.setText(sb.toString().trim());

        AgentLoop.Trace t = agent.lastTrace();
        StringBuilder j = new StringBuilder();
        j.append("Última chamada (").append(t.engine()).append(", ")
                .append(String.format(Locale.US, "%.2f ms", t.latencyMs())).append(t.valid() ? ", VÁLIDA" : ", INVÁLIDA").append("):\n");
        j.append(t.rawOutput() == null || t.rawOutput().isEmpty() ? "—" : t.rawOutput());
        if (t.error() != null) {
            j.append("\nMotivo: ").append(t.error());
        }
        if (t.note() != null && !t.note().isEmpty()) {
            j.append("\nObs.: ").append(t.note());
        }
        if (t.shadowOutput() != null) {
            j.append("\nÀ sombra (").append(t.shadowEngine()).append("): ").append(t.shadowOutput());
        }
        binding.tvAgentJson.setText(j.toString());
    }

    // ------------------------------------------------------------------ malha térmica

    private void setupThermalCard() {
        binding.btnHeatSim.setOnClickListener(v -> {
            runtime.setHeatingSim(true);
            runtime.monitor().note("[SIMULAÇÃO] Aquecimento: +1 °C a cada 2 s sobre a leitura real da bateria", System.currentTimeMillis());
        });
        binding.btnHeatReset.setOnClickListener(v -> {
            runtime.setHeatingSim(false);
            runtime.monitor().note("[SIMULAÇÃO] Aquecimento desligado: deslocamento cai 1 °C a cada 2 s", System.currentTimeMillis());
        });
    }

    private void renderThermalCard(boolean running) {
        ThermalGovernor g = runtime.thermal();
        if (!running || Double.isNaN(g.lastTemp())) {
            binding.tvThermal.setText("Inicie o monitoramento para ler a temperatura da bateria.");
            return;
        }
        ThermalGovernor.Level lv = g.level();
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US, "Temperatura: %.1f °C (simulado +%.0f °C)\nNível: %s · T1 = %d ms (%.0f Hz) · modelo %s\n",
                g.lastTemp(), runtime.thermalSimOffsetC(), lv, SensorService.currentT1PeriodMs(),
                1000.0 / SensorService.currentT1PeriodMs(), lv.modelAllowed ? "liberado" : "PAUSADO"));
        List<ThermalGovernor.Sample> h = g.history();
        int from = Math.max(0, h.size() - 8);
        sb.append("Últimas leituras (°C → T1 ms): ");
        for (int i = from; i < h.size(); i++) {
            sb.append(String.format(Locale.US, "%.1f→%d  ", h.get(i).tempC(), h.get(i).level().t1PeriodMs));
        }
        binding.tvThermal.setText(sb.toString().trim());
    }

    // ------------------------------------------------------------------ frota

    private void setupFleetCard() {
        binding.btnFleetSync.setOnClickListener(v -> {
            String host = binding.etPeerHost.getText().toString().trim();
            FleetNode f = runtime.fleet();
            if (host.isEmpty() || f == null) {
                Toast.makeText(this, "Digite o IP do outro nó.", Toast.LENGTH_SHORT).show();
                return;
            }
            fleetResult = "Sincronizando com " + host + "…";
            bg.submit(() -> {
                try {
                    FleetNode.ClockSync c = f.syncWith(host, FleetNode.DEFAULT_PORT, 8);
                    fleetResult = String.format(Locale.US, "Par %s: deriva %+d ms, atraso %d ms (melhor de %d trocas)",
                            c.peerId(), c.offsetMs(), c.delayMs(), c.exchanges());
                } catch (Exception e) {
                    fleetResult = "Falha ao falar com " + host + ": " + e.getMessage() + " (mesma rede? app aberto no outro nó?)";
                }
            });
        });
        binding.btnFleetSend.setOnClickListener(v -> {
            FleetNode f = runtime.fleet();
            if (f == null || f.peers().isEmpty()) {
                Toast.makeText(this, "Sincronize com um par antes.", Toast.LENGTH_SHORT).show();
                return;
            }
            LocationEvidence loc = runtime.monitor().snapshot().lastLocation();
            double lat = loc != null ? loc.latitude() : SafetyRuntime.DEFAULT_LAT;
            double lon = loc != null ? loc.longitude() : SafetyRuntime.DEFAULT_LON;
            long now = System.currentTimeMillis();
            bg.submit(() -> {
                // queda de TESTE: registra localmente e avisa os pares (o par funde se também viu uma queda)
                f.recordLocalAlert(now, lat, lon, 35.0);
                int ok = f.broadcastAlert(new FleetNode.Alert(f.id(), now, lat, lon, 35.0));
                fleetResult = "[SIMULAÇÃO] Queda de teste enviada a " + ok + " par(es)";
            });
        });
    }

    private void renderFleetCard() {
        FleetNode f = runtime.fleet();
        if (f == null) {
            binding.tvFleet.setText("—");
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Este nó: ").append(f.id()).append(f.isRunning() ? " (ouvindo)" : " (parado: inicie o monitoramento)").append('\n');
        sb.append("Meu IP: ").append(String.join(", ", FleetNode.localAddresses())).append(" porta ").append(FleetNode.DEFAULT_PORT).append('\n');
        for (FleetNode.ClockSync c : f.peers().values()) {
            sb.append(String.format(Locale.US, "Par %s @ %s: deriva %+d ms, atraso %d ms\n", c.peerId(), c.host(), c.offsetMs(), c.delayMs()));
        }
        List<FleetNode.Fusion> fs = f.fusions();
        sb.append("Alertas locais: ").append(f.localAlerts().size()).append(" · eventos fundidos: ").append(fs.size()).append('\n');
        for (int i = Math.max(0, fs.size() - 3); i < fs.size(); i++) {
            sb.append("• ").append(fs.get(i).describe()).append('\n');
        }
        if (!fleetResult.isEmpty()) {
            sb.append(fleetResult);
        }
        binding.tvFleet.setText(sb.toString().trim());
    }

    // ------------------------------------------------------------------ validação (Cap. 10)

    private void setupValidationCard() {
        binding.btnBlindTrial.setOnClickListener(v -> runValidation(false));
        binding.btnSpeedup.setOnClickListener(v -> runValidation(true));
    }

    private void runValidation(boolean speedup) {
        binding.btnBlindTrial.setEnabled(false);
        binding.btnSpeedup.setEnabled(false);
        validationText = speedup ? "Medindo speedup (1/2/4/8 threads × 5 repetições)… isto leva ~1 min." : "Rodando ensaio cego (400 cenários × 4 motores)…";
        bg.submit(() -> {
            try {
                File model = new File(getCacheDir(), "modelo_ensaio.json");   // não mexe no modelo do monitor
                if (speedup) {
                    if (!model.isFile()) {
                        BlindTrial.run(model, 10);
                    }
                    SpeedupBenchmark.Result r = SpeedupBenchmark.measure(new int[]{1, 2, 4, 8}, 5, 120, model);
                    validationText = "SPEEDUP (" + Build.MODEL + ")\n" + r.table();
                } else {
                    long t0 = System.nanoTime();
                    List<BlindTrial.Metrics> ms = BlindTrial.run(model, 400);
                    StringBuilder sb = new StringBuilder("ENSAIO CEGO (" + Build.MODEL + ", congelado em " + BlindTrial.FROZEN_AT + ")\n");
                    sb.append("Motor                  Acur  Prec  Sens   F1  inválidas\n");
                    for (BlindTrial.Metrics m : ms) {
                        String n = m.engine().length() > 22 ? m.engine().substring(0, 22) : m.engine();
                        sb.append(String.format(Locale.US, "%-22s %4.1f %5.1f %5.1f %5.1f  %d/%d\n", n,
                                m.accuracy() * 100, m.precision() * 100, m.recall() * 100, m.f1() * 100, m.invalid(), m.decisions()));
                    }
                    sb.append(String.format(Locale.US, "(%.1f s)", (System.nanoTime() - t0) / 1e9));
                    validationText = sb.toString();
                }
                runtime.monitor().note(validationText.replace('\n', ' '), System.currentTimeMillis());
            } catch (Throwable e) {
                validationText = "Falha no ensaio: " + e;
            } finally {
                uiHandler.post(() -> {
                    binding.btnBlindTrial.setEnabled(true);
                    binding.btnSpeedup.setEnabled(true);
                });
            }
        });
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
            renderAgentCard();
            renderThermalCard(running);
            renderFleetCard();
            binding.tvValidation.setText(validationText);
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
        long p1 = SensorService.currentT1PeriodMs();
        sb.append(row("T1 Aquisição", p1, p1, t1));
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
                new RateMonotonicAnalyzer.TaskSpec("T1", p1, p1, t1.maxMs()),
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
        bg.shutdownNow();
        super.onDestroy();
    }
}
