"""
Nó de frota em Python (mesmo protocolo do FleetNode.java) — para usar o notebook como 2º nó na demonstração.
Só biblioteca padrão. Notebook e celular na MESMA rede (o celular abre o ponto de acesso e o notebook conecta).

  python no_frota.py servir                      # fica ouvindo na porta 8765 (o celular sincroniza com o IP do notebook)
  python no_frota.py servir --deslocar 3000      # idem, com o relógio deslocado +3 s (mostra a deriva sendo corrigida)
  python no_frota.py sincronizar 192.168.43.1    # mede a deriva contra o celular
  python no_frota.py queda 192.168.43.1          # registra uma queda local agora e envia ao celular (fusão)
"""
import json, socket, sys, threading, time, math
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORTA = 8765
DESLOC = 0
NO = "notebook"
alertas = []          # (instante_ms, lat, lon, pico)
fusoes = []
LAT, LON = -21.2250, -44.9780


def agora():
    return int(time.time() * 1000) + DESLOC


def dist(a1, o1, a2, o2):
    r = 6371000
    dla, dlo = math.radians(a2 - a1), math.radians(o2 - o1)
    h = math.sin(dla / 2) ** 2 + math.cos(math.radians(a1)) * math.cos(math.radians(a2)) * math.sin(dlo / 2) ** 2
    return 2 * r * math.atan2(math.sqrt(h), math.sqrt(1 - h))


class H(BaseHTTPRequestHandler):
    def _json(self, o):
        b = json.dumps(o).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def do_GET(self):
        t1 = agora()
        if self.path.startswith("/tempo"):
            self._json({"no": NO, "t1": t1, "t2": agora()})
        elif self.path.startswith("/estado"):
            self._json({"no": NO, "agora_ms": agora(), "fusoes": fusoes, "alertas_locais": len(alertas)})
        else:
            self.send_error(404)

    def do_POST(self):
        if not self.path.startswith("/alerta"):
            return self.send_error(404)
        o = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))))
        off = int(o.get("offset_ms", 0))
        melhor = None
        for (t, la, lo, pk) in alertas:
            cru = abs(t - o["instante_ms"]); cor = abs(t - (o["instante_ms"] + off))
            d = dist(la, lo, o["lat"], o["lon"])
            r = {"fundido": cor <= 2000 and d <= 50, "fundido_sem_correcao": cru <= 2000 and d <= 50,
                 "dt_cru_ms": cru, "dt_corrigido_ms": cor, "dist_m": round(d)}
            if melhor is None or cor < melhor["dt_corrigido_ms"]:
                melhor = r
        if melhor is None:
            melhor = {"fundido": False, "motivo": "nenhum alerta local"}
        melhor["no"] = NO
        fusoes.append({"de": o["no"], **melhor})
        print("Alerta de", o["no"], "→", melhor)
        self._json(melhor)

    def log_message(self, *a):
        pass


def pedir(host, metodo, caminho, corpo=None):
    s = socket.create_connection((host, PORTA), timeout=3)
    b = json.dumps(corpo).encode() if corpo is not None else b""
    s.sendall(f"{metodo} {caminho} HTTP/1.1\r\nHost: {host}\r\nContent-Type: application/json\r\nContent-Length: {len(b)}\r\nConnection: close\r\n\r\n".encode() + b)
    dados = b""
    while True:
        c = s.recv(4096)
        if not c:
            break
        dados += c
    s.close()
    return json.loads(dados.split(b"\r\n\r\n", 1)[1])


def sincronizar(host, n=8):
    melhor = None
    for _ in range(n):
        t0 = agora(); r = pedir(host, "GET", "/tempo"); t3 = agora()
        atraso = (t3 - t0) - (r["t2"] - r["t1"]); off = round(((r["t1"] - t0) + (r["t2"] - t3)) / 2)
        if melhor is None or atraso < melhor[1]:
            melhor = (off, atraso, r["no"])
    print(f"Par {melhor[2]} em {host}: deriva {melhor[0]:+d} ms, atraso {melhor[1]} ms (melhor de {n})")
    return melhor


if __name__ == "__main__":
    args = sys.argv[1:]
    if "--deslocar" in args:
        i = args.index("--deslocar"); DESLOC = int(args[i + 1]); del args[i:i + 2]
    cmd = args[0] if args else "servir"
    if cmd == "servir":
        ip = socket.gethostbyname(socket.gethostname())
        print(f"Nó '{NO}' ouvindo em {ip}:{PORTA} (relógio deslocado {DESLOC:+d} ms). Ctrl+C para sair.")
        print("Dica: para registrar uma queda local enquanto serve, digite q + Enter.")
        srv = ThreadingHTTPServer(("0.0.0.0", PORTA), H)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        for linha in sys.stdin:
            if linha.strip() == "q":
                alertas.append((agora(), LAT, LON, 33.0)); print("Queda local registrada às", agora())
    elif cmd == "sincronizar":
        sincronizar(args[1])
    elif cmd == "queda":
        off, _, _ = sincronizar(args[1])
        t = agora(); alertas.append((t, LAT, LON, 33.0))
        print("Resposta:", pedir(args[1], "POST", "/alerta", {"no": NO, "instante_ms": t, "lat": LAT, "lon": LON, "pico": 33.0, "offset_ms": off}))
