"""Shows what D-Wave tabu returns when its time limit is over before it starts.

Largest size (1000 variables, seed 0), ten calls each with a random start (the
default) and an all-zero start. Costs above 0 are untouched random start states.

Usage: dwave_timeout.py <instance folder>
"""
import pathlib
import sys

from dwave.samplers import TabuSampler

from dwave_tabu import VERSION, load

bqm = load(pathlib.Path(sys.argv[1]), 1000, 0)
print(f"D-Wave Samplers {VERSION}, 1000 variables, costs of ten calls\n")
print("| limit | start | costs |\n|---|---|---|")
for limit in (0, 1):
    for name, options in (("random", {}), ("zero", {"initial_states": {v: 0 for v in bqm.variables}})):
        costs = [round(TabuSampler().sample(bqm, timeout=limit, num_reads=1, seed=s, **options).first.energy)
                 for s in range(10)]
        print(f"| {limit} ms | {name} | {', '.join(map(str, costs))} |")
