"""Genera gráficas de A2 a partir de los CSV versionados de la sesión 15.

Uso desde proyecto/src: python scripts/graficar_a2.py
Requiere matplotlib. No modifica los datos experimentales.
"""
import csv
import statistics
from pathlib import Path

import matplotlib.pyplot as plt

ROOT = Path(__file__).resolve().parents[1]
RESULTADOS = ROOT / "resultados" / "experimentos"
SALIDA = ROOT.parent / "docs" / "diagramas" / "a2"
CONFIGS = [("Monolito", "monolito", 1), ("Distribuida\n1 trabajador", "distribuida", 1),
           ("Distribuida\n2 trabajadores", "distribuida", 2), ("Distribuida\n4 trabajadores", "distribuida", 4)]


def tiempos(serie, destino, trabajadores):
    valores = []
    for repeticion in range(1, 4):
        ruta = RESULTADOS / serie / f"analitica-{destino}-t{trabajadores}" / f"r{repeticion}" / "analitica" / "lanzador_analitica.csv"
        with ruta.open(encoding="utf-8", newline="") as archivo:
            filas = list(csv.DictReader(archivo))
        if len(filas) != 1:
            raise ValueError(f"Se esperaba una fila en {ruta}: {len(filas)}")
        valores.append(int(filas[0]["paredMs"]) / 1000)
    return valores


def main():
    SALIDA.mkdir(parents=True, exist_ok=True)
    plt.rcParams.update({"font.size": 10, "axes.spines.top": False, "axes.spines.right": False})
    for serie, titulo in [("s15-5a", "Año completo · caché fría (5a)"),
                          ("s15-5b", "Meses 1–3 · caché caliente (5b)")]:
        datos = [tiempos(serie, destino, n) for _, destino, n in CONFIGS]
        medias = [statistics.mean(v) for v in datos]
        fig, ax = plt.subplots(figsize=(8, 5), constrained_layout=True)
        ax.bar(range(4), medias, color=["#62758a", "#387ca4", "#387ca4", "#387ca4"], width=.65, label="Media (n=3)")
        for x, valores in enumerate(datos):
            ax.scatter([x-.12, x, x+.12], valores, color="#141414", s=22, zorder=3, label="Repeticiones" if x == 0 else None)
            ax.annotate(f"{medias[x]:.2f} s", (x, max(valores)), xytext=(0, 8), textcoords="offset points", ha="center")
        if serie == "s15-5a":
            ax.axhline(359.705, color="#bd5937", linestyle="--", label="Lectura directa del CSV: 359,705 s (n=1)")
        ax.set(xticks=range(4), xticklabels=[c[0] for c in CONFIGS], ylabel="Tiempo transcurrido (s)", title=titulo)
        ax.set_ylim(0, max(max(v) for v in datos) * 1.48)
        ax.legend(loc="upper right", fontsize=8)
        ax.set_xlabel("205m05 · 16 nov 2026 · JDBC · código c2c68ba", fontsize=8, labelpad=12)
        fig.savefig(SALIDA / f"{serie}_tiempos.png", dpi=200)
        plt.close(fig)


if __name__ == "__main__":
    main()
