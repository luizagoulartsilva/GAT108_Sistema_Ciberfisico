package br.ufla.gat108.cooperation;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Nó da frota (Capacidade 9): transporte HTTP mínimo sobre o ponto de acesso local (sem nuvem), estimativa de
 * deriva de relógio pelo método de quatro carimbos (NTP) e fusão de alertas de queda observados por mais de um
 * nó. Os aparelhos ficam na MESMA rede (um abre o ponto de acesso; a rede da universidade isola clientes).
 *
 * <pre>
 *  GET  /tempo   → {"no","t1","t2"}            t1 = chegada, t2 = saída, no relógio do servidor
 *  POST /alerta  ← {"no","instante_ms","lat","lon","pico","offset_ms"}  → {"fundido",...}
 *  GET  /estado  → nó, pares, alertas locais e eventos fundidos
 * </pre>
 * Deriva: θ = ((t1 − t0) + (t2 − t3)) / 2 e atraso δ = (t3 − t0) − (t2 − t1); de várias trocas fica a de menor δ.
 */
public final class FleetNode {

    public static final int DEFAULT_PORT = 8765;
    public static final double FUSE_RADIUS_M = 50.0;
    public static final long FUSE_WINDOW_MS = 2_000L;

    public record Alert(String node, long atMs, double lat, double lon, double peak) { }

    /** Resultado de uma sincronização com um par. offset = relógio do par − relógio local. */
    public record ClockSync(String peerId, String host, int port, long offsetMs, long delayMs, int exchanges, long atMs) { }

    /** Evento fundido: o mesmo acidente visto por dois nós. "antes" usa carimbos crus; "depois", corrigidos. */
    public record Fusion(Alert local, Alert remote, long offsetMs, long dtRawMs, long dtCorrectedMs, double distM,
                         boolean fusedBefore, boolean fusedAfter, long fusedAtMs, double fusedLat, double fusedLon,
                         double fusedPeak) {
        public String describe() {
            return String.format(Locale.US,
                    "%s+%s · Δt cru %d ms → corrigido %d ms (deriva %d ms) · %.0f m · antes: %s · depois: %s",
                    local.node(), remote.node(), dtRawMs, dtCorrectedMs, offsetMs, distM,
                    fusedBefore ? "FUNDIDO" : "2 alertas", fusedAfter ? "FUNDIDO" : "2 alertas");
        }
    }

    private final String nodeId;
    private final int port;
    private final LongSupplier clock;
    private volatile ServerSocket server;
    private ExecutorService pool;
    private final List<Alert> localAlerts = Collections.synchronizedList(new ArrayList<>());
    private final List<Fusion> fusions = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, ClockSync> peers = Collections.synchronizedMap(new LinkedHashMap<>());
    private final NodeCoordinator coordinator;
    private volatile Consumer<String> log = s -> { };

    public FleetNode(String nodeId, int port, LongSupplier clock) {
        this.nodeId = nodeId;
        this.port = port;
        this.clock = clock;
        this.coordinator = new NodeCoordinator(nodeId);
    }

    public String id() { return nodeId; }
    public int port() { return server != null ? server.getLocalPort() : port; }
    public boolean isRunning() { return server != null && !server.isClosed(); }
    public long now() { return clock.getAsLong(); }
    public void setLog(Consumer<String> l) { this.log = l != null ? l : s -> { }; }
    public List<Fusion> fusions() { synchronized (fusions) { return new ArrayList<>(fusions); } }
    public List<Alert> localAlerts() { synchronized (localAlerts) { return new ArrayList<>(localAlerts); } }
    public Map<String, ClockSync> peers() { synchronized (peers) { return new LinkedHashMap<>(peers); } }
    public NodeCoordinator coordinator() { return coordinator; }

    // ------------------------------------------------------------------ servidor

    public synchronized void start() throws IOException {
        if (isRunning()) {
            return;
        }
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(port));
        server = ss;
        pool = Executors.newFixedThreadPool(3, r -> {
            Thread t = new Thread(r, "fleet-" + nodeId);
            t.setDaemon(true);
            return t;
        });
        pool.submit(this::acceptLoop);
        log.accept("Frota: nó " + nodeId + " ouvindo na porta " + port());
    }

    public synchronized void stop() {
        try {
            if (server != null) {
                server.close();
            }
        } catch (IOException ignored) {
            // encerramento
        }
        server = null;
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    private void acceptLoop() {
        while (isRunning()) {
            try {
                Socket s = server.accept();
                ExecutorService p = pool;
                if (p != null) {
                    p.submit(() -> handle(s));
                } else {
                    s.close();
                }
            } catch (IOException e) {
                if (!isRunning()) {
                    return;
                }
            } catch (RuntimeException e) {
                return;
            }
        }
    }

    private void handle(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(3000);
            InputStream in = sock.getInputStream();
            String head = readHead(in);
            long t1 = clock.getAsLong();                      // chegada (relógio deste nó)
            String[] lines = head.split("\r\n");
            String[] req = lines[0].split(" ");
            String method = req[0];
            String path = req.length > 1 ? req[1] : "/";
            int len = 0;
            for (String l : lines) {
                if (l.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                    len = Integer.parseInt(l.substring(15).trim());
                }
            }
            byte[] body = readN(in, Math.min(len, 16_384));
            String json;
            int code = 200;
            if ("GET".equals(method) && path.startsWith("/tempo")) {
                json = new JSONObject().put("no", nodeId).put("t1", t1).put("t2", clock.getAsLong()).toString();
            } else if ("POST".equals(method) && path.startsWith("/alerta")) {
                json = onRemoteAlert(new JSONObject(new String(body, StandardCharsets.UTF_8))).toString();
            } else if ("GET".equals(method) && path.startsWith("/estado")) {
                json = state().toString();
            } else {
                code = 404;
                json = "{\"erro\":\"rota desconhecida\"}";
            }
            byte[] out = json.getBytes(StandardCharsets.UTF_8);
            OutputStream os = sock.getOutputStream();
            os.write(("HTTP/1.1 " + code + (code == 200 ? " OK" : " Not Found") + "\r\nContent-Type: application/json\r\n"
                    + "Content-Length: " + out.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            os.write(out);
            os.flush();
        } catch (Exception e) {
            log.accept("Frota: requisição descartada (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Lê até {@code max} bytes ou o fim do fluxo (readNBytes/readAllBytes só existem a partir do Android 13). */
    private static byte[] readN(InputStream in, int max) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int r;
        while (b.size() < max && (r = in.read(buf, 0, Math.min(buf.length, max - b.size()))) != -1) {
            b.write(buf, 0, r);
        }
        return b.toByteArray();
    }

    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c, state = 0;
        while ((c = in.read()) != -1) {
            b.write(c);
            state = (c == '\r' && (state == 0 || state == 2)) ? state + 1 : (c == '\n' && (state == 1 || state == 3)) ? state + 1 : 0;
            if (state == 4 || b.size() > 8192) {
                break;
            }
        }
        return b.toString(StandardCharsets.US_ASCII.name());
    }

    private JSONObject state() throws JSONException {
        JSONObject o = new JSONObject().put("no", nodeId).put("agora_ms", clock.getAsLong());
        JSONArray ps = new JSONArray();
        for (ClockSync c : peers().values()) {
            ps.put(new JSONObject().put("no", c.peerId()).put("host", c.host()).put("deriva_ms", c.offsetMs()).put("atraso_ms", c.delayMs()));
        }
        o.put("pares", ps);
        JSONArray fs = new JSONArray();
        for (Fusion f : fusions()) {
            fs.put(f.describe());
        }
        o.put("fusoes", fs);
        o.put("alertas_locais", localAlerts().size());
        return o;
    }

    // ------------------------------------------------------------------ alertas e fusão

    /** Alerta observado por ESTE nó (chamado pelo monitor ao detectar queda). */
    public void recordLocalAlert(long atMs, double lat, double lon, double peak) {
        Alert a = new Alert(nodeId, atMs, lat, lon, peak);
        localAlerts.add(a);
        coordinator.shouldConsolidateAlert(new NodeMessage(nodeId, NodeMessage.TYPE_FALL_ALERT, atMs, lat, lon, peak, "local"),
                FUSE_RADIUS_M, FUSE_WINDOW_MS);
    }

    private JSONObject onRemoteAlert(JSONObject o) throws JSONException {
        String from = o.getString("no");
        long at = o.getLong("instante_ms");
        long offset = o.optLong("offset_ms", 0);   // relógio deste nó − relógio do remetente, estimado pelo remetente
        Alert remote = new Alert(from, at, o.getDouble("lat"), o.getDouble("lon"), o.optDouble("pico", 0));
        coordinator.registerPeerHeartbeat(from, clock.getAsLong());
        Fusion best = null;
        for (Alert l : localAlerts()) {
            long raw = Math.abs(l.atMs() - remote.atMs());
            long corr = Math.abs(l.atMs() - (remote.atMs() + offset));
            double d = NodeCoordinator.calculateApproximateDistanceMeters(l.lat(), l.lon(), remote.lat(), remote.lon());
            boolean before = raw <= FUSE_WINDOW_MS && d <= FUSE_RADIUS_M;
            boolean after = corr <= FUSE_WINDOW_MS && d <= FUSE_RADIUS_M;
            if (best == null || corr < best.dtCorrectedMs()) {
                best = new Fusion(l, remote, offset, raw, corr, d, before, after,
                        (l.atMs() + remote.atMs() + offset) / 2, (l.lat() + remote.lat()) / 2, (l.lon() + remote.lon()) / 2,
                        Math.max(l.peak(), remote.peak()));
            }
        }
        JSONObject r = new JSONObject().put("no", nodeId);
        if (best != null) {
            fusions.add(best);
            log.accept("Frota: " + best.describe());
            r.put("fundido", best.fusedAfter()).put("fundido_sem_correcao", best.fusedBefore())
                    .put("dt_cru_ms", best.dtRawMs()).put("dt_corrigido_ms", best.dtCorrectedMs())
                    .put("dist_m", Math.round(best.distM()));
        } else {
            log.accept("Frota: alerta de " + from + " recebido; nenhum alerta local para fundir");
            r.put("fundido", false).put("motivo", "nenhum alerta local");
        }
        return r;
    }

    // ------------------------------------------------------------------ cliente

    /** Sincroniza com um par: {@code n} trocas de quatro carimbos, fica a de menor atraso. */
    public ClockSync syncWith(String host, int port, int n) throws IOException {
        long bestDelay = Long.MAX_VALUE, bestOffset = 0;
        String peerId = host;
        for (int i = 0; i < n; i++) {
            long t0 = clock.getAsLong();
            JSONObject r = request(host, port, "GET", "/tempo", null);
            long t3 = clock.getAsLong();
            try {
                long t1 = r.getLong("t1"), t2 = r.getLong("t2");
                peerId = r.optString("no", host);
                long delay = (t3 - t0) - (t2 - t1);
                long offset = Math.round(((t1 - t0) + (t2 - t3)) / 2.0);
                if (delay < bestDelay) {
                    bestDelay = delay;
                    bestOffset = offset;
                }
            } catch (JSONException e) {
                throw new IOException("resposta inválida de " + host);
            }
        }
        ClockSync c = new ClockSync(peerId, host, port, bestOffset, bestDelay, n, clock.getAsLong());
        peers.put(peerId, c);
        coordinator.registerPeerHeartbeat(peerId, clock.getAsLong());
        log.accept(String.format(Locale.US, "Frota: %s em %s — deriva %+d ms, atraso %d ms (%d trocas)", peerId, host, bestOffset, bestDelay, n));
        return c;
    }

    /** Envia um alerta local a um par já sincronizado; devolve a resposta (fusão ou não). */
    public JSONObject sendAlert(ClockSync peer, Alert a) throws IOException {
        try {
            JSONObject body = new JSONObject().put("no", nodeId).put("instante_ms", a.atMs()).put("lat", a.lat())
                    .put("lon", a.lon()).put("pico", a.peak()).put("offset_ms", peer.offsetMs());
            return request(peer.host(), peer.port(), "POST", "/alerta", body.toString());
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    /** Envia o alerta a todos os pares conhecidos; falha em um par não impede os outros. */
    public int broadcastAlert(Alert a) {
        int ok = 0;
        for (ClockSync p : peers().values()) {
            try {
                JSONObject r = sendAlert(p, a);
                ok++;
                log.accept("Frota: alerta enviado a " + p.peerId() + " → " + r);
            } catch (IOException e) {
                log.accept("Frota: falha ao enviar a " + p.peerId() + " (" + e.getMessage() + ")");
            }
        }
        return ok;
    }

    static JSONObject request(String host, int port, String method, String path, String body) throws IOException {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), 2000);
            s.setSoTimeout(3000);
            byte[] b = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            OutputStream os = s.getOutputStream();
            os.write((method + " " + path + " HTTP/1.1\r\nHost: " + host + "\r\nContent-Type: application/json\r\n"
                    + "Content-Length: " + b.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            os.write(b);
            os.flush();
            InputStream in = s.getInputStream();
            String head = readHead(in);
            if (!head.startsWith("HTTP/1.1 200") && !head.startsWith("HTTP/1.0 200")) {
                throw new IOException("HTTP " + (head.length() > 12 ? head.substring(9, 12) : "?"));
            }
            byte[] rest = readN(in, 65_536);
            return new JSONObject(new String(rest, StandardCharsets.UTF_8));
        } catch (JSONException e) {
            throw new IOException("JSON inválido do par");
        }
    }

    /** Endereços IPv4 locais (para mostrar na tela qual IP o outro aparelho deve usar). */
    public static List<String> localAddresses() {
        List<String> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> as = ni.getInetAddresses();
                while (as.hasMoreElements()) {
                    InetAddress a = as.nextElement();
                    if (a instanceof Inet4Address) {
                        out.add(a.getHostAddress());
                    }
                }
            }
        } catch (SocketException ignored) {
            // sem rede
        }
        return out;
    }
}
