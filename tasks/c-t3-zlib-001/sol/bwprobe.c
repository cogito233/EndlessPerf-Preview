/* Single-thread sustained read-bandwidth probe (STREAM-like "read/sum" kernel).
   Same allocation as the workloads: 2 MiB-aligned, MADV_HUGEPAGE, 1 GiB (>> L3).
   AVX2 loads, 8 independent accumulators, no stores. Prints one JSON line per pass. */
#define _GNU_SOURCE
#include <immintrin.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <sys/mman.h>
static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec * 1e-9; }
int main(int argc, char **argv) {
  size_t n = argc > 1 ? strtoull(argv[1], 0, 0) : ((size_t)1 << 30);
  int reps = argc > 2 ? atoi(argv[2]) : 15;
  unsigned char *p = aligned_alloc(2 << 20, n);
  madvise(p, n, MADV_HUGEPAGE);
  memset(p, 1, n);
  long long sink = 0;
  for (int r = 0; r < reps + 1; r++) {
    __m256i a0 = _mm256_setzero_si256(), a1 = a0, a2 = a0, a3 = a0, a4 = a0, a5 = a0, a6 = a0, a7 = a0;
    double t0 = now();
    for (size_t i = 0; i < n; i += 256) {
      a0 = _mm256_add_epi64(a0, _mm256_load_si256((const __m256i *)(p + i)));
      a1 = _mm256_add_epi64(a1, _mm256_load_si256((const __m256i *)(p + i + 32)));
      a2 = _mm256_add_epi64(a2, _mm256_load_si256((const __m256i *)(p + i + 64)));
      a3 = _mm256_add_epi64(a3, _mm256_load_si256((const __m256i *)(p + i + 96)));
      a4 = _mm256_add_epi64(a4, _mm256_load_si256((const __m256i *)(p + i + 128)));
      a5 = _mm256_add_epi64(a5, _mm256_load_si256((const __m256i *)(p + i + 160)));
      a6 = _mm256_add_epi64(a6, _mm256_load_si256((const __m256i *)(p + i + 192)));
      a7 = _mm256_add_epi64(a7, _mm256_load_si256((const __m256i *)(p + i + 224)));
    }
    double t1 = now();
    __m256i s = _mm256_add_epi64(_mm256_add_epi64(_mm256_add_epi64(a0, a1), _mm256_add_epi64(a2, a3)),
                                 _mm256_add_epi64(_mm256_add_epi64(a4, a5), _mm256_add_epi64(a6, a7)));
    long long v[4]; _mm256_storeu_si256((__m256i *)v, s); sink += v[0] + v[1] + v[2] + v[3];
    if (r) printf("{\"probe\": \"read_avx2\", \"bytes\": %zu, \"gbps\": %.4f}\n", n, n / (t1 - t0) / 1e9);
  }
  return sink == 42;
}
