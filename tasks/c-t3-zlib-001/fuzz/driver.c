/* Contract-driven differential exercise for the documented zlib Adler APIs.
 * Inputs depend only on CPB_SEED and case index. No reference-specific data.
 * Build artifacts live under /tmp; the repository is never modified here. */
#define _GNU_SOURCE
#define _LARGEFILE64_SOURCE
#include <stdint.h>
#include <inttypes.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <signal.h>
#include <sys/resource.h>
#include <openssl/sha.h>
#include "zlib.h"

static SHA256_CTX transcript;
static uint64_t rng;
static unsigned long case_i;
static char timeout_line[192], crash_line[192], resource_line[192];
static size_t timeout_len, crash_len, resource_len;
static uintptr_t stack_edge;
static unsigned char signal_stack[65536];

static uint64_t next64(void) {
    uint64_t z = (rng += UINT64_C(0x9e3779b97f4a7c15));
    z = (z ^ (z >> 30)) * UINT64_C(0xbf58476d1ce4e5b9);
    z = (z ^ (z >> 27)) * UINT64_C(0x94d049bb133111eb);
    return z ^ (z >> 31);
}
static void hex16(const unsigned char *d, char h[17]) {
    static const char x[] = "0123456789abcdef";
    for (unsigned j = 0; j < 8; j++) { h[j*2] = x[d[j] >> 4]; h[j*2+1] = x[d[j] & 15]; }
    h[16] = 0;
}
static size_t status_line(char *out, const char *st) {
    unsigned char d[SHA256_DIGEST_LENGTH]; char h[17];
    SHA256((const unsigned char *)st, strlen(st), d); hex16(d, h);
    return (size_t)snprintf(out, 192, "{\"i\":%lu,\"st\":\"%s\",\"h\":\"%s\"}\n", case_i, st, h);
}
/* Only async-signal-safe operations in the handler. The harness resumes at
 * the next case after this process exits. Alternate stack covers stack faults. */
static void on_signal(int sig, siginfo_t *info, void *context) {
    (void)context;
    const char *s = crash_line; size_t n = crash_len;
    if (sig == SIGALRM) { s = timeout_line; n = timeout_len; }
    if (sig == SIGSEGV && stack_edge) {
        uintptr_t a = (uintptr_t)info->si_addr;
        if (a >= stack_edge - 65536 && a < stack_edge + 65536) { s = resource_line; n = resource_len; }
    }
    (void)write(STDOUT_FILENO, s, n);
    _exit(1);
}
static void resource(void) {
    (void)write(STDOUT_FILENO, resource_line, resource_len);
    /* A clean exit allows the harness to resume at the next case. */
    _exit(0);
}
static void *alloc(size_t n) {
    void *p = calloc(n ? n : 1, 1);
    if (!p) resource();
    return p;
}
static void number(unsigned char tag, uint64_t v) {
    unsigned char record[9]; record[0] = tag;
    for (unsigned j = 0; j < 8; j++) record[j+1] = (unsigned char)(v >> (8*j));
    SHA256_Update(&transcript, record, sizeof record);
}
static void bytes(unsigned char tag, const unsigned char *p, size_t n) {
    number(tag, n); SHA256_Update(&transcript, p, n);
}
static uLong update(unsigned char tag, int wide, uLong a, const unsigned char *p, size_t n) {
    uLong r = wide ? adler32_z(a, p, n) : adler32(a, p, (uInt)n);
    number(tag, r); return r;
}
static int retcode(unsigned char tag, int rc) {
    if (rc == Z_MEM_ERROR) resource();
    number(tag, (uint64_t)(int64_t)rc); return rc;
}
static uLong start_value(void) {
    /* Corpus v2 contract-ambiguity exclusion (CONTRACT.md §5, G03):
     * Upstream zlib.h and RFC 1950 only define canonical Adler-32 states (s1 < 65521, s2 < 65521),
     * not MOD reduction of non-canonical inputs when len == 0 and buf != Z_NULL. */
    static const uint32_t edge[] = {0, 1, 2, 0xfff00000U, 0x0000fff0U,
        0xfff0fff0U, 0x00010000U, 0x0001fff0U, 0xffef0000U};
    uint32_t v = (next64() & 1) ? edge[next64() % (sizeof edge / sizeof *edge)] : (uint32_t)next64();
    uint32_t s1 = (v & 0xffffU) % 65521U;
    uint32_t s2 = ((v >> 16) & 0xffffU) % 65521U;
    return (uLong)((s2 << 16) | s1);
}
static size_t length_for(unsigned long i) {
    static const size_t edge[] = {0,1,2,3,7,8,14,15,16,17,30,31,32,33,47,48,49,
        62,63,64,65,95,96,97,127,128,129,255,256,257,511,512,513,1023,1024,1025,
        4092,4093,4094,4095,4096,4097,5535,5536,5537,5551,5552,5553,
        65520,65521,65522,65535,65536,65537,65542,65543,65544,
        1048575,1048576,1048577,4194303,4194304,4194305};
    unsigned slot = i % 64;
    if (slot < 32) return edge[((i / 64) * 32 + slot) % (sizeof edge / sizeof *edge)];
    if (slot < 48) return next64() % (1U << 20);
    if (slot < 56) return (1U << 20) + next64() % (15U << 20);
    if (slot < 60) return (16U << 20) + next64() % (48U << 20);
    if (slot < 62) return (64U << 20) + next64() % (64U << 20);
    if (slot == 62) return (220U << 20) + next64() % (72U << 20);
    static const size_t large[] = {536870925,1073741824,1610612736};
    /* These cases span the original workloads' large DRAM-sized regime. */
    return large[(i / 64) % 3] + next64() % (1U << 16);
}
static void fill(unsigned char *p, size_t n, unsigned kind) {
    unsigned char value = (unsigned char)next64();
    if (kind == 0) {
        for (size_t j = 0; j < n; j += 8) {
            uint64_t v = next64(); size_t k = n-j < 8 ? n-j : 8;
            for (size_t b = 0; b < k; b++) p[j+b] = (unsigned char)(v >> (8*b));
        }
    } else if (kind == 1 || kind == 2 || kind == 3) {
        memset(p, kind == 1 ? 0 : kind == 2 ? 255 : value, n);
    } else if (kind == 4) {
        for (size_t j = 0; j < n; j += 8) {
            uint64_t v = next64(); size_t k = n-j < 8 ? n-j : 8;
            for (size_t b = 0; b < k; b++) p[j+b] = 0xf0 | ((v >> (8*b)) & 15);
        }
    } else if (kind == 5) {
        unsigned step = 1 + next64() % 255;
        for (size_t j = 0; j < n; j++) p[j] = (unsigned char)(value + j * step);
    } else if (kind == 6) {
        memset(p, value, n);
        for (size_t j = 0; j < n; j += 4096) p[j] ^= (unsigned char)(1 + next64() % 255);
    } else if (kind == 7) {
        unsigned char pattern[257]; size_t width = 1 + next64() % sizeof pattern;
        for (size_t j = 0; j < width; j++) pattern[j] = (unsigned char)next64();
        for (size_t j = 0; j < n; j += width) memcpy(p+j, pattern, n-j < width ? n-j : width);
    } else {
        size_t run = 1 + next64() % 8192;
        for (size_t j = 0; j < n; j += run) {
            size_t k = n-j < run ? n-j : run;
            memset(p+j, (unsigned char)(value + j/run), k);
        }
    }
}
static void integration(unsigned long i, const unsigned char *p, size_t available) {
    size_t n = available < (4U << 20) ? available : (4U << 20);
    int level = (int)((i / 8) % 11) - 1;
    uLong bound = compressBound(n), clen = bound;
    /* Allocation failure and implausibly enormous bounds are resource events. */
    if (bound > (1UL << 30)) resource();
    unsigned char *c = alloc(bound), *d = alloc(n + 32);
    int rc = i % 16 == 0 ? compress(c, &clen, p, n) : compress2(c, &clen, p, n, level);
    retcode('C', rc);
    number('B', rc == Z_OK && clen <= bound);
    if (rc == Z_OK && clen <= bound && clen >= 4) {
        /* Deflate bytes/size/bound are soft; the zlib Adler trailer is fixed. */
        bytes('T', c + clen - 4, 4);
        uLong dlen = n + 32;
        int urc = retcode('U', uncompress(d, &dlen, c, clen));
        number('L', dlen);
        if (dlen <= n + 32) bytes('D', d, dlen);
        memset(d, 0, n + 32);
        dlen = n + 32; uLong consumed = clen;
        retcode('u', uncompress2(d, &dlen, c, &consumed));
        number('l', dlen); number('s', consumed == clen);
        if (dlen <= n + 32) bytes('d', d, dlen);
        (void)urc;
    }
    free(d); free(c);
}
static void run_case(uint64_t seed, unsigned long i) {
    rng = seed ^ ((uint64_t)i * UINT64_C(0xd1342543de82ef95)) ^ UINT64_C(0x68e31da4b529c7ad);
    size_t n = length_for(i), offset = next64() % 64;
    unsigned char *raw = alloc(n + 128), *p = raw + offset;
    unsigned kind = (unsigned)((i / 3 + next64() % 3) % 9);
    fill(raw, n + 128, kind);
    uLong initial = start_value(), other = start_value();
    number('i', i); number('n', n); number('o', offset);
    update('I', 0, initial, Z_NULL, 0);
    update('J', 1, other, Z_NULL, 0);
    update('E', 0, initial, p, 0);
    update('e', 1, initial, p, 0);
    update('A', 0, initial, p, n);
    update('Z', 1, initial, p, n);
    update('Q', 1, other, p, n);

    /* Two independent streams are interleaved, and alternate entry points. */
    uLong a = 1, b = initial;
    size_t pos = 0;
    static const size_t pieces[] = {1,2,15,16,17,31,32,33,63,64,65,4093,4096,5536,5552,65543,1048576};
    unsigned mode = next64() % 4, tick = 0;
    while (pos < n) {
        size_t chunk;
        if (n <= 8192) chunk = pieces[next64() % (sizeof pieces / sizeof *pieces)];
        else if (mode == 0) chunk = 4093;
        else if (mode == 1) chunk = 65543;
        else if (mode == 2) chunk = 1 + next64() % 131072;
        else chunk = 1048576 + next64() % 4096;
        if (chunk > n-pos) chunk = n-pos;
        a = update('a', tick & 1, a, p+pos, chunk);
        b = update('b', !(tick & 1), b, p+pos, chunk);
        pos += chunk;
        if ((tick++ & 63) == 0) {
            a = update('0', 1, a, p+pos, 0);
            b = update('1', 0, b, p+pos, 0);
        }
    }
    number('f', a); number('g', b);
    size_t split = next64() % (n + 1);
    uLong left = update('x', 0, 1, p, split);
    uLong right = update('y', 1, 1, p+split, n-split);
    number('c', adler32_combine(left, right, (z_off_t)(n-split)));
    number('v', adler32_combine64(left, right, (z_off64_t)(n-split)));

    /* Valid virtually repeated sequences exercise large nonnegative lengths. */
    size_t prefix = n < 4096 ? n : 4096;
    uLong repeated = update('r', 1, 1, p, prefix);
    uint64_t virtual_n = prefix;
    unsigned doubles = 16 + next64() % 25;
    for (unsigned j = 0; j < doubles; j++) {
        uLong c1 = adler32_combine(repeated, repeated, (z_off_t)virtual_n);
        uLong c2 = adler32_combine64(repeated, repeated, (z_off64_t)virtual_n);
        number('2', c1); number('3', c2);
        repeated = c1; virtual_n *= 2;
    }
    if (n) {
        unsigned mutations = 1 + next64() % 8;
        for (unsigned j = 0; j < mutations; j++) {
            size_t at = next64() % n;
            p[at] ^= (unsigned char)(1 + next64() % 255);
        }
        update('M', 0, initial, p, n);
        update('m', 1, other, p, n);
    }
    if (i % 8 == 0 || n == 0) integration(i, p, n);
    free(raw);
}
int main(int argc, char **argv) {
    if (argc != 3) return 2;
    unsigned long first = strtoul(argv[1], NULL, 10), end = strtoul(argv[2], NULL, 10);
    const char *s = getenv("CPB_SEED"); uint64_t seed = s ? strtoull(s, NULL, 10) : 1;
    s = getenv("CPB_CASE_TIMEOUT_S"); unsigned limit = s ? (unsigned)strtoul(s, NULL, 10) : 30;
    if (!limit) limit = 30;
    struct rlimit stack_limit;
    FILE *maps = fopen("/proc/self/maps", "r");
    if (maps && getrlimit(RLIMIT_STACK, &stack_limit) == 0 && stack_limit.rlim_cur != RLIM_INFINITY) {
        char line[512]; unsigned long lo, hi;
        while (fgets(line, sizeof line, maps)) {
            if (strstr(line, "[stack]") && sscanf(line, "%lx-%lx", &lo, &hi) == 2)
                stack_edge = (uintptr_t)hi - stack_limit.rlim_cur;
        }
    }
    if (maps) fclose(maps);
    stack_t alt = {.ss_sp = signal_stack, .ss_size = sizeof signal_stack};
    if (sigaltstack(&alt, NULL)) return 2;
    struct sigaction action; memset(&action, 0, sizeof action);
    action.sa_sigaction = on_signal; action.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&action.sa_mask);
    int signals[] = {SIGALRM,SIGSEGV,SIGBUS,SIGABRT,SIGILL,SIGFPE};
    for (unsigned j = 0; j < sizeof signals / sizeof *signals; j++) sigaction(signals[j], &action, NULL);
    setvbuf(stdout, NULL, _IONBF, 0);
    for (case_i = first; case_i < end; case_i++) {
        timeout_len = status_line(timeout_line, "timeout");
        crash_len = status_line(crash_line, "crash");
        resource_len = status_line(resource_line, "resource");
        SHA256_Init(&transcript);
        alarm(limit);
        run_case(seed, case_i);
        unsigned char digest[SHA256_DIGEST_LENGTH]; char h[17];
        SHA256_Final(digest, &transcript); hex16(digest, h);
        alarm(0);
        printf("{\"i\":%lu,\"st\":\"ok\",\"h\":\"%s\"}\n", case_i, h);
    }
    return 0;
}
