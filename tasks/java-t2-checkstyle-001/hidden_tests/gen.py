#!/usr/bin/env python3
"""Generate a synthetic modern-Java source tree (records, sealed types, switch patterns, lambdas, anonymous classes,
array initialisers, text blocks, Java 21 string templates). Deterministic for a given seed."""
import os, random, sys

out, n_files, seed = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
r = random.Random(seed)
ID = ["alpha", "beta", "gamma", "delta", "count", "total", "name", "value", "item", "node", "left", "right", "key"]

def ident():
    return r.choice(ID) + str(r.randint(0, 99))

def expr(d=0):
    k = r.randint(0, 9 if d < 2 else 4)
    if k <= 2: return str(r.randint(0, 1000))
    if k <= 4: return ident()
    if k == 5: return f"({expr(d+1)} + {expr(d+1)})"
    if k == 6: return f"{ident()}.apply({expr(d+1)})"
    if k == 7: return f'STR."v=\\{{{expr(d+1)}}} w=\\{{{ident()}}}"'
    if k == 8: return f"Math.max({expr(d+1)}, {expr(d+1)})"
    return f"Objects.hash({expr(d+1)}, {expr(d+1)})"

def stmt(ind, d=0):
    p = "    " * ind
    k = r.randint(0, 9 if d < 3 else 3)
    if k <= 1: return [f"{p}int {ident()} = {expr()};"]
    if k == 2: return [f'{p}String {ident()} = STR."{ident()} is \\{{{expr()}}} and \\{{{expr()}}}";']
    if k == 3: return [f"{p}{ident()}.accept({expr()});"]
    if k == 4:
        return [f"{p}if ({ident()} > {r.randint(0, 9)}) {{"] + stmt(ind+1, d+1) + [f"{p}}} else {{"] + stmt(ind+1, d+1) + [f"{p}}}"]
    if k == 5:
        return [f"{p}for (int i = 0; i < {r.randint(1, 50)}; i++) {{"] + stmt(ind+1, d+1) + stmt(ind+1, d+1) + [f"{p}}}"]
    if k == 6:
        return [f"{p}Runnable {ident()} = () -> {{"] + stmt(ind+1, d+1) + [f"{p}}};"]
    if k == 7:
        return [f"{p}Object {ident()} = switch ({ident()}) {{",
                f"{p}    case Integer i when i > {r.randint(0, 9)} -> {{ yield i; }}",
                f"{p}    case String s -> {{ yield s.length(); }}",
                f"{p}    default -> {{ yield 0; }}", f"{p}}};"]
    if k == 8:
        return [f"{p}int[][] {ident()} = {{ {{1, 2}}, {{{r.randint(0, 9)}}}, {{}} }};"]
    return [f'{p}String {ident()} = """', f"{p}    text {{ block }} {ident()}", f'{p}    """;']

for f in range(n_files):
    pkg = f"gen.p{f % 17}"
    d = os.path.join(out, *pkg.split("."))
    os.makedirs(d, exist_ok=True)
    cls = f"Gen{f}"
    L = [f"package {pkg};", "", "import java.util.Objects;", "import java.util.function.*;", "",
         f"/** Generated class {f}. */", f"public final class {cls} {{", ""]
    L += [f"    record R{i}(int a, String b) {{ R{i} {{ Objects.requireNonNull(b); }} }}" for i in range(r.randint(1, 3))]
    L += ["    sealed interface Shape permits Sq, Ci {}", "    record Sq(int s) implements Shape {}",
          "    record Ci(int r) implements Shape {}", ""]
    for m in range(r.randint(6, 14)):
        L.append(f"    /** Method {m}. */")
        L.append(f"    public int m{m}(IntUnaryOperator {ID[0]}0, Consumer<Object> {ID[1]}1) {{")
        for _ in range(r.randint(4, 12)):
            L += stmt(2)
        L.append(f"        Object o = new Object() {{ @Override public String toString() {{ return \"{cls}\"; }} }};")
        L.append(f"        return {r.randint(0, 9)};")
        L.append("    }")
        L.append("")
    L.append("}")
    with open(os.path.join(d, cls + ".java"), "w") as fh:
        fh.write("\n".join(L) + "\n")
