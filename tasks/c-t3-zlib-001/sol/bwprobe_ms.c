/* Single-thread multi-stream read-bandwidth probe (one core).
   The buffer (same allocation as the workloads: 2 MiB-aligned, MADV_HUGEPAGE, default 1 GiB >> L3) is
   split into K contiguous regions; one thread reads all K regions sequentially and interleaved,
   256 B (4 lines) from each stream per step, AVX2 aligned loads, 8 accumulators, no stores.
   More concurrent streams let the L2 streamer / fill buffers keep more misses in flight, so the best K
   is the single-core read ceiling. Usage: bwprobe_ms <bytes> <reps> <K...>. One JSON line per pass. */
#define _GNU_SOURCE
#include <immintrin.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>
#include <sys/mman.h>
static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec * 1e-9; }
#define LD(o) _mm256_load_si256((const __m256i *)(q + (o)))
int main(int argc, char **argv) {
  size_t n = argc > 1 ? strtoull(argv[1], 0, 0) : ((size_t)1 << 30);
  int reps = argc > 2 ? atoi(argv[2]) : 11;
  unsigned char *p = aligned_alloc(2 << 20, n);
  madvise(p, n, MADV_HUGEPAGE);
  for (size_t i = 0; i < n; i++) p[i] = (unsigned char)i;
  long long sink = 0;
  for (int a = 3; a < argc || a == 3; a++) {
    int K = argc > 3 ? atoi(argv[a]) : 1;
    size_t per = (n / K) & ~(size_t)255, steps = per / 256;
    for (int r = 0; r < reps + 1; r++) {
      __m256i a0 = _mm256_setzero_si256(), a1 = a0, a2 = a0, a3 = a0, a4 = a0, a5 = a0, a6 = a0, a7 = a0;
      double t0 = now();
      for (size_t s = 0; s < steps; s++) {
        for (int k = 0; k < K; k++) {
          const unsigned char *q = p + k * per + s * 256;
          a0 = _mm256_add_epi64(a0, LD(0));   a1 = _mm256_add_epi64(a1, LD(32));
          a2 = _mm256_add_epi64(a2, LD(64));  a3 = _mm256_add_epi64(a3, LD(96));
          a4 = _mm256_add_epi64(a4, LD(128)); a5 = _mm256_add_epi64(a5, LD(160));
          a6 = _mm256_add_epi64(a6, LD(192)); a7 = _mm256_add_epi64(a7, LD(224));
        }
      }
      double t1 = now();
      __m256i v = _mm256_add_epi64(_mm256_add_epi64(_mm256_add_epi64(a0, a1), _mm256_add_epi64(a2, a3)),
                                   _mm256_add_epi64(_mm256_add_epi64(a4, a5), _mm256_add_epi64(a6, a7)));
      long long w[4]; _mm256_storeu_si256((__m256i *)w, v); sink += w[0] + w[1] + w[2] + w[3];
      if (r) printf("{\"probe\": \"read_avx2_streams\", \"streams\": %d, \"bytes\": %zu, \"gbps\": %.4f}\n",
                    K, per * K, per * K / (t1 - t0) / 1e9);
    }
    if (argc <= 3) break;
  }
  return sink == 42;
}
