"""Builds the maximum-independent-set instances as int8 Q matrices.

Same graphs as MISProblem.from_random_uniform and get_qubo_matrix(1, 8) in
github.com/NeuroBench/system_benchmarks (QUBO/mis.py).
File format: n*n int8, row by row, symmetric, -1 on the diagonal, 4 per edge.

Usage: instances.py <target folder>
"""
import pathlib
import sys

import networkx as nx
import numpy as np

SIZES = [10, 25, 50, 100, 250, 500, 1000]
DENSITIES = [5, 15, 30]          # percent
SEEDS = range(10)                # 0-4 for measuring (as in the paper), 5-9 for tuning


def qubo(n, density, seed):
    graph = nx.gnm_random_graph(n, int(0.5 * density * n**2), seed=seed)
    adjacency = nx.to_numpy_array(graph, nodelist=range(n), dtype=np.int8)
    return (4 * adjacency - np.eye(n, dtype=np.int8)).astype(np.int8)


def main(target):
    target.mkdir(parents=True, exist_ok=True)
    for n in SIZES:
        for d in DENSITIES:
            for seed in SEEDS:
                qubo(n, d / 100, seed).tofile(target / f"{n}_{d}_{seed}.q8")


if __name__ == "__main__":
    main(pathlib.Path(sys.argv[1]))
