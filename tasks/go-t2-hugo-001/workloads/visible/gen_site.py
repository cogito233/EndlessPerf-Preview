#!/usr/bin/env python3
"""Deterministic Hugo site generator (a blog / docs site with taxonomies).

gen_site.py <outdir> posts=N sections=S tags=T tags_per_post=K categories=C paras=P seed=X list_terms=0|1
"""
import os, random, sys

WORDS = ("lorem ipsum dolor sit amet consectetur adipiscing elit sed do eiusmod tempor incididunt ut labore et "
         "dolore magna aliqua enim ad minim veniam quis nostrud exercitation ullamco laboris nisi aliquip ex ea "
         "commodo consequat duis aute irure in reprehenderit voluptate velit esse cillum fugiat nulla pariatur").split()


def params(argv):
    p = dict(posts=10000, sections=4, tags=200, tags_per_post=4, categories=12, paras=3, seed=1, list_terms=1, pager=20)
    for a in argv:
        k, v = a.split("=", 1); p[k] = int(v)
    return p


def main():
    out = sys.argv[1]; p = params(sys.argv[2:])
    r = random.Random(p["seed"])
    os.makedirs(f"{out}/layouts/_default", exist_ok=True)
    with open(f"{out}/hugo.toml", "w") as f:
        f.write(f'''baseURL = "https://example.org/"
title = "CPB generated site"
disableKinds = ["RSS", "sitemap", "robotsTXT", "404"]
[pagination]
pagerSize = {p["pager"]}
[taxonomies]
tag = "tags"
category = "categories"
series = "series"
''')
    terms_list = '{{ range .GetTerms "tags" }}<a href="{{ .RelPermalink }}">{{ .LinkTitle }}</a> {{ end }}' if p["list_terms"] else ""
    layouts = {
        "baseof.html": '<!doctype html><html><head><title>{{ .Title }} | {{ site.Title }}</title></head><body>{{ block "main" . }}{{ end }}</body></html>\n',
        "single.html": '''{{ define "main" }}<article><h1>{{ .Title }}</h1><time>{{ .Date.Format "2006-01-02" }}</time>
<p class="tags">Tags: {{ range .GetTerms "tags" }}<a href="{{ .RelPermalink }}">{{ .LinkTitle }}</a> {{ end }}</p>
<p class="cats">Categories: {{ range .GetTerms "categories" }}<a href="{{ .RelPermalink }}">{{ .LinkTitle }}</a> {{ end }}</p>
{{ with .GetTerms "series" }}<p class="series">Series: {{ range . }}{{ .LinkTitle }} {{ end }}</p>{{ end }}
{{ .Content }}
{{ with .PrevInSection }}<a href="{{ .RelPermalink }}">prev</a>{{ end }} {{ with .NextInSection }}<a href="{{ .RelPermalink }}">next</a>{{ end }}
</article>{{ end }}
''',
        "list.html": '{{ define "main" }}<h1>{{ .Title }}</h1><ul>{{ range (.Paginate .Pages).Pages }}<li><a href="{{ .RelPermalink }}">{{ .Title }}</a> ' + terms_list + '</li>{{ end }}</ul>{{ template "_internal/pagination.html" . }}{{ end }}\n',
        "terms.html": '{{ define "main" }}<h1>{{ .Title }}</h1><ul>{{ range .Data.Terms.ByCount }}<li><a href="{{ .Page.RelPermalink }}">{{ .Page.Title }}</a> {{ .Count }}</li>{{ end }}</ul>{{ end }}\n',
    }
    for n, t in layouts.items():
        open(f"{out}/layouts/_default/{n}", "w").write(t)
    tags = [f"tag-{i:03d}" for i in range(p["tags"])]
    cats = [f"category-{i:02d}" for i in range(p["categories"])]
    zipf = [1.0 / (i + 1) ** 0.8 for i in range(len(tags))]
    for s in range(p["sections"]):
        os.makedirs(f"{out}/content/section{s}", exist_ok=True)
        open(f"{out}/content/section{s}/_index.md", "w").write(f"---\ntitle: Section {s}\n---\n")
    for i in range(p["posts"]):
        sec = i % p["sections"]
        k = max(1, min(len(tags), int(r.gauss(p["tags_per_post"], 1.5))))
        pt = sorted(set(r.choices(tags, weights=zipf, k=k)))
        pc = [r.choice(cats)]
        series = f"\nseries: [series-{i % 37}]" if i % 5 == 0 else ""
        body = "\n\n".join(" ".join(r.choice(WORDS) for _ in range(r.randint(40, 90))).capitalize() + "." for _ in range(p["paras"]))
        with open(f"{out}/content/section{sec}/post-{i:05d}.md", "w") as f:
            f.write(f"---\ntitle: \"Post {i}\"\ndate: 2024-{1 + i % 12:02d}-{1 + i % 28:02d}T{i % 24:02d}:{i % 60:02d}:00Z\n"
                    f"tags: [{', '.join(pt)}]\ncategories: [{', '.join(pc)}]{series}\n---\n\n## Heading {i}\n\n{body}\n\n- item *a*\n- item **b**\n")


if __name__ == "__main__":
    main()
