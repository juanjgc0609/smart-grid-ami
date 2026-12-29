"""Gráficas del balance energético anual (R7) a partir de la corrida versionada del año completo.

Fuente: resultados/experimentos/a2d-20261121-control-p1/analitica-distribuida-t4/r1/ (distribuida, 4 trabajadores,
año completo del dataset real, 0 filas sin cuadrar; la misma que sirve de control en A2d).
Uso desde proyecto/src: python scripts/graficar_balance.py
Requiere matplotlib. No modifica los datos experimentales.
"""
import csv
from collections import defaultdict
from pathlib import Path

import matplotlib.pyplot as plt

ROOT = Path(__file__).resolve().parents[1]
CORRIDA = ROOT / "resultados" / "experimentos" / "a2d-20261121-control-p1" / "analitica-distribuida-t4" / "r1"
SALIDA = ROOT.parent / "docs" / "diagramas" / "a2"
MESES = ["Ene", "Feb", "Mar", "Abr", "May", "Jun", "Jul", "Ago", "Sep", "Oct", "Nov", "Dic"]
UMBRAL_PCT = 10.0      # Ami.UmbralAltoRiesgoPct de analitica-maestro.cfg y monolito.cfg
COLORES = ["#387ca4", "#bd5937", "#5a8f3c", "#8a5aa8", "#c49a2c"]


def leer(nombre):
    with (CORRIDA / nombre).open(encoding="utf-8", newline="") as archivo:
        return list(csv.DictReader(archivo))


def main():
    SALIDA.mkdir(parents=True, exist_ok=True)
    plt.rcParams.update({"font.size": 10, "axes.spines.top": False, "axes.spines.right": False})
    circuitos = leer("balances_bd_balance_circuito.csv")
    transformadores = leer("balances_bd_balance_transformador.csv")
    if len(circuitos) != 48 or len(transformadores) != 960:
        raise ValueError(f"Se esperaban 48 y 960 filas: {len(circuitos)} y {len(transformadores)}")

    # 1. % de pérdidas por mes: total del sector y por circuito
    total = defaultdict(lambda: [0.0, 0.0])
    por_circuito = defaultdict(dict)
    for fila in circuitos:
        mes = int(fila["mes"])
        total[mes][0] += float(fila["energia_inyectada_kwh"])
        total[mes][1] += float(fila["perdidas_kwh"])
        por_circuito[fila["circuit_id"]][mes] = float(fila["porcentaje_perdidas"])
    meses = range(1, 13)
    fig, ax = plt.subplots(figsize=(9, 5), constrained_layout=True)
    for i, (circuito, valores) in enumerate(sorted(por_circuito.items())):
        ax.plot(meses, [valores[m] for m in meses], marker="o", ms=4, color=COLORES[i], label=circuito)
    ax.plot(meses, [total[m][1] / total[m][0] * 100 for m in meses], color="#141414", lw=2.4, label="Sector (4 circuitos)")
    ax.set(xticks=list(meses), xticklabels=MESES, ylabel="Pérdidas (% de la energía inyectada)",
           title="Pérdidas mensuales por circuito")
    ax.set_ylim(0, 6)
    ax.legend(loc="lower right", fontsize=8, ncol=2)
    ax.set_xlabel("205m05 · 21 nov 2026 · distribuida, 4 trabajadores · corrida distribuida-1795271991300-1", fontsize=8, labelpad=10)
    fig.savefig(SALIDA / "balance_anual_circuitos.png", dpi=200)
    plt.close(fig)

    # 2. Transformadores que superan el umbral: % de pérdidas por mes frente al umbral de alto riesgo
    serie = defaultdict(dict)
    for fila in transformadores:
        serie[fila["transformer_id"]][int(fila["mes"])] = (float(fila["porcentaje_perdidas"]), fila["circuit_id"])
    criticos = sorted(t for t, v in serie.items() if any(p >= UMBRAL_PCT for p, _ in v.values()))
    resto = [p for t, v in serie.items() if t not in criticos for p, _ in v.values()]
    fig, ax = plt.subplots(figsize=(9, 5), constrained_layout=True)
    ax.fill_between(meses, min(resto), max(resto), color="#d9d9d9",
                    label=f"Los otros {len(serie) - len(criticos)} transformadores ({min(resto):.2f}–{max(resto):.2f} %)")
    for i, t in enumerate(criticos):
        ax.plot(meses, [serie[t][m][0] for m in meses], marker="o", ms=4, color=COLORES[i],
                label=f"{t} ({serie[t][1][1]})")
    ax.axhline(UMBRAL_PCT, color="#bd5937", linestyle="--", lw=1.2, label=f"Umbral de alto riesgo ({UMBRAL_PCT:.0f} %)")
    ax.set(xticks=list(meses), xticklabels=MESES, ylabel="Pérdidas (% de la energía inyectada)",
           title="Transformadores con pérdidas no técnicas")
    ax.set_ylim(0, 36)
    ax.legend(loc="upper center", fontsize=8, ncol=3)
    ax.set_xlabel("Alto riesgo: ≥ 10 % en el mes · crítico: alto riesgo 3 meses seguidos (DetectorCriticos)", fontsize=8, labelpad=10)
    fig.savefig(SALIDA / "balance_anual_transformadores.png", dpi=200)
    plt.close(fig)


if __name__ == "__main__":
    main()
