#define _GNU_SOURCE
/* Differential construction/edit generator, derived from base public API/docs.
 * Trace encoding is deliberately independent of cJSON's printing routines. */
#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>
#include <stddef.h>
#include <string.h>
#include <ctype.h>
#include <limits.h>
#include <pthread.h>
#include <stdatomic.h>
#include <signal.h>
#include <unistd.h>
#include "cJSON.h"

static _Atomic long live;
static void *hook_malloc(size_t n) { void *p = malloc(n); if (p) atomic_fetch_add(&live, 1); return p; }
static void hook_free(void *p) { if (p) { atomic_fetch_sub(&live, 1); free(p); } }
static _Thread_local uint64_t state;
static _Thread_local FILE *out;
static _Thread_local int first;
static _Thread_local char pool[64][96];
static _Thread_local cJSON *shared[8];
static _Thread_local uintptr_t stack_low, stack_high;

/* An alternate signal stack identifies stack exhaustion separately from an
 * ordinary invalid-pointer crash. Each construction worker installs its own. */
static void segv(int sig, siginfo_t *info, void *ctx) {
    (void)ctx;
    uintptr_t addr = (uintptr_t)info->si_addr;
    if (stack_low && addr < stack_low + 65536 && addr + 1048576 >= stack_low) _exit(70);
    _exit(128 + sig);
}
static void install_stack(void) {
    pthread_attr_t attr; void *p = NULL; size_t n = 0;
    if (!pthread_getattr_np(pthread_self(), &attr)) {
        pthread_attr_getstack(&attr, &p, &n); pthread_attr_destroy(&attr);
        stack_low = (uintptr_t)p; stack_high = stack_low + n;
    }
    stack_t ss = {0}; ss.ss_size = 65536; ss.ss_sp = malloc(ss.ss_size);
    if (!ss.ss_sp || sigaltstack(&ss, NULL)) _exit(70);
}
static uint64_t rnd(void) {
    uint64_t z = (state += UINT64_C(0x9e3779b97f4a7c15));
    z = (z ^ (z >> 30)) * UINT64_C(0xbf58476d1ce4e5b9);
    z = (z ^ (z >> 27)) * UINT64_C(0x94d049bb133111eb);
    return z ^ (z >> 31);
}
static cJSON *need(cJSON *p) { if (!p) _exit(70); return p; }
static void *alloc(size_t n) { void *p = malloc(n ? n : 1); if (!p) _exit(70); return p; }
static void string(const char *s) {
    if (!s) { fputs("null", out); return; }
    fputc('"', out);
    for (const unsigned char *p = (const unsigned char *)s; *p; p++) {
        if (*p == '"' || *p == '\\') { fputc('\\', out); fputc(*p, out); }
        else if (*p < 32) fprintf(out, "\\u%04x", *p);
        else fputc(*p, out);
    }
    fputc('"', out);
}
static void event(const char *name) {
    if (!first) fputc(',', out);
    first = 0;
    fputc('[', out); string(name);
}
static void integer(long long x) { fprintf(out, ",%lld", x); }
static void result(const char *name, int b) { event(name); integer(b); fputc(']', out); }
static void node(const cJSON *p, const cJSON *prev, int depth, int named) {
    if (!p) { fputs("null", out); return; }
    if (depth > 24) _exit(72);
    fprintf(out, "[%d,", p->type & (255 | cJSON_IsReference | cJSON_StringIsConst)); string(named ? p->string : NULL); fputc(',', out);
    switch (p->type & 255) {
        case cJSON_Number: fprintf(out, "[%d,%.17g]", p->valueint, p->valuedouble); break;
        case cJSON_String: case cJSON_Raw: string(p->valuestring); break;
        default: fputs("null", out);
    }
    /* Corpus v2 (Verdict B): do not freeze first_child->prev == NULL (allows ABI-preserving circular tail pointer). */
    fprintf(out, ",%d,%d,[", prev ? (p->prev == prev) : 1, p->next == NULL);
    const cJSON *last = NULL; int count = 0;
    for (const cJSON *c = p->child; c; c = c->next) {
        if (count++) fputc(',', out);
        if (count > 25000) _exit(72);
        node(c, last, depth + 1, cJSON_IsObject(p)); last = c;
    }
    fputs("]]", out);
}
static void snapshot(const char *tag, const cJSON *p) {
    event(tag); fputc(',', out); node(p, NULL, 0, 0); fputc(']', out);
}
static void print_event(cJSON *p, int kind) {
    char *s = NULL;
    if (kind == 0) s = cJSON_Print(p);
    if (kind == 1) s = cJSON_PrintUnformatted(p);
    if (kind == 2) s = cJSON_PrintBuffered(p, 1 + (int)(rnd() % 1024), (int)(rnd() & 1));
    if (kind == 3) {
        char *measure = cJSON_Print(p);
        if (!measure) _exit(70);
        int n = (int)strlen(measure) * 2 + 64;
        char *buffer = alloc((size_t)n);
        int ok = cJSON_PrintPreallocated(p, buffer, n, (int)(rnd() & 1));
        result("preallocated-success", ok);
        event("print"); fputc(',', out); string(ok ? buffer : NULL); fputc(']', out);
        char tiny[1] = {0};
        result("preallocated-small", cJSON_PrintPreallocated(p, tiny, 1, (int)(rnd() & 1)));
        free(buffer); cJSON_free(measure); return;
    }
    event("print"); fputc(',', out); string(s); fputc(']', out); cJSON_free(s);
}
static double number(void) {
    switch (rnd() % 6) {
        case 0: return 2147483648.0 + (double)(rnd() % 1000000);
        case 1: return -2147483649.0 - (double)(rnd() % 1000000);
        case 2: return ((int)(rnd() % 200000) - 100000) / 8.0;
        default: return (int)(rnd() % 2000001) - 1000000;
    }
}
static cJSON *value(int depth) {
    int kind = (int)(rnd() % (depth < 3 ? 15 : 11));
    cJSON *v; char buf[128];
    switch (kind) {
        case 0: return need(cJSON_CreateNull());
        case 1: return need(cJSON_CreateTrue());
        case 2: return need(cJSON_CreateFalse());
        case 3: return need(cJSON_CreateBool((int)(rnd() & 1)));
        case 4: case 5: return need(cJSON_CreateNumber(number()));
        case 6: return need(cJSON_CreateString(pool[rnd() % 64]));
        case 7: return need(cJSON_CreateStringReference(pool[rnd() % 64]));
        case 8:
            snprintf(buf, sizeof buf, "{\"raw\":[%d,%s]}", (int)(rnd() % 100000), rnd() & 1 ? "true" : "false");
            return need(cJSON_CreateRaw(buf));
        case 9: return need(cJSON_CreateArrayReference(shared[6]->child));
        case 10: return need(cJSON_CreateObjectReference(shared[7]->child));
        case 11: case 12:
            v = need(cJSON_CreateArray());
            for (int n = (int)(rnd() % 4); n; n--) cJSON_AddItemToArray(v, value(depth + 1));
            return v;
        default:
            v = need(cJSON_CreateObject());
            for (int n = (int)(rnd() % 4); n; n--) cJSON_AddItemToObject(v, pool[rnd() % 64], value(depth + 1));
            return v;
    }
}
static void init_values(void) {
    for (int i = 0; i < 64; i++) {
        snprintf(pool[i], sizeof pool[i], "Key_%02d_%08x%s", i, (unsigned)rnd(),
                 i % 5 == 0 ? "\n\t\"\\é中😀" : "");
    }
    pool[0][0] = 0; /* empty strings/keys are valid */
    for (int i = 0; i < 6; i++) shared[i] = need(i % 2 ? cJSON_CreateString(pool[i + 1]) : cJSON_CreateNumber(number()));
    shared[6] = need(cJSON_CreateArray()); shared[7] = need(cJSON_CreateObject());
    for (int i = 0; i < 3; i++) {
        cJSON_AddItemToArray(shared[6], need(cJSON_CreateNumber(number())));
        cJSON_AddStringToObject(shared[7], pool[i + 10], pool[i + 20]);
    }
}
static void append(cJSON *root, const char *key, int depth) {
    int method = (int)(rnd() % 5);
    if (cJSON_IsObject(root)) {
        if (method == 0) {
            cJSON *v = shared[rnd() % 8]; cJSON_AddItemReferenceToObject(root, key, v);
        } else if (method == 1) cJSON_AddItemToObjectCS(root, key, value(depth));
        else if (method == 2) {
            cJSON *added = NULL;
            switch (rnd() % 9) {
                case 0: added = cJSON_AddNullToObject(root, key); break;
                case 1: added = cJSON_AddTrueToObject(root, key); break;
                case 2: added = cJSON_AddFalseToObject(root, key); break;
                case 3: added = cJSON_AddBoolToObject(root, key, (int)(rnd() & 1)); break;
                case 4: added = cJSON_AddNumberToObject(root, key, number()); break;
                case 5: added = cJSON_AddStringToObject(root, key, pool[rnd() % 64]); break;
                case 6: added = cJSON_AddRawToObject(root, key, "[true,null,3]"); break;
                case 7: added = cJSON_AddArrayToObject(root, key); break;
                case 8: added = cJSON_AddObjectToObject(root, key); break;
            }
            result("convenience-return", added != NULL);
        } else cJSON_AddItemToObject(root, key, value(depth));
    } else if (method == 0) cJSON_AddItemReferenceToArray(root, shared[rnd() % 8]);
    else cJSON_AddItemToArray(root, value(depth));
}
/* Name a pointer replacement through the public ownership API. */
static cJSON *replacement(cJSON *root, const char *key) {
    cJSON *v = value(1);
    if (cJSON_IsObject(root)) {
        cJSON *holder = need(cJSON_CreateObject());
        cJSON_AddItemToObject(holder, key, v);
        v = need(cJSON_DetachItemFromObjectCaseSensitive(holder, key)); cJSON_Delete(holder);
    }
    return v;
}
static cJSON *helper_array(int n, int kind) {
    int *ints = alloc(((size_t)n + 1) * sizeof *ints);
    float *floats = alloc(((size_t)n + 1) * sizeof *floats);
    double *doubles = alloc(((size_t)n + 1) * sizeof *doubles);
    const char **strings = alloc(((size_t)n + 1) * sizeof *strings);
    for (int j = 0; j < n; j++) {
        ints[j] = (int)(rnd() % 1000000) - 500000;
        floats[j] = ints[j] / 8.0f; doubles[j] = number(); strings[j] = pool[rnd() % 64];
    }
    cJSON *a;
    switch (kind) {
        case 0: a = cJSON_CreateIntArray(ints, n); break;
        case 1: a = cJSON_CreateFloatArray(floats, n); break;
        case 2: a = cJSON_CreateDoubleArray(doubles, n); break;
        default: a = cJSON_CreateStringArray(strings, n); break;
    }
    free(ints); free(floats); free(doubles); free(strings); return need(a);
}
/* Object members are selected by public forward iteration, not array-only API. */
static cJSON *member(cJSON *root, int pos) {
    if (!cJSON_IsObject(root)) return cJSON_GetArrayItem(root, pos);
    cJSON *v = root->child;
    while (v && pos-- > 0) v = v->next;
    return v;
}
static void observe_access(cJSON *root, int pos) {
    cJSON *v = member(root, pos);
    event("access"); integer(cJSON_GetArraySize(root)); integer(v != NULL);
    integer(member(root, cJSON_GetArraySize(root)) == NULL);
    if (v) {
        integer(cJSON_IsInvalid(v)); integer(cJSON_IsFalse(v)); integer(cJSON_IsTrue(v));
        integer(cJSON_IsBool(v)); integer(cJSON_IsNull(v)); integer(cJSON_IsNumber(v));
        integer(cJSON_IsString(v)); integer(cJSON_IsArray(v)); integer(cJSON_IsObject(v)); integer(cJSON_IsRaw(v));
        fputc(',', out); string(cJSON_GetStringValue(v));
        if (cJSON_IsObject(root)) {
            integer(cJSON_GetObjectItemCaseSensitive(root, v->string) != NULL);
            integer(cJSON_HasObjectItem(root, v->string));
            char *key = strdup(v->string); if (!key) _exit(70);
            for (char *p = key; *p; p++) { if (*p >= 'a' && *p <= 'z') *p = (char)toupper((unsigned char)*p); else if (*p >= 'A' && *p <= 'Z') *p = (char)tolower((unsigned char)*p); }
            cJSON *match = cJSON_GetObjectItem(root, key);
            integer(match != NULL); fputc(',', out); if (match) node(match, match->prev, 0, 1); else fputs("null", out);
            free(key);
        }
    }
    fputc(']', out);
}
/* Small public-API probes complement the random larger edit sequences. */
static void api_probes(void) {
    event("version"); fputc(',', out); string(cJSON_Version()); fputc(']', out);
    int slot = 1 + (int)(rnd() % 63);
    char writable[128]; strcpy(writable, pool[slot]);
    cJSON *copy = need(cJSON_CreateString(writable));
    writable[0] = writable[0] == 'Z' ? 'Y' : 'Z';
    snapshot("copied-string-after-source-change", copy); cJSON_Delete(copy);
    cJSON *borrow = need(cJSON_CreateStringReference(pool[slot]));
    result("borrowed-string-identity", borrow->valuestring == pool[slot]);
    snapshot("borrowed-string", borrow); cJSON_Delete(borrow);
    cJSON *ar = need(cJSON_CreateArrayReference(shared[6]->child));
    cJSON *ob = need(cJSON_CreateObjectReference(shared[7]->child));
    result("borrowed-array-identity", ar->child == shared[6]->child);
    result("borrowed-object-identity", ob->child == shared[7]->child);
    snapshot("borrowed-array", ar); snapshot("borrowed-object", ob);
    cJSON_Delete(ar); cJSON_Delete(ob);
    cJSON *refs = need(cJSON_CreateArray());
    cJSON_AddItemReferenceToArray(refs, shared[1]);
    result("reference-wrapper-distinct", refs->child != shared[1]);
    result("reference-storage-identity", refs->child && refs->child->valuestring == shared[1]->valuestring);
    cJSON_Delete(refs); snapshot("owner-survived-reference", shared[1]);
    cJSON *obj = need(cJSON_CreateObject());
    cJSON *v = need(cJSON_CreateNumber(number()));
    cJSON_AddItemToObjectCS(obj, pool[slot], v);
    result("constant-key-identity", v->string == pool[slot]); snapshot("constant-key", obj);
    cJSON_Delete(obj);
    obj = need(cJSON_CreateObject()); strcpy(writable, pool[slot]);
    cJSON_AddStringToObject(obj, writable, pool[slot]);
    writable[0] = writable[0] == 'Z' ? 'Y' : 'Z'; snapshot("copied-key-after-source-change", obj);
    char *text = cJSON_Print(obj);
    if (!text) _exit(70);
    cJSON_Minify(text); event("print"); fputc(',', out); string(text); fputc(']', out);
    cJSON_free(text); cJSON_Delete(obj);
    cJSON *a = need(cJSON_CreateObject()), *b = need(cJSON_CreateObject());
    double x = number();
    cJSON_AddNumberToObject(a, "MixedCase", x); cJSON_AddNumberToObject(b, "mIXEDcASE", x);
    result("key-case-compare-sensitive", cJSON_Compare(a, b, 1));
    result("key-case-compare-insensitive", cJSON_Compare(a, b, 0));
    cJSON_SetNumberValue(b->child, x + 1);
    result("changed-value-compare", cJSON_Compare(a, b, 0));
    cJSON_Delete(a); cJSON_Delete(b);
    cJSON *num = need(cJSON_CreateNumber(number()));
    int iv = (int)(rnd() % 2000001) - 1000000;
    event("set-int"); integer(cJSON_SetIntValue(num, iv)); fputc(']', out);
    snapshot("set-int-value", num); cJSON_Delete(num);
    void *memory = cJSON_malloc(32); if (!memory) _exit(70);
    memset(memory, (int)(rnd() & 255), 32); cJSON_free(memory);
    result("null-number-predicate", cJSON_IsNumber(NULL));
    result("null-string-predicate", cJSON_IsString(NULL));
}

static void body(uint64_t seed, int index, int threaded) {
    state = seed ^ ((uint64_t)(unsigned)index * UINT64_C(0xd1b54a32d192ed03)); first = 1;
    fputc('[', out); init_values(); api_probes();
    int mode = (int)(rnd() % 6), object = (int)(rnd() & 1), n;
    if (threaded) n = 8 + (int)(rnd() % 80);
    else switch (index % 16) {
        case 0: n = 16000 + (int)(rnd() % 4001); break;
        case 1: n = 1000 + (int)(rnd() % 3001); break;
        case 2: n = 0; break;
        case 3: n = 1; break;
        default: n = 2 + (int)(rnd() % 180);
    }
    char (*keys)[48] = alloc(((size_t)n + 1) * sizeof *keys);
    for (int j = 0; j <= n; j++) snprintf(keys[j], 48, "%s_%d_%08x", rnd() & 1 ? "Name" : "name", j / 2, (unsigned)(rnd() % 16));
    cJSON *root;
    if (mode == 4) { object = 0; root = helper_array(n, (int)(rnd() % 4)); }
    else {
        root = need(object ? cJSON_CreateObject() : cJSON_CreateArray());
        for (int j = 0; j < n; j++) append(root, j % 11 ? keys[j] : pool[j % 64], n > 1000 ? 5 : 0);
    }
    snapshot("initial", root);
    if (mode == 2 && !threaded) {
        char *s = cJSON_PrintUnformatted(root); if (!s) _exit(70);
        size_t len = strlen(s); int require_end = (int)(rnd() & 1);
        char *source = alloc(len + 8); memcpy(source, s, len);
        strcpy(source + len, require_end ? " \n" : "TAIL");
        const char *end = NULL;
        cJSON *parsed = cJSON_ParseWithOpts(source, &end, require_end);
        result("parse-with-opts", parsed != NULL);
        event("parse-end"); integer(end ? end - source : -1); fputc(']', out);
        cJSON *plain = cJSON_Parse(s); snapshot("plain-parse", plain); cJSON_Delete(plain);
        cJSON_free(s); free(source); cJSON_Delete(root); root = need(parsed);
    } else if (mode == 3) {
        cJSON *dup = need(cJSON_Duplicate(root, 1));
        result("deep-compare", cJSON_Compare(root, dup, (int)(rnd() & 1)));
        snapshot("duplicate", dup); cJSON_Delete(root); root = dup;
    }
    print_event(root, (int)(rnd() % 4));
    int steps = n > 1000 ? 32 : 64;
    for (int step = 0; step < steps; step++) {
        int size = cJSON_GetArraySize(root), pos = size ? (int)(rnd() % (unsigned)size) : 0;
        if (size && step % 4 == 0) pos = 0;
        if (size && step % 4 == 1) pos = size - 1;
        if (size && step % 4 == 2) pos = size / 2;
        int op = step < 12 ? step : (int)(rnd() % 12);
        cJSON *v = size ? member(root, pos) : NULL;
        if (!v) op = 0;
        const char *key = pool[rnd() % 64];
        switch (op) {
            case 0: case 1: append(root, key, 0); break;
            case 2:
                if (!object) cJSON_InsertItemInArray(root, step % 2 ? size : pos, value(0));
                else append(root, key, 0);
                break;
            case 3: {
                cJSON *selected = v, *det;
                int method = (int)(rnd() % 3);
                if (!object) det = method ? cJSON_DetachItemFromArray(root, pos) : cJSON_DetachItemViaPointer(root, v);
                else if (method == 0) det = cJSON_DetachItemViaPointer(root, v);
                else if (method == 1) { selected = cJSON_GetObjectItemCaseSensitive(root, v->string); det = cJSON_DetachItemFromObjectCaseSensitive(root, v->string); }
                else { selected = cJSON_GetObjectItem(root, v->string); det = cJSON_DetachItemFromObject(root, v->string); }
                result("detach-identity", det == selected); snapshot("detached", det);
                if (rnd() & 1) {
                    if (object) cJSON_AddItemToObject(root, key, det); else cJSON_AddItemToArray(root, det);
                } else {
                    cJSON *other = need(cJSON_CreateArray()); cJSON_AddItemToArray(other, det);
                    snapshot("transferred", other); cJSON_Delete(other);
                }
                break;
            }
            case 4:
                if (!object) cJSON_DeleteItemFromArray(root, pos);
                else if (rnd() & 1) cJSON_DeleteItemFromObjectCaseSensitive(root, v->string);
                else cJSON_DeleteItemFromObject(root, v->string);
                break;
            case 5: {
                cJSON *rep = replacement(root, object ? v->string : key);
                result("replace-pointer", cJSON_ReplaceItemViaPointer(root, v, rep)); break;
            }
            case 6:
                if (!object) cJSON_ReplaceItemInArray(root, pos, value(0));
                else {
                    /* A copied key outlives freeing the old item. */
                    char *saved = strdup(v->string); if (!saved) _exit(70);
                    if (rnd() & 1) cJSON_ReplaceItemInObjectCaseSensitive(root, saved, value(0));
                    else cJSON_ReplaceItemInObject(root, saved, value(0));
                    free(saved);
                }
                break;
            case 7: {
                int recurse = (int)(rnd() & 1); cJSON *dup = need(cJSON_Duplicate(root, recurse));
                snapshot("duplicate-option", dup);
                if (recurse && n <= 1000) {
                    result("compare-sensitive", cJSON_Compare(root, dup, 1));
                    result("compare-insensitive", cJSON_Compare(root, dup, 0));
                }
                append(dup, key, 0); snapshot("edited-duplicate", dup); cJSON_Delete(dup); break;
            }
            case 8: print_event(root, (int)(rnd() % 4)); break;
            case 9:
                if (cJSON_IsNumber(v)) {
                    event("set-number"); double z = cJSON_SetNumberValue(v, number());
                    fprintf(out, ",%.17g]", z);
                }
                break;
            case 10: observe_access(root, pos); break;
            case 11:
                if (n < 256) {
                    while (cJSON_GetArraySize(root)) {
                        int at = (int)(rnd() % (unsigned)cJSON_GetArraySize(root));
                        cJSON *it = object ? cJSON_DetachItemViaPointer(root, member(root, at)) : cJSON_DetachItemFromArray(root, at); snapshot("drained", it); cJSON_Delete(it);
                    }
                    snapshot("empty", root); append(root, key, 0);
                } else observe_access(root, pos);
                break;
        }
        if (n <= 1000 || step % 8 == 7) snapshot("state", root);
    }
    observe_access(root, 0); snapshot("final", root);
    for (int kind = 0; kind < 4; kind++) print_event(root, kind);
    cJSON_Delete(root);
    for (int j = 0; j < 8; j++) { snapshot("reference-owner-after-delete", shared[j]); cJSON_Delete(shared[j]); }
    free(keys); fputc(']', out);
}
struct job { uint64_t seed; int index; char *bytes; size_t len; };
static void *thread_body(void *arg) {
    struct job *job = arg; install_stack();
    out = open_memstream(&job->bytes, &job->len); if (!out) _exit(70);
    body(job->seed, job->index, 1); fclose(out); return NULL;
}
static int emit_case(uint64_t seed, int index) {
    out = stdout;
    /* Header/layout observations are data, never an absolute address. */
    fprintf(out, "[[\"abi\",%zu,%zu,%zu,%zu,%zu,%zu,%zu,%zu,%zu,%zu],",
            sizeof(cJSON), _Alignof(cJSON), offsetof(cJSON,next), offsetof(cJSON,prev),
            offsetof(cJSON,child), offsetof(cJSON,type), offsetof(cJSON,valuestring),
            offsetof(cJSON,valueint), offsetof(cJSON,valuedouble), offsetof(cJSON,string));
    if (index % 8 == 7) {
        int count = 2 + (int)((seed ^ (uint64_t)index) % 3); pthread_t threads[4]; struct job jobs[4] = {0};
        fputc('[', out);
        for (int j = 0; j < count; j++) {
            jobs[j].seed = seed ^ ((uint64_t)(j + 1) * UINT64_C(0x94d049bb133111eb)); jobs[j].index = index;
            if (pthread_create(&threads[j], NULL, thread_body, &jobs[j])) _exit(70);
        }
        for (int j = 0; j < count; j++) {
            pthread_join(threads[j], NULL); if (j) fputc(',', out);
            fwrite(jobs[j].bytes, 1, jobs[j].len, out); free(jobs[j].bytes);
        }
        fputc(']', out);
    } else body(seed, index, 0);
    fprintf(out, ",[\"owned-allocations-released\",%d]]\n", atomic_load(&live) == 0);
    if (fflush(stdout) || ferror(stdout)) return 74;
    return 0;
}
int main(int argc, char **argv) {
    if (argc != 3) return 64;
    install_stack(); struct sigaction sa = {0}; sa.sa_sigaction = segv; sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&sa.sa_mask); sigaction(SIGSEGV, &sa, NULL);
    uint64_t seed = strtoull(argv[1], NULL, 10);
    cJSON_Hooks hooks = {hook_malloc, hook_free}; cJSON_InitHooks(&hooks);
    if (strcmp(argv[2], "--stream") == 0) {
        int index;
        while (scanf("%d", &index) == 1) {
            int rc = emit_case(seed, index);
            if (rc) return rc;
        }
        return 0;
    }
    return emit_case(seed, atoi(argv[2]));
}
