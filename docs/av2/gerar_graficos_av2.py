"""Gera as figuras da AV2 a partir de docs/av2/dados/*.csv (produzidos por Av2Evidencias.java)."""
import csv, os, statistics as st
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

AQUI = os.path.dirname(os.path.abspath(__file__))
D = os.path.join(AQUI, "dados")
OUT = os.path.join(AQUI, "..", "images", "av2")
os.makedirs(OUT, exist_ok=True)
C = ["#257de0", "#f47230", "#00b894", "#f2a600"]   # ordem categórica fixa
TXT, TXT2, GRID = "#191919", "#666666", "#e6e6e6"
plt.rcParams.update({"font.size": 11, "axes.edgecolor": "#bbbbbb", "axes.labelcolor": TXT, "xtick.color": TXT2,
                     "ytick.color": TXT2, "axes.spines.top": False, "axes.spines.right": False,
                     "axes.grid": True, "grid.color": GRID, "grid.linewidth": 0.8, "axes.axisbelow": True,
                     "figure.dpi": 150, "savefig.bbox": "tight"})

def rows(name):
    with open(os.path.join(D, name), encoding="utf-8") as f:
        return list(csv.DictReader(f))

def save(fig, name):
    fig.savefig(os.path.join(OUT, name)); plt.close(fig); print("ok", name)

# 1. ensaio cego: 4 métricas × 4 motores
r = rows("ensaio_cego.csv")
mets = [("acuracia", "Acurácia"), ("precisao", "Precisão"), ("sensibilidade", "Sensibilidade"), ("f1", "F1")]
fig, ax = plt.subplots(figsize=(9, 4.4))
w = 0.2
for i, row in enumerate(r):
    xs = [j + (i - 1.5) * w for j in range(4)]
    vals = [float(row[k]) * 100 for k, _ in mets]
    ax.bar(xs, vals, w * 0.9, color=C[i], label=row["motor"])
    if i in (1, 3):
        for x, v in zip(xs, vals):
            ax.text(x, v + 1, f"{v:.0f}", ha="center", fontsize=8, color=TXT)
ax.set_xticks(range(4), [m for _, m in mets]); ax.set_ylim(0, 110); ax.set_ylabel("%")
ax.set_title("Ensaio cego: 400 cenários retidos (sementes 100000–100399, congeladas em 06/12/2026)", fontsize=11, color=TXT, loc="left")
ax.legend(frameon=False, fontsize=9, ncol=2, loc="upper center", bbox_to_anchor=(0.5, -0.1))
ax.text(0, -0.32, "Dados sintéticos com parâmetros sorteados (não são quedas reais). Mesmos dados para todos os motores; decisão a cada 100 ms.",
        transform=ax.transAxes, fontsize=8, color=TXT2)
save(fig, "ensaio_cego_metricas.png")

# 2. por tipo de cenário
k = rows("ensaio_cego_por_tipo.csv")
nomes = {"QUEDA": "Queda", "QUEDA_LENTA": "Queda lenta", "QUEDA_COM_TREMOR": "Queda c/ tremor", "TROPECO": "Tropeço",
         "PULO": "Pulo", "SENTAR_FORTE": "Sentar com força", "DEITAR_RAPIDO": "Deitar rápido", "PICO_ISOLADO": "Pico isolado", "CAMINHADA": "Caminhada"}
ordem = list(nomes)
sel = [("SignatureRuleEngine (determinístico)", C[1], "RuleEngine (assinatura)"), ("Modelo + piso determinístico (app)", C[3], "Modelo + piso")]
fig, ax = plt.subplots(figsize=(8, 4.6))
for i, (eng, col, lab) in enumerate(sel):
    d = {x["tipo"]: x for x in k if x["motor"] == eng}
    ys = [j + (i - 0.5) * 0.38 for j in range(len(ordem))]
    vals = [100 * int(d[t]["alertas"]) / int(d[t]["n"]) for t in ordem]
    ax.barh(ys, vals, 0.34, color=col, label=lab)
ax.set_yticks(range(len(ordem)), [nomes[t] + (" ●" if d[t]["queda_real"] == "true" else "") for t in ordem])
ax.invert_yaxis(); ax.set_xlabel("cenários que geraram alerta (%)"); ax.set_xlim(0, 105)
ax.set_title("Onde cada motor acerta e erra (● = queda; o resto deveria ficar sem alerta)", fontsize=11, color=TXT, loc="left")
ax.legend(frameon=False, fontsize=9, loc="lower right")
save(fig, "ensaio_cego_por_tipo.png")

# 3. speedup medido
s = rows("speedup.csv")
th = sorted({int(x["threads"]) for x in s})
by = {t: [float(x["ms"]) for x in s if int(x["threads"]) == t] for t in th}
base = st.mean(by[1])
with open(os.path.join(D, "speedup_resumo.txt"), encoding="utf-8") as f:
    P = float(f.readline().split("P estimado =")[1])
fig, ax = plt.subplots(figsize=(7.5, 4.4))
ax.plot(th, th, "--", color="#bbbbbb", lw=1.5, label="ideal (linear)")
amd = [1 / ((1 - P) + P / t) for t in range(1, max(th) + 1)]
ax.plot(range(1, max(th) + 1), amd, color=C[1], lw=2, label=f"Amdahl ajustado, P = {P:.2f}")
for t in th:
    sp = [base / v for v in by[t]]
    ax.scatter([t] * len(sp), sp, s=18, color=C[0], alpha=0.45, zorder=3)
    ax.errorbar(t, st.mean(sp), yerr=st.stdev(sp), fmt="o", ms=7, color=C[0], capsize=4, lw=2, zorder=4)
ax.scatter([], [], color=C[0], label="medido: média ± desvio (5 repetições, pontos claros)")
ax.axvline(4, color="#999999", lw=1, ls=":")
ax.text(4.1, 0.6, "4 núcleos físicos", color=TXT2, fontsize=8)
ax.set_xlabel("threads"); ax.set_ylabel("speedup S(n)"); ax.set_xticks(th)
ax.set_title("Speedup medido: reprocessar o ensaio cego (200 cenários)", fontsize=11, color=TXT, loc="left")
ax.legend(frameon=False, fontsize=8.5, loc="upper left")
save(fig, "speedup_medido.png")

# 4. curva da malha térmica (histerese)
t = rows("termica_curva.csv")
fig, ax = plt.subplots(figsize=(7.5, 3.8))
for i, sent in enumerate(["subida", "descida"]):
    pts = [x for x in t if x["sentido"] == sent]
    ax.step([float(x["temp_c"]) for x in pts], [int(x["periodo_ms"]) for x in pts], where="post", color=C[i], lw=2,
            label="temperatura subindo" if sent == "subida" else "temperatura descendo")
ax.axvspan(42, 45, color="#f2a600", alpha=0.12)
ax.text(42.15, 22, "modelo pausado\n(só RuleEngine)", fontsize=8, color=TXT2)
ax.set_xlabel("temperatura da bateria (°C)"); ax.set_ylabel("período de T1 (ms)"); ax.set_ylim(15, 55)
ax.set_title("Malha térmica: temperatura → período de aquisição (com histerese)", fontsize=11, color=TXT, loc="left")
ax.legend(frameon=False, fontsize=9, loc="upper left")
save(fig, "termica_curva.png")

# 5. simulação 60 min — dois painéis (sem eixo duplo)
m = rows("termica_simulacao.csv")
ts = [int(x["t_s"]) / 60 for x in m]
fig, (a1, a2) = plt.subplots(2, 1, figsize=(8, 5.2), sharex=True, gridspec_kw={"height_ratios": [2.2, 1]})
a1.plot(ts, [float(x["temp_aberta"]) for x in m], color=C[1], lw=2, label="malha aberta (sempre 20 ms + modelo)")
a1.plot(ts, [float(x["temp_fechada"]) for x in m], color=C[0], lw=2, label="malha fechada (governador)")
a1.axvspan(10, 40, color="#e6e6e6", alpha=0.6); a1.text(10.5, 33.3, "aquecimento externo +6 °C", fontsize=8, color=TXT2)
for y in (39, 42):
    a1.axhline(y, color="#999999", lw=0.8, ls=":")
a1.set_ylabel("°C"); a1.legend(frameon=False, fontsize=8.5, loc="upper right")
a1.set_title("SIMULAÇÃO (planta térmica de 1ª ordem, τ = 120 s): o governador limita o aquecimento", fontsize=11, color=TXT, loc="left")
a2.step(ts, [int(x["periodo_ms"]) for x in m], where="post", color=C[2], lw=2)
a2.set_ylabel("T1 (ms)"); a2.set_xlabel("tempo (min)"); a2.set_ylim(10, 60)
save(fig, "termica_simulacao.png")

# 6. troca de motor em execução
tm = rows("troca_motor.csv")
fig, ax = plt.subplots(figsize=(10, 3.8))
ax.plot([float(r["t_s"]) for r in tm], [float(r["mag"]) for r in tm], color="#7a7a7a", lw=0.9, label="|a| (m/s²)")
dec = [r for r in tm if r["motor"]]
mod = [r for r in dec if r["motor"].startswith("Modelo")]
rul = [r for r in dec if "RuleEngine" in r["motor"]]
cut = float(rul[0]["t_s"]) if rul else None
ax.scatter([float(r["t_s"]) for r in mod], [-3] * len(mod), s=6, color=C[0], label="decisão pelo modelo")
ax.scatter([float(r["t_s"]) for r in rul], [-3] * len(rul), s=6, color=C[1], label="decisão pelo RuleEngine")
firsts = []
for r in dec:
    if r["ferramenta"] == "registrar_queda" and (not firsts or float(r["t_s"]) - firsts[-1] > 8):
        firsts.append(float(r["t_s"]))
for f in firsts:
    ax.axvline(f, color="#c0392b", lw=1, ls="--")
    ax.annotate("registrar_queda", (f + 0.3, 25), fontsize=8, color=TXT)
if cut:
    ax.axvline(cut, color=TXT, lw=1.6)
    ax.annotate("arquivo do modelo APAGADO", (cut + 0.3, 33), fontsize=8.5, color=TXT)
ax.set_ylim(-6, 50); ax.set_xlabel("tempo (s)"); ax.set_ylabel("m/s²")
ax.set_title("Degradação graciosa: o modelo some no meio do fluxo e a 2ª queda é detectada pelo RuleEngine", fontsize=11, color=TXT, loc="left")
ax.legend(frameon=False, fontsize=8.5, loc="upper center", bbox_to_anchor=(0.5, -0.18), ncol=3)
for x0, lab in [(5, "caminhada"), (15.5, "queda"), (26, "tropeço"), (37.5, "queda"), (48, "pico isolado")]:
    ax.text(x0, 47, lab, fontsize=8, color=TXT2, ha="center")
save(fig, "troca_motor_em_execucao.png")

fr = rows("frota_deriva.csv")
med = [int(x["deriva_medida_ms"]) for x in fr]; atr = [int(x["atraso_ms"]) for x in fr]
print(f"frota: deriva medida média {st.mean(med):.1f} ms (dp {st.pstdev(med):.1f}), injetada 3000; atraso médio {st.mean(atr):.1f} ms")
