#!/usr/bin/env bash
# All steps of the re-measurement. Usage: ./run.sh <step>...
#
#   fetch      paper PDF and NeuroBench generator (fixed commit)
#   venv       two Python environments (needs uv)
#   build      solver and instances
#   paper      read the published values from the figures -> results/paper.csv
#   check      14 solutions against the NeuroBench targets
#   tune       tabu parameters, seeds 5-9 only
#   bks        best known solutions, three long runs per instance
#   reference  D-Wave tabu 1.1.0 for 600 s per instance, as in the paper
#   dwave      D-Wave tabu with the paper's time limits, both versions
#   timeout    what D-Wave tabu 1.1.0 returns when the limit is too short
#   zero       own solver from x = 0, plus greedy
#   random     own solver from random starts, five repeats
#   report     tables -> results/tables.md
#   all        everything above in this order
#
# Timed steps (tune, dwave, timeout, zero, random) need an otherwise idle machine.
# Cores are logical CPU numbers, set them for your machine:
#   FAST_CORE   timed runs; on hybrid CPUs a performance core
#   SLOW_CORE   the same runs on an efficiency core; empty to skip
#   TUNE_CORES  parallel tuning runs; one logical CPU per fast core
#   LONG_CORES  parallel long runs without timing (bks, reference)
set -euo pipefail
cd "$(dirname "$0")"
W=work
FAST_CORE=${FAST_CORE-2}
SLOW_CORE=${SLOW_CORE-14}
TUNE_CORES=${TUNE_CORES-"0 2 4 6 8 10"}
LONG_CORES=${LONG_CORES-"$(seq -s ' ' 0 $(($(nproc) > 2 ? $(nproc) - 3 : 0)))"}
SIZES="10 25 50 100 250 500 1000"
DENSITIES="5 15 30"
TENURE=2
STALL=1000000
RANDOM_REPEATS="5 15 25 35 45"
NEUROBENCH=f9c0b4f495558f6dae0de304286d0a81de89020c
export W TENURE STALL
mkdir -p $W data results

# Background load changes the results a lot, see README. Waits up to 15 minutes.
check_idle() {
  [ "${FORCE:-}" = 1 ] && return
  local try
  for try in $(seq 90); do
    awk '{ exit $1 > 1.5 }' /proc/loadavg && return
    [ "$try" = 1 ] && echo "Waiting for an idle machine (load $(cut -d' ' -f1 /proc/loadavg))" >&2
    sleep 10
  done
  echo "Still busy, giving up (FORCE=1 to run anyway)" >&2
  return 1
}

check_cores() {
  local c
  for c in "$@"; do
    taskset -c "$c" true 2>/dev/null || { echo "CPU $c does not exist or is not allowed, see the settings in run.sh" >&2; exit 1; }
  done
}

# trace <core> <algo> <n> <density> <seed> <seconds> <repetitions> <start seed> <tenure> <stall>
trace() {
  taskset -c "$1" $W/solver "$2" "$W/instances/$3_$4_$5.q8" "$3" "$6" "$7" "$8" "$9" "${10}" \
    | awk -v p="$2 $3 $4 $5" '{print p, $0}'
}
export -f trace

# parallel "<cores>" <job file> <output>: one job per line, a shell command that
# uses $CORE. One job per core at a time. Output in job order. Any failure stops.
parallel() {
  local tmp n
  check_cores $1
  tmp=$(mktemp -d -p $W)
  n=$(wc -l < "$2")
  seq 1 "$n" | CORES="$1" JOBS="$2" TMP="$tmp" \
    xargs -P "$(wc -w <<< "$1")" --process-slot-var=SLOT -I{} bash -c '
      set -euo pipefail
      cores=($CORES); CORE=${cores[$SLOT]}
      job=$(sed -n "{}p" "$JOBS")
      eval "$job" > "$TMP/{}"'
  for ((i = 1; i <= n; i++)); do cat "$tmp/$i"; done | gzip -9n > "$3"
  rm -r "$tmp"
}

fetch() {
  mkdir -p $W/neurobench
  local base=https://raw.githubusercontent.com/NeuroBench/system_benchmarks/$NEUROBENCH/QUBO f
  for f in mis.py default_config.csv; do curl -fsSL -o "$W/neurobench/$f" "$base/$f"; done
  curl -fsSL -o $W/paper.pdf https://arxiv.org/pdf/2408.03076v1
}

venv() {
  uv venv -q --clear --python 3.12 $W/venv
  uv pip install -q --python $W/venv/bin/python -r requirements.txt
  uv venv -q --clear --python 3.10 $W/venv-dwave-1.1.0
  uv pip install -q --python $W/venv-dwave-1.1.0/bin/python -r requirements-dwave-1.1.0.txt
}

build() {
  gcc -O3 -march=native -Wall -Wextra -o $W/solver solver.c
  $W/venv/bin/python scripts/instances.py $W/instances
}

paper() {
  pdftocairo -svg -f 9 -l 9 $W/paper.pdf $W/figure2.svg
  pdftocairo -svg -f 10 -l 10 $W/paper.pdf $W/figure3.svg
  $W/venv/bin/python scripts/paper_figures.py $W/figure2.svg $W/figure3.svg > results/paper.csv
}

check() { $W/venv/bin/python scripts/check_solutions.py $W/neurobench | tee results/neurobench_targets.md; }

tune() {
  check_idle
  local t s n d i
  for t in 2 4 6 8 10 20 30; do for s in 10000 100000 1000000; do
    for n in 250 500 1000; do for d in $DENSITIES; do for i in 5 6 7 8 9; do
      echo "trace \$CORE zero $n $d $i 0.3 3 1 $t $s | sed 's/^/$t $s /'"
    done; done; done
  done; done > $W/jobs-tune
  parallel "$TUNE_CORES" $W/jobs-tune data/tune.txt.gz
}

bks() {
  local n d i r sec
  for n in $SIZES; do for d in $DENSITIES; do for i in 0 1 2 3 4; do for r in 71 72 73; do
    if [ "$n" -ge 250 ]; then sec=40; else sec=1; fi
    echo "trace \$CORE zero $n $d $i $sec 1 $r \$TENURE \$STALL | tail -n 1 | sed 's/^/$r /'"
  done; done; done; done > $W/jobs-bks
  parallel "$LONG_CORES" $W/jobs-bks data/bks.txt.gz
}

reference() {
  local n i
  for n in 500 1000; do for i in 0 1 2 3 4; do
    echo "taskset -c \$CORE \$W/venv-dwave-1.1.0/bin/python -W ignore scripts/dwave_tabu.py \$W/instances single $n $i 600000"
  done; done > $W/jobs-reference
  parallel "$LONG_CORES" $W/jobs-reference data/reference600.txt.gz
}

dwave() {
  check_idle
  check_cores "$FAST_CORE"
  local env
  for env in venv-dwave-1.1.0 venv; do
    taskset -c "$FAST_CORE" $W/$env/bin/python -W ignore scripts/dwave_tabu.py $W/instances limits
  done | gzip -9n > data/dwave.txt.gz
}

timeout() {
  check_idle
  check_cores "$FAST_CORE"
  taskset -c "$FAST_CORE" $W/venv-dwave-1.1.0/bin/python -W ignore scripts/dwave_timeout.py $W/instances > results/dwave_timeout.md
}

# series <core> <algo> <densities> <seconds> <repetitions> <start seed>
series() {
  local n d i
  for n in $SIZES; do for d in $3; do for i in 0 1 2 3 4; do
    trace "$1" "$2" "$n" "$d" "$i" "$4" "$5" "$6" $TENURE $STALL
  done; done; done
}

zero() {
  check_idle
  check_cores "$FAST_CORE" $SLOW_CORE
  series "$FAST_CORE" zero "$DENSITIES" 0.1 20 5 | gzip -9n > data/zero-fast.txt.gz
  series "$FAST_CORE" greedy "$DENSITIES" 0.1 20 5 | gzip -9n > data/greedy-fast.txt.gz
  series "$FAST_CORE" zero 15 1 5 9 | gzip -9n > data/zero-long.txt.gz
  if [ -n "$SLOW_CORE" ]; then
    series "$SLOW_CORE" zero "$DENSITIES" 0.1 20 5 | gzip -9n > data/zero-slow.txt.gz
  else
    rm -f data/zero-slow.txt.gz   # otherwise the report would mix in our values
  fi
}

random() {
  check_idle
  check_cores "$FAST_CORE" $SLOW_CORE
  local r
  for r in $RANDOM_REPEATS; do
    series "$FAST_CORE" random 15 0.1 20 "$r" | sed "s/^/$r /"
  done | gzip -9n > data/random-fast.txt.gz
  if [ -n "$SLOW_CORE" ]; then
    series "$SLOW_CORE" random 15 0.1 20 5 | gzip -9n > data/random-slow.txt.gz
  else
    rm -f data/random-slow.txt.gz
  fi
}

report() { clojure -J-Xmx2g -M -m recheck.report > results/tables.md; }

[ $# -gt 0 ] || { sed -n '2,28p' "$0"; exit 2; }
if [ "$1" = all ]; then
  set -- fetch venv build paper check tune bks reference dwave timeout zero random report
fi
for step in "$@"; do
  case $step in
    fetch|venv|build|paper|check|tune|bks|reference|dwave|timeout|zero|random|report) ;;
    *) echo "unknown step $step" >&2; exit 2 ;;
  esac
  start=$SECONDS
  "$step"
  echo "$step: $((SECONDS - start)) s" >&2
done
