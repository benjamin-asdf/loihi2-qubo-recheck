// Single-flip tabu search for QUBO, one thread. Knows nothing but the matrix Q.
//
//   solver <algo> <file.q8> <n> <seconds> <repetitions> <seed> <tenure> <stall>
//
// algo: zero    tabu search starting from x = 0
//       random  the same search starting from a uniformly random x
//       greedy  for comparison only, uses graph knowledge: repeatedly take a
//               vertex of minimum remaining degree, restart until time is up
// tenure T: a flipped variable is blocked for T/2 to 2*(T/2) steps
//           (integer division, so 2 and 3 are the same setting; T < 64)
// stall:    restart after this many steps without a new best solution
//
// Prints every improvement as "repetition microseconds cost". Solutions are
// recorded at local minima, so a run that has not reached one prints nothing.
// The clock starts with the matrix in memory and includes building the search
// state. Caches are flushed before every repetition. Each final solution is
// re-evaluated from Q outside the timed part.
// If the environment variable SOLUTION is set, the indices of the last final
// solution are written to that file.
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <x86intrin.h>

#define ALIGN 64
#define MAX_TRACE 100000
#define SLOTS 64                       // tenure < SLOTS
#define TABU 16384                     // penalty for blocked variables

static double ticks_per_us;
static uint64_t t_start, t_end;
static struct { uint64_t t; int32_t cost; } trace[MAX_TRACE];
static int trace_len;
static uint64_t rng_state;

static inline uint32_t rnd(uint32_t bound) {
    rng_state ^= rng_state << 13; rng_state ^= rng_state >> 7; rng_state ^= rng_state << 17;
    return (uint32_t)(((rng_state >> 32) * bound) >> 32);
}
static void *alloc(size_t bytes) {
    void *p = aligned_alloc(ALIGN, (bytes + ALIGN - 1) / ALIGN * ALIGN);
    if (!p) { perror("alloc"); exit(1); }
    return p;
}
static inline void record(int32_t cost) {
    if (trace_len < MAX_TRACE) { trace[trace_len].t = __rdtsc(); trace[trace_len++].cost = cost; }
}

typedef struct {
    int n, stride;
    int8_t *q;                         // n rows, padded to 64 bytes
    int16_t *field, *sign, *lock;      // field = q_ii + 2*sum q_ij x_j, sign = 1-2x
    int16_t *best_sign;
    int16_t *next; int16_t slot[SLOTS];
} Problem;

static Problem load(const char *path, int n) {
    Problem p = {.n = n, .stride = (n + 63) / 64 * 64};
    p.q = alloc((size_t)p.stride * n);
    memset(p.q, 0, (size_t)p.stride * n);
    FILE *f = fopen(path, "rb");
    if (!f) { perror(path); exit(1); }
    for (int i = 0; i < n; i++)
        if (fread(p.q + (size_t)i * p.stride, 1, n, f) != (size_t)n) { fprintf(stderr, "file too short\n"); exit(1); }
    fclose(f);
    int16_t **arrays[] = {&p.field, &p.sign, &p.lock, &p.best_sign, &p.next};
    for (int a = 0; a < 5; a++) *arrays[a] = alloc(sizeof(int16_t) * p.stride);
    return p;
}

static int32_t cost_from_scratch(const Problem *p, const int16_t *sign) {
    int32_t c = 0;
    for (int i = 0; i < p->n; i++) if (sign[i] < 0)
        for (int j = 0; j < p->n; j++) if (sign[j] < 0) c += p->q[(size_t)i * p->stride + j];
    return c;
}

static void clear_state(Problem *p) {
    for (int i = 0; i < p->stride; i++) {
        p->sign[i] = 1;
        p->lock[i] = i < p->n ? 0 : INT16_MAX / 2;     // never pick padding
        p->field[i] = 0;
    }
    for (int i = 0; i < p->n; i++) p->field[i] = p->q[(size_t)i * p->stride + i];
    for (int s = 0; s < SLOTS; s++) p->slot[s] = -1;
}

// Flips k, updates all fields and returns the lowest move value
static int16_t flip(Problem *p, int k) {
    int16_t *restrict field = __builtin_assume_aligned(p->field, ALIGN);
    int16_t *restrict sign = __builtin_assume_aligned(p->sign, ALIGN);
    int16_t *restrict lock = __builtin_assume_aligned(p->lock, ALIGN);
    const int8_t *restrict row = __builtin_assume_aligned(p->q + (size_t)k * p->stride, ALIGN);
    int16_t scale = 2 * sign[k], own = field[k], low = INT16_MAX;
    sign[k] = -sign[k];
    for (int j = 0; j < p->stride; j++) {
        field[j] += scale * row[j];
        int16_t d = sign[j] * field[j] + lock[j];
        low = d < low ? d : low;
    }
    // The diagonal is not a coupling: restore k, then check the minimum
    int16_t wrong = sign[k] * field[k] + lock[k];
    field[k] = own;
    if (wrong == low || sign[k] * own + lock[k] < low) {
        low = INT16_MAX;
        for (int j = 0; j < p->stride; j++) {
            int16_t d = sign[j] * field[j] + lock[j];
            low = d < low ? d : low;
        }
    }
    return low;
}
static int16_t lowest(const Problem *p) {
    int16_t low = INT16_MAX;
    for (int j = 0; j < p->stride; j++) {
        int16_t d = p->sign[j] * p->field[j] + p->lock[j];
        low = d < low ? d : low;
    }
    return low;
}
// First hit from a random position on: breaks ties
static int pick(const Problem *p, int16_t low) {
    int start = rnd(p->n);
    for (int j = start; j < p->n; j++) if ((int16_t)(p->sign[j] * p->field[j] + p->lock[j]) == low) return j;
    for (int j = 0; j < start; j++) if ((int16_t)(p->sign[j] * p->field[j] + p->lock[j]) == low) return j;
    return start;
}

// Flips every variable with probability 1/2, starting from x = 0
static int32_t randomise(Problem *p) {
    int32_t cost = 0;
    for (int i = 0; i < p->n; i++)
        if (rnd(2)) { cost += p->sign[i] * p->field[i]; flip(p, i); }
    return cost;
}

static int32_t tabu(Problem *p, int tenure, long stall, int random_start) {
    int32_t cost = 0, best = 0;
    long since = 0;
    unsigned iter = 0;
    clear_state(p);
    for (int i = 0; i < p->stride; i++) p->best_sign[i] = 1;
    if (tenure > p->n / 4) tenure = p->n / 4;
    if (random_start) cost = randomise(p);
    int16_t low = lowest(p);
    while (__rdtsc() < t_end) {
        iter++;
        // release expired blocks
        int16_t *slot = &p->slot[iter % SLOTS];
        for (int v = *slot; v >= 0; v = p->next[v]) {
            p->lock[v] = 0;
            int16_t d = p->sign[v] * p->field[v];
            if (d < low) low = d;
        }
        *slot = -1;
        if (low >= 0 && cost < best) {                 // reached a local minimum
            best = cost; since = 0;
            memcpy(p->best_sign, p->sign, sizeof(int16_t) * p->n);
            record(best);
        }
        if (++since > stall) {
            clear_state(p);
            cost = random_start ? randomise(p) : 0;
            since = 0;
            low = lowest(p);
            continue;
        }
        int k = pick(p, low);
        cost += p->sign[k] * p->field[k];
        int until = (iter + 1 + tenure / 2 + rnd(tenure / 2 + 1)) % SLOTS;
        p->lock[k] = TABU;
        p->next[k] = p->slot[until]; p->slot[until] = k;
        low = flip(p, k);
    }
    if (cost < best) { best = cost; memcpy(p->best_sign, p->sign, sizeof(int16_t) * p->n); record(best); }
    return best;
}

static int32_t greedy(Problem *p) {
    int n = p->n, w = p->stride;
    int16_t *degree0 = p->field, *degree = p->lock, *chosen = p->sign;
    int32_t best = 0;
    for (int i = 0; i < w; i++) degree0[i] = i < n ? 0 : INT16_MAX;
    for (int i = 0; i < n; i++) {
        const int8_t *row = p->q + (size_t)i * w;
        for (int j = 0; j < n; j++) degree0[j] += row[j] > 0;
    }
    for (int i = 0; i < w; i++) p->best_sign[i] = 1;
    while (__rdtsc() < t_end) {
        int32_t cost = 0;
        memcpy(degree, degree0, sizeof(int16_t) * w);
        for (int i = 0; i < w; i++) chosen[i] = 1;
        for (;;) {
            int16_t low = INT16_MAX;
            for (int j = 0; j < w; j++) low = degree[j] < low ? degree[j] : low;
            if (low >= 8192 || __rdtsc() >= t_end) break;
            int start = rnd(n), k = -1;
            for (int j = start; j < n && k < 0; j++) if (degree[j] == low) k = j;
            for (int j = 0; j < start && k < 0; j++) if (degree[j] == low) k = j;
            chosen[k] = -1; cost--;
            const int8_t *row = p->q + (size_t)k * w;
            degree[k] = INT16_MAX;
            for (int u = 0; u < n; u++) if (row[u] > 0 && degree[u] < 8192) {
                const int8_t *ru = p->q + (size_t)u * w;
                degree[u] = INT16_MAX;
                for (int j = 0; j < w; j++) degree[j] -= ru[j] > 0;
            }
            for (int j = 0; j < w; j++) if (degree[j] >= 8192) degree[j] = INT16_MAX;
        }
        if (cost < best) { best = cost; memcpy(p->best_sign, chosen, sizeof(int16_t) * n); record(best); }
    }
    return best;
}

static void calibrate(void) {
    struct timespec a, b;
    clock_gettime(CLOCK_MONOTONIC_RAW, &a);
    uint64_t t0 = __rdtsc();
    do clock_gettime(CLOCK_MONOTONIC_RAW, &b);
    while ((b.tv_sec - a.tv_sec) * 1000000000L + b.tv_nsec - a.tv_nsec < 50000000L);
    ticks_per_us = (__rdtsc() - t0) / (((b.tv_sec - a.tv_sec) * 1e9 + (b.tv_nsec - a.tv_nsec)) / 1e3);
}
static void evict(const void *data, size_t bytes) {
    for (size_t i = 0; i < bytes; i += 64) _mm_clflush((const char *)data + i);
    _mm_mfence();
}

int main(int argc, char **argv) {
    if (argc != 9 || (strcmp(argv[1], "zero") && strcmp(argv[1], "random") && strcmp(argv[1], "greedy"))) { fprintf(stderr, "solver zero|random|greedy <file> <n> <s> <reps> <seed> <tenure> <stall>\n"); return 2; }
    int is_greedy = !strcmp(argv[1], "greedy");
    Problem p = load(argv[2], atoi(argv[3]));
    double seconds = atof(argv[4]);
    int reps = atoi(argv[5]);
    calibrate();
    for (int r = 0; r < reps; r++) {
        rng_state = 0x9e3779b97f4a7c15ull * (atoi(argv[6]) * 1000ull + r + 1);
        trace_len = 0;
        evict(p.q, (size_t)p.stride * p.n);
        int16_t *arrays[] = {p.field, p.sign, p.lock, p.best_sign, p.next};
        for (int a = 0; a < 5; a++) evict(arrays[a], sizeof(int16_t) * p.stride);
        t_start = __rdtsc();
        t_end = t_start + (uint64_t)(seconds * 1e6 * ticks_per_us);
        int32_t best = is_greedy ? greedy(&p) : tabu(&p, atoi(argv[7]), atol(argv[8]), !strcmp(argv[1], "random"));
        if (cost_from_scratch(&p, p.best_sign) != best) { fprintf(stderr, "cost mismatch\n"); return 3; }
        for (int i = 0; i < trace_len; i++)
            printf("%d %.2f %d\n", r, (trace[i].t - t_start) / ticks_per_us, trace[i].cost);
    }
    const char *out = getenv("SOLUTION");
    if (out) {
        FILE *f = fopen(out, "w");
        if (!f) { perror(out); return 1; }
        for (int i = 0; i < p.n; i++) if (p.best_sign[i] < 0) fprintf(f, "%d\n", i);
        fclose(f);
    }
    return 0;
}
