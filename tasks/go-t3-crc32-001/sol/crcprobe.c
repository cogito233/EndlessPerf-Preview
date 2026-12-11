// CRC32 instruction throughput probe (T3 bound for go-t3-crc32-001): K independent crc32q streams over an
// L1-resident 24 KiB buffer (no memory bound), one thread. Prints JSON per pass: GB/s (1e9 B/s) and B/cycle is not
// measured (no fixed clock); the bound is the best GB/s at K = 3..6 streams.
// gcc -O2 -msse4.2 crcprobe.c -o crcprobe
#include <nmmintrin.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + 1e-9 * t.tv_nsec; }
#define BUF (24 * 1024)
static uint64_t buf[BUF / 8] __attribute__((aligned(64)));
#define RUN(K) static uint64_t run##K(long reps) { uint64_t c[8] = {1,2,3,4,5,6,7,8}; const long per = BUF / 8 / K; \
  for (long r = 0; r < reps; r++) for (long i = 0; i < per; i++) for (int k = 0; k < K; k++) c[k] = _mm_crc32_u64(c[k], buf[k * per + i]); \
  uint64_t s = 0; for (int k = 0; k < K; k++) s ^= c[k]; return s; }
RUN(1) RUN(2) RUN(3) RUN(4) RUN(6)
int main(int argc, char **argv) {
  int passes = argc > 1 ? atoi(argv[1]) : 11;
  for (size_t i = 0; i < BUF / 8; i++) buf[i] = i * 0x9E3779B97F4A7C15ull;
  const long reps = 200000;   // 200000 * 24 KiB = 4.9 GB per measurement
  uint64_t (*fs[])(long) = {run1, run2, run3, run4, run6}; int ks[] = {1, 2, 3, 4, 6};
  for (int p = 0; p < passes; p++)
    for (int j = 0; j < 5; j++) {
      double t0 = now(); uint64_t s = fs[j](reps); double dt = now() - t0;
      printf("{\"pass\": %d, \"streams\": %d, \"GBps\": %.3f, \"sink\": %llu}\n", p, ks[j], (double)reps * BUF / dt / 1e9, (unsigned long long)(s & 1));
    }
  return 0;
}
