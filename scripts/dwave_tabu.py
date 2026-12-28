"""Runs the tabu sampler from D-Wave Samplers on the 15 % density instances.

Prints "version n density seed limit_ms repetition cost wall_ms".
wall_ms is the whole call, including problem set-up in Python and C++, which
the sampler's own time limit does not cover.

Usage: dwave_tabu.py <instance folder> limits
       dwave_tabu.py <instance folder> single <n> <seed> <limit_ms>
"""
import pathlib
import sys
import time
from importlib.metadata import version

import dimod
import numpy as np
from dwave.samplers import TabuSampler

SIZES = [10, 25, 50, 100, 250, 500, 1000]
LIMITS_MS = [1, 10, 100, 1000]
VERSION = version("dwave-samplers")


def load(folder, n, seed):
    q = np.fromfile(folder / f"{n}_15_{seed}.q8", dtype=np.int8).reshape(n, n)
    return dimod.BinaryQuadraticModel.from_qubo(
        {(int(i), int(j)): float(q[i, j]) for i, j in zip(*np.nonzero(q))})


def run(bqm, n, seed, limit, repetition):
    start = time.perf_counter()
    result = TabuSampler().sample(bqm, timeout=limit, num_reads=1, seed=repetition)
    wall = 1000 * (time.perf_counter() - start)
    print(VERSION, n, 15, seed, limit, repetition, round(result.first.energy), f"{wall:.2f}", flush=True)


def main(folder, mode, *rest):
    if mode == "single":
        n, seed, limit = map(int, rest)
        run(load(folder, n, seed), n, seed, limit, 0)
        return
    for n in SIZES:
        for seed in range(5):
            bqm = load(folder, n, seed)
            for limit in LIMITS_MS:
                for repetition in range(5):
                    run(bqm, n, seed, limit, repetition)


if __name__ == "__main__":
    main(pathlib.Path(sys.argv[1]), *sys.argv[2:])
