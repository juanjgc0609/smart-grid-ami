"""Genera las gráficas de A1 (ingesta: monolito frente a distribuida) desde los CSV versionados.

Uso desde proyecto/src: python scripts/graficar_a1.py
Requiere matplotlib: pip install matplotlib (o pip install --user matplotlib).
Opcional: si matplotlib está en otra carpeta, usar PYTHONPATH=<carpeta>.
No modifica los datos experimentales.

Salidas en docs/diagramas/a1/:
  a1_throughput.png  throughput aceptado por factor y arquitectura (3 repeticiones)
  a1_latencia.png    latencia de notificación p50 y p95 (filas de las 3 repeticiones juntas)
  a1_carga_f121.png  carga ofrecida frente a nominal y envíos atrasados con factor 121
"""
import csv
import math
import statistics
from pathlib import Path

import matplotlib.pyplot as plt
from matplotlib.ticker import FuncFormatter

ROOT = Path(__file__).resolve().parents[1]
RESULTADOS = ROOT / "resultados" / "experimentos"
SALIDA = ROOT.parent / "docs" / "diagramas" / "a1"
FACTORES = [1, 30, 121]
ARQ = [("monolito", "Monolito", "#62758a"), ("distribuida", "Distribuida", "#387ca4")]
# Carpeta de cada repetición. En factor 1 la repetición 3 de la distribuida es el reintento
# (la primera salió FALLIDA), igual que en la Sección 5.
CARPETAS = {
    1: {"monolito": ["a1-f1-20261117-p1", "a1-f1-20261117-p2", "a1-f1-20261117-p3"],
        "distribuida": ["a1-f1-20261117-p1", "a1-f1-20261117-p2", "a1-f1-20261119-p3-reintento"]},
    30: {a: [f"a1-f30-20261119-p{i}" for i in (1, 2, 3)] for a in ("monolito", "distribuida")},
    121: {a: [f"a1-f121-20261119-p{i}" for i in (1, 2, 3)] for a in ("monolito", "distribuida")},
}
PIE = "Escenario 1 · 10 min por corrida · 3 repeticiones"


def columna(arq, factor, campo):
    """Valor de `campo` en resumen.csv para las tres repeticiones (solo corridas ok)."""
    valores = []
    for carpeta in CARPETAS[factor][arq]:
        with (RESULTADOS / carpeta / "resumen.csv").open(encoding="utf-8", newline="") as f:
            filas = [r for r in csv.DictReader(f) if r["destino"] == arq]
        if len(filas) != 1 or filas[0]["estado"] != "ok":
            raise ValueError(f"Corrida no válida en {carpeta}/{arq}")
        valores.append(float(filas[0][campo]))
    return valores


def nominal(factor):
    """carga_nominal_dps de resumen.csv (media de las 3 repeticiones del monolito)."""
    return statistics.mean(columna("monolito", factor, "carga_nominal_dps"))


def latencias_sonda(arq, factor):
    """Una lista de latenciaMs por repetición (sonda/latencias_*.csv)."""
    por_rep = []
    for carpeta in CARPETAS[factor][arq]:
        archivos = list((RESULTADOS / carpeta / arq / "r1" / "sonda").glob("latencias_*.csv"))
        if len(archivos) != 1:
            raise ValueError(f"Se esperaba un latencias_*.csv en {carpeta}/{arq}")
        with archivos[0].open(encoding="utf-8", newline="") as f:
            por_rep.append([int(r["latenciaMs"]) for r in csv.DictReader(f)])
    return por_rep


def percentil(valores, p):
    """Percentil de rango más cercano, igual que RegistroLatencias.percentil del cliente."""
    v = sorted(valores)
    return v[math.ceil(p / 100 * len(v)) - 1]


def miles(x, decimales=0):
    """Formato del informe: punto para miles y coma decimal (1.878,5)."""
    t = f"{x:,.{decimales}f}"
    return t.replace(",", "_").replace(".", ",").replace("_", ".")


def formato_eje(ax):
    """Marcas del eje Y con el mismo formato numérico."""
    ax.yaxis.set_major_formatter(FuncFormatter(lambda v, _: miles(v)))
    ax.yaxis.set_minor_formatter(FuncFormatter(lambda v, _: ""))


def barras_agrupadas(ax, altura, puntos, formato):
    """altura[arq][factor] = alto de la barra; puntos[arq][factor] = 3 repeticiones."""
    ancho = .36
    for k, (arq, nombre, color) in enumerate(ARQ):
        for i, factor in enumerate(FACTORES):
            x = i + (k - .5) * ancho
            v = puntos[arq][factor]
            h = altura[arq][factor]
            ax.bar(x, h, ancho * .92, color=color, label=nombre if i == 0 else None)
            ax.scatter([x - .07, x, x + .07], v, color="#141414", s=14, zorder=3,
                       label="Repeticiones" if (i == 0 and k == 0) else None)
            ax.annotate(formato(h), (x, max(max(v), h)), xytext=(0, 6), textcoords="offset points",
                        ha="center", fontsize=8)
    ax.set_xticks(range(3))
    ax.set_xticklabels([f"Factor {f}" for f in FACTORES])


def guardar(fig, nombre):
    fig.savefig(SALIDA / nombre, dpi=200, facecolor="white", transparent=False)  # fondo blanco opaco
    plt.close(fig)


def main():
    SALIDA.mkdir(parents=True, exist_ok=True)
    plt.rcParams.update({"font.size": 10, "axes.spines.top": False, "axes.spines.right": False,
                         "figure.facecolor": "white", "axes.facecolor": "white"})

    # 1) Throughput aceptado (throughput_medio_dps del simulador); barra = media de las 3 repeticiones
    thr = {a: {f: columna(a, f, "throughput_medio_dps") for f in FACTORES} for a, _, _ in ARQ}
    media = {a: {f: statistics.mean(thr[a][f]) for f in FACTORES} for a in thr}
    fig, ax = plt.subplots(figsize=(8, 5), constrained_layout=True)
    barras_agrupadas(ax, media, thr, lambda h: miles(h, 1))
    for i, f in enumerate(FACTORES):
        ax.hlines(nominal(f), i - .45, i + .45, colors="#bd5937", linestyles="--", linewidth=1,
                  label="Carga nominal (carga_nominal_dps)" if i == 0 else None)
    ax.set(yscale="log", ylim=(10, 12000), ylabel="Lecturas aceptadas por segundo\n(escala logarítmica; las barras parten de 10)",
           title="A1 · Throughput aceptado por factor y arquitectura", xlabel=PIE)
    ax.legend(loc="upper left", fontsize=8)
    formato_eje(ax)
    guardar(fig, "a1_throughput.png")

    # 2) Latencia de notificación: barra = percentil sobre las filas de las 3 repeticiones juntas
    #    (como la Sección 5); puntos = percentil de cada repetición
    fig, ejes = plt.subplots(1, 2, figsize=(10, 5), constrained_layout=True)
    fig.suptitle("A1 · Latencia de notificación (emisión a recepción en el cliente)")
    for ax, p in zip(ejes, (50, 95)):
        filas = {a: {f: latencias_sonda(a, f) for f in FACTORES} for a, _, _ in ARQ}
        altura = {a: {f: percentil([x for r in filas[a][f] for x in r], p) for f in FACTORES} for a in filas}
        puntos = {a: {f: [percentil(r, p) for r in filas[a][f]] for f in FACTORES} for a in filas}
        barras_agrupadas(ax, altura, puntos, lambda h: miles(h))
        ax.set(title=f"Percentil {p}", ylabel="Latencia (ms)", xlabel=PIE if p == 50 else "")
        ax.set_ylim(0, ax.get_ylim()[1] * 1.1)
        formato_eje(ax)
        ax.legend(loc="upper left", fontsize=8)
    guardar(fig, "a1_latencia.png")

    # 3) Factor 121: carga ofrecida frente a nominal y envíos atrasados
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(10, 5), constrained_layout=True)
    fig.suptitle("A1 · Factor 121: el monolito no sostiene la carga nominal")
    for ax, campo in ((ax1, "carga_ofrecida_dps"), (ax2, "ticks_atrasados")):
        for k, (a, _, color) in enumerate(ARQ):
            v = columna(a, 121, campo)
            m = statistics.mean(v)
            ax.bar(k, m, .6, color=color)
            ax.scatter([k - .08, k, k + .08], v, color="#141414", s=14, zorder=3)
            ax.annotate(miles(m), (k, max(v)), xytext=(0, 6), textcoords="offset points", ha="center")
        ax.set_xticks([0, 1])
        ax.set_xticklabels(["Monolito", "Distribuida"])
    ax1.axhline(nominal(121), color="#bd5937", linestyle="--",
                label=f"Carga nominal: {miles(nominal(121), 1)} lecturas/s")
    ax1.set(ylabel="Lecturas por segundo", title="Carga ofrecida por el simulador", ylim=(0, 3600), xlabel=PIE)
    ax1.legend(loc="upper left", fontsize=8)
    formato_eje(ax1)
    formato_eje(ax2)
    ax2.set(ylabel="Envíos atrasados (ticks)", title="Envíos atrasados del simulador")
    guardar(fig, "a1_carga_f121.png")


if __name__ == "__main__":
    main()
