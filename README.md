# Loihi 2 on QUBO: does the short-time advantage hold against a tuned CPU solver?

[Pierro et al. 2024](https://arxiv.org/abs/2408.03076) solve optimisation problems (QUBO, here: maximum independent set on random graphs) on Intel's neuromorphic chip Loihi 2. At time limits of 10 ms or less they report feasible solutions for problems up to 4 times larger than the better of two CPU solvers, at up to 37 times lower power. The figures also appear in the [NeuroBench article](https://www.nature.com/articles/s41467-025-56739-4) (Nature Communications, 2025).

We re-measured the CPU side with a simple tabu search, about 250 lines of C, on one core. **In the paper, Loihi 2 leads on solution quality in three of the six cases below, all of them cases where the CPU baseline found nothing. Against this solver it leads in none of the six, on these instances.** By our calculation Loihi 2 keeps an energy advantage in most of the 1 ms cases; its size depends on assumptions listed below. We did not measure energy.

## Result

Mean gap to the best known solution, 15 % edge density, lower is better:

| limit | variables | Loihi 2 (published) | D-Wave tabu (published) | own tabu, random start | own tabu, start at x = 0 |
|---|---|---|---|---|---|
| 1 ms | 250 | 26.1 % | 15.6 % | 3.7 to 4.0 % | 4.1 % |
| 1 ms | 500 | 24.4 % | 100 % | 7.4 to 7.8 % | 7.7 % |
| 1 ms | 1000 | 24.8 % | 100 % | 11.4 to 11.7 % | 12.1 % |
| 10 ms | 250 | 18.8 % | 12.0 % | 1.0 to 1.2 % | 1.0 % |
| 10 ms | 500 | 19.3 % | 13.3 % | 3.4 to 4.2 % | 4.0 % |
| 10 ms | 1000 | 19.5 % | 100 % | 8.0 to 8.2 % | 8.3 % |

100 % means no solution better than the empty one.

Our CPU is newer than the one in the paper, so the more useful number is how much slower it could be before Loihi 2 draws level:

| limit | variables | random start | x = 0 |
|---|---|---|---|
| 1 ms | 250 / 500 / 1000 | 72 / 25 / 9 times | 170 / 67 / 35 times |
| 10 ms | 250 / 500 / 1000 | 528 / 225 / 78 times | 904 / 333 / 140 times |

**Random start is the closer match to the paper**, which used five initial points per instance. x = 0 is a natural default that needs no knowledge of the problem, but it suits this one: it violates no constraint.

**These factors hold for an idle machine only.** We repeated the timed steps from a fresh clone while other programs kept the same machine busy (load average 10 to 12 at the start, 20 logical cores). The own solver was still ahead of Loihi 2 in all six cases, but at 1 ms and 1000 variables the 9 dropped to 2.4 and the 35 to 20. All tables of that run: [results/tables_busy_machine.md](results/tables_busy_machine.md).

Random start: five repeats of 100 runs per size, given as a range above and as the lowest value here. On the idle machine no run of either kind was still without a solution after a third of a millisecond; on the busy one, 34 of 500 random starts were at 1000 variables and 4 of 500 at 500 variables.

**Energy, calculated.** The paper compares average power at equal run time (37 times lower on average). We ask a different question: how much energy until the CPU reaches the quality Loihi 2 has at its limit? With the paper's power figures and an assumed threefold slowdown for the older CPU, the CPU needs this multiple of Loihi 2's energy (below 1 the CPU needs less):

| limit | variables | random start | x = 0 |
|---|---|---|---|
| 1 ms | 250 / 500 / 1000 | 1.7 / 4.5 / 11.8 | 0.7 / 1.7 / 2.9 |
| 10 ms | 250 / 500 / 1000 | 0.2 / 0.5 / 1.3 | 0.1 / 0.3 / 0.7 |

Loihi 2 is charged for the whole limit, because the paper does not say when it reached its final quality. If it got there earlier, the comparison is less favourable to the CPU. For random start the table shows the highest of the five repeats. On the busy machine the values are higher, up to 5.1 for x = 0 and 43 for random start. On an efficiency core of the same CPU, with the same threefold factor, the values go up to 4.3 (x = 0) and 19.6 (random start). All values scale with the assumed factor, which may be too small (see below).

All tables, including values per instance: [results/tables.md](results/tables.md).

## Two of our own criteria were not met

Before the first run we wrote down what would count (not independently timestamped).

**Energy.** At 1 ms the CPU was to need less energy than Loihi 2 at all three sizes. By our calculation it needs less only at 250 variables from x = 0, and on the busy machine not even there. In the other five 1 ms cases Loihi 2 keeps an energy advantage.

**Validity check.** The tabu solver used in the paper, from D-Wave Samplers 1.1.0, had to fail here as it does in the paper, where it finds nothing useful at 1 ms for 500 and 1000 variables. **It did not fail here**; its gaps were 19.5 and 27.3 %. By our own rule the two set-ups are therefore not shown to be comparable.

Two later observations speak for comparability:

- **At 250 variables**, where the paper's reference is the proven optimum, our D-Wave gaps are 13.8 / 11.7 / 6.2 / 3.9 % at 1 / 10 / 100 / 1000 ms. The paper has 15.6 / 12.0 / 6.7 / 3.7 %.
- **At 500 and 1000 variables** the paper takes its reference from 600 s of D-Wave tabu. We repeated that. Measured against it, our D-Wave gaps from 100 ms on are within 2.2 percentage points of the published ones. Below that a mismatch remains: at 10 ms with 1000 variables the paper has 100 %, we have 12 %.

These 600 s references are 5 % (500 variables) and 9 % (1000 variables) weaker than our best known solutions. The authors suspect part of this: they "hypothesize that the smaller instances, with 500 variables, have a stronger BKS compared to the larger ones with 1000 variables". If their references are like ours, Loihi 2's gaps at 1 ms would be about 28 and 32 % on our scale instead of 24 and 25 %.

**A possible reason for the failures in the paper:** D-Wave's tabu starts its clock before it computes the initial move values and checks it only between iterations. If the limit is over by then, it returns the start state unchanged, and a random start state has a large positive cost, which the paper's metric counts as a 100 % gap. This can be shown by setting the limit to 0 ([results/dwave_timeout.md](results/dwave_timeout.md)), and in the same test it also happened in 4 of 10 calls at 1 ms with 1000 variables. That depends on timing: it did not happen in the 25 calls of the main series, nor in a repeat of the test. We cannot tell whether it is what happened on the authors' machine. If it did, computing the initial values must have taken more than 10 ms there with 1000 variables, against roughly 1.5 to 3 ms here (separate short tests, not in `data/`). That suggests their machine was more than three times slower at this step. If the same held for our solver, the energy values above would rise accordingly and the 9-fold margin for random start would shrink or vanish.

## What this does not show

- **We did not run Loihi 2.** Its values are read from the vector graphics in the paper ([results/paper.csv](results/paper.csv)).
- **No energy was measured.** Power figures are the paper's, the factor 3 is a guess.
- **One problem type, one density.** Quality is published for 15 % density only. The authors note that many other QUBO problems are harder than maximum independent set.
- **The solver is tuned for this graph family.** It sees only the matrix Q, but its two parameters were chosen on other random graphs of the same sizes and densities. On other QUBO problems they may be poor choices.
- **Different CPU:** Core i5-14600 here, Core i9-7920X in the paper.
- **Best known solutions are not proven optimal.** Three long runs agree for 94 of 105 instances. They come from the same solver.
- **The paper does not oversell long runs.** It calls its results preliminary and reports that tabu search is best from 10 s on. Its CPU baseline was a public library, named with its version.

We found no published re-measurement of this comparison.

## NeuroBench target values

NeuroBench publishes target costs for its tuning instances. From 50 nodes on they are the best solutions of a heuristic, not proven optima. At 5 % density, 14 of the 15 targets we checked (250, 500 and 1000 nodes) can be improved, by up to 11 nodes: [results/neurobench_targets.md](results/neurobench_targets.md). `./run.sh check` verifies this with NeuroBench's own generator.

That these targets can be beaten was known before: see [issue 8](https://github.com/NeuroBench/system_benchmarks/issues/8), [pull request 9](https://github.com/NeuroBench/system_benchmarks/pull/9) with Gurobi solutions for 250 nodes, which match ours exactly, and [NeuroSA](https://www.nature.com/articles/s41467-025-58231-5) (2025), which reports beating them on this suite. We reported the explicit solutions in [issue 14](https://github.com/NeuroBench/system_benchmarks/issues/14).

## Reproduce

Needs Linux on x86-64 with AVX2, gcc, [uv](https://docs.astral.sh/uv/), pdftocairo (poppler), curl, and for the report Java with the Clojure CLI. Set the core numbers at the top of `run.sh` for your CPU and leave the machine idle during timed steps. They wait up to 15 minutes for the load to drop and then stop with an error; `FORCE=1` skips that.

```
./run.sh all        # everything, about 46 minutes plus waiting for the load to drop
./run.sh report     # only rebuild the tables from the data in this repository
```

| step | what it does | time here |
|---|---|---|
| `fetch venv build paper check` | downloads, environments, solver, instances, published values, target check | under 20 s together |
| `tune` | solver parameters, graph seeds 5 to 9 only | 2.6 min |
| `bks` | best known solutions, three runs of 40 s per large instance | 5.5 min |
| `reference` | D-Wave tabu for 600 s per instance, as in the paper | 10 min |
| `dwave`, `timeout` | D-Wave tabu with short limits, versions 1.1.0 and 1.9.0 | 7 min |
| `zero` | own solver from x = 0, plus a greedy heuristic | 14 min |
| `random` | own solver from random starts, five repeats | 7 min |
| `report` | writes `results/tables.md` | a few seconds |

Measured on an Intel Core i5-14600 (6 performance and 8 efficiency cores) with 62 GB RAM, Linux 7.3.9, gcc 16.2.1, OpenJDK 27, frequency governor `powersave`. Timed runs use one pinned thread. For our own solver, caches are flushed before each run (not for D-Wave's), and the clock starts with the matrix in memory, as in the [benchmark rules](https://github.com/NeuroBench/system_benchmarks/blob/main/QUBO.md).

## Related work

- [Henke et al.](https://arxiv.org/abs/2405.20525): Loihi 2 and a quantum annealer on sparse coding QUBOs
- [Singh et al. 2026](https://arxiv.org/abs/2612.13573): QUBO solvers on conventional, neuromorphic and quantum hardware, maximum cut
- [Núñez and Fiorelli](https://iopscience.iop.org/article/10.1088/2634-4386/ae9006): a digital neuromorphic Ising solver with tabu-inspired dynamics

## License

MIT, see [LICENSE](LICENSE). The instance generator re-implements the one in [NeuroBench](https://github.com/NeuroBench/system_benchmarks); the original is downloaded, not included.

---
This text is generated by claude code on behalf of Benjamin Schwerdtner.
