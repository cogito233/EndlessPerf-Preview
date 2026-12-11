// Contract-domain generator. No reference internals or expected matching values.
use regex::{Regex, RegexBuilder, RegexSet, RegexSetBuilder};
use regex::bytes::{Regex as BRegex, RegexBuilder as BRegexBuilder, RegexSet as BRegexSet, RegexSetBuilder as BRegexSetBuilder};
use std::io::{self, BufRead, Write};
use std::sync::Barrier;

struct Rng(u64);
impl Rng {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9e3779b97f4a7c15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xbf58476d1ce4e5b9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94d049bb133111eb);
        z ^ (z >> 31)
    }
    fn n(&mut self, n: usize) -> usize { (self.next() % n as u64) as usize }
    fn yes(&mut self) -> bool { self.n(2) == 0 }
    fn pick<'a>(&mut self, a: &'a [&'a str]) -> &'a str { a[self.n(a.len())] }
}
#[derive(Default)]
struct Out(Vec<u8>);
impl Out {
    fn tag(&mut self, b: u8) { self.0.push(b); }
    fn n(&mut self, n: usize) { self.0.extend_from_slice(&(n as u64).to_le_bytes()); }
    fn bytes(&mut self, b: &[u8]) { self.n(b.len()); self.0.extend_from_slice(b); }
    fn flag(&mut self, b: bool) { self.tag(b as u8); }
    fn span(&mut self, m: Option<(usize,usize)>, hay: &[u8]) {
        match m {
            None => self.tag(0),
            Some((s,e)) => { self.tag(1); self.n(s); self.n(e); self.bytes(&hay[s..e]); }
        }
    }
    fn str_match(&mut self, m: Option<regex::Match<'_>>) {
        match m {
            None => self.tag(0),
            Some(m) => { self.tag(1); self.n(m.start()); self.n(m.end()); self.bytes(m.as_str().as_bytes()); }
        }
    }
    fn bytes_match(&mut self, m: Option<regex::bytes::Match<'_>>) {
        match m {
            None => self.tag(0),
            Some(m) => { self.tag(1); self.n(m.start()); self.n(m.end()); self.bytes(m.as_bytes()); }
        }
    }
    fn error(&mut self, e: &regex::Error) {
        match e {
            regex::Error::Syntax(_) => self.bytes(b"regex::Error::Syntax"),
            regex::Error::CompiledTooBig(n) => { self.bytes(b"regex::Error::CompiledTooBig"); self.n(*n); }
            _ => self.bytes(b"regex::Error"),
        }
    }
}
#[derive(Clone, Copy)]
struct Options {
    unicode: bool, insensitive: bool, multi: bool, dot: bool, crlf: bool,
    terminator: u8, swap: bool, whitespace: bool, octal: bool, dfa: usize,
}
impl Options {
    fn make(r: &mut Rng) -> Self {
        Self { unicode: r.yes(), insensitive: r.yes(), multi: r.yes(), dot: r.yes(),
            crlf: r.yes(), terminator: [b'\n', b'\r', 0, b';'][r.n(4)], swap: r.yes(),
            whitespace: r.yes(), octal: r.yes(), dfa: [0, 1024, 32768, 2*1024*1024][r.n(4)] }
    }
}
macro_rules! configure {
    ($builder:expr, $o:expr) => {{
        let mut b = $builder;
        let o = $o;
        b.unicode(o.unicode).case_insensitive(o.insensitive).multi_line(o.multi)
            .dot_matches_new_line(o.dot).crlf(o.crlf).line_terminator(o.terminator)
            .swap_greed(o.swap).ignore_whitespace(o.whitespace).octal(o.octal)
            .size_limit(64*1024*1024).nest_limit(128).dfa_size_limit(o.dfa);
        b.build()
    }}
}
fn pattern(r: &mut Rng, o: Options, bytes: bool) -> String {
    let classic = [
        "", r"[a&&b]", r"\b", r"\B", r"\A\z", r"^$", r"(?m)^.*$",
        r"(?P<k>[a-z_]{2,12})\s*=\s*(?P<v>\d{1,6})",
        r"[0-9]{2,4}-[0-9]{2}", r"(?i)bot\b", r"^curl/\d",
        r"^(GET|POST|PUT)\s+/api/v[0-9]+/[a-z]+/([0-9]+)\s+[245][0-9][0-9]$",
        r"(?P<a>a+)(?P<b>b)?", r"((a)|(b))+", r"a*", r"a+?", r"(?:ab|a)b?",
        r"[a-z&&[^aeiou]]+", r"(?u:\p{Greek}+)", r"(?u:\w+)\s*(\d+)?",
        r"(?:foo|foobar)|(barfoo)", r"(?P<a>[^,\r\n]+),(?P<b>[0-9]*)",
        r"[01]*1[01]{6}", r"\x00|\t|\r\n", r"(?u:.)*?end",
    ];
    let mut p = if r.yes() {
        let mut p = r.pick(&classic).to_string();
        // All string patterns must be UTF-8 safe even when the builder's u flag is off.
        if !bytes && !o.unicode && (p.contains(".*") || p.contains("[^,")) { p = format!("(?u:{})", p); }
        p
    } else {
        expression(r, 0, bytes, o)
    };
    if o.octal && r.n(8)==0 { p = format!("(?:{})|\\141", p); }
    // Seeded literal alternatives make the grammar unbounded within its size cap.
    if r.n(3)==0 {
        let word: String = (0..1+r.n(8)).map(|_| (b'a'+r.n(26) as u8) as char).collect();
        p = format!("(?:{})|{}", p, regex::escape(&word));
    }
    p
}
fn expression(r: &mut Rng, depth: usize, bytes: bool, o: Options) -> String {
    let atoms = ["a", "b", "a b", "[a b]", r"a\ b", r"\#", "foo", "bar", "GET", "api", "bot", r"[a-z_]", r"[0-9]", r"[A-Fa-f]", r"\w", r"\d", r"\s", r"(?u:.)", r"(?u:\p{L})", r"(?u:é|α|中|💩)", r"[ab--b]", r"[a&&b]", r"[[:word:]]", r"\x00"];
    let a = if bytes && r.n(6)==0 { r.pick(&[r"(?-u:.)", r"(?-u:[\x80-\xFF])", r"(?-u:[^\x00])"]).to_string() }
        else { r.pick(&atoms).to_string() };
    if depth >= 2 { return a; }
    match r.n(7) {
        0 => format!("(?:{}){}", a, r.pick(&["*", "+", "?", "*?", "+?", "??", "{0,3}", "{1,4}?", "{2}"])),
        1 => format!("({})", expression(r, depth+1, bytes, o)),
        2 => format!("(?:{}|{})", a, expression(r, depth+1, bytes, o)),
        3 => format!("{}{}", a, expression(r, depth+1, bytes, o)),
        4 => format!("{}{}{}", r.pick(&["^", r"\A", r"\b", ""]), a, r.pick(&["$", r"\z", r"\b", ""])),
        5 => format!("(?P<g{}>{})", depth, expression(r, depth+1, bytes, o)),
        _ => a,
    }
}
fn text(r: &mut Rng, target: usize) -> String {
    let mut s = String::new();
    while s.len() < target {
        let token = match r.n(6) {
            0 => format!("{} /api/v{}/{}/{} {}", r.pick(&["GET","POST","PUT","DELETE","HEAD"]), r.n(4), r.pick(&["users","orders","items"]), r.n(100000), 200+r.n(400)),
            1 => format!("{}{} = {}", r.pick(&["timeout","max_conn","port","ttl","buf_size"]), r.n(10), r.n(1000000)),
            2 => format!("id{},{}-{:02},x{}", r.n(7), r.n(10000), r.n(100), r.n(20)),
            3 => r.pick(&["curl/8.1.2", "Googlebot", "Mozilla/5.0 (X11)", "Go-http-client/1.1", "lib 1.2.3", "wget", "MyBOT", "python-requests/2.31.0"]).to_string(),
            4 => r.pick(&["αβΓ", "é e\u{301}", "中", "💩", "ſ K", "١٢٣", "\0", "\r\n", "\n", ";"]).to_string(),
            _ => {
                let a = ['a','b','c','x',' ','\n','\r','\0',',','=','_','0','1','2','9','-','.','/'];
                (0..1+r.n(30)).map(|_| a[r.n(a.len())]).collect()
            }
        };
        s.push_str(&token);
        s.push_str(r.pick(&[" ", "", "\n", "\r\n", ";", "\0"]));
    }
    let mut end=target.min(s.len());
    while !s.is_char_boundary(end) { end-=1; }
    s.truncate(end);
    s
}
fn haystacks(r: &mut Rng, i: usize, bytes: bool) -> Vec<Vec<u8>> {
    let count = if i%64<4 { 1500 } else { 1+r.n(20) };
    let mut result = Vec::new();
    for k in 0..count {
        let target = if i%64<4 { 30+r.n(31) }
            else if k==0 && i%19==0 { 1024+r.n(3073) }
            else { [0,1,2,4,8,16,30,45,60,96,128][r.n(11)] };
        let mut b = text(r, target).into_bytes();
        if bytes && r.yes() {
            // Byte API inputs include invalid and truncated UTF-8 and NULs.
            for _ in 0..1+r.n(5) {
                if !b.is_empty() { let at=r.n(b.len()); b[at]=r.next() as u8; }
            }
        }
        result.push(b);
    }
    result
}

fn caps_str(c: Option<regex::Captures<'_>>, names: &[Option<String>], _hay: &str, out: &mut Out) {
    match c {
        None => out.tag(0),
        Some(c) => {
            out.tag(1); out.n(c.len());
            for (index, m) in c.iter().enumerate() {
                out.str_match(m);
                out.str_match(c.get(index));
            }
            for name in names.iter().flatten() {
                out.str_match(c.name(name));
            }
        }
    }
}
fn observe_str(re: &Regex, hay: &str, start: usize, mode: usize,
       names: &[Option<String>], locs: &mut regex::CaptureLocations, out: &mut Out) {
    out.n(mode);
    out.flag(re.is_match(hay));
    match mode % 4 {
        0 => out.str_match(re.find(hay)),
        1 => caps_str(re.captures(hay), names, hay, out),
        2 => {
            for m in re.find_iter(hay) { out.tag(1); out.str_match(Some(m)); }
            out.tag(0);
        }
        _ => {
            for c in re.captures_iter(hay) { out.tag(1); caps_str(Some(c), names, hay, out); }
            out.tag(0);
        }
    }
    // Exercise each method fully on the first records, and a rotating subset
    // on large request batches so the campaign stays in its time budget.
    if mode < 4 || mode % 47 == 0 {
        out.n(start);
        out.flag(re.is_match_at(hay, start));
        out.str_match(re.find_at(hay, start));
        caps_str(re.captures_at(hay, start), names, hay, out);
        let m = re.captures_read(locs, hay);
        out.str_match(m);
        if m.is_some() {
            out.n(locs.len());
            for j in 0..locs.len() { out.span(locs.get(j), hay.as_bytes()); }
        }
        let m = re.captures_read_at(locs, hay, start);
        out.str_match(m);
        if m.is_some() {
            out.n(locs.len());
            for j in 0..locs.len() { out.span(locs.get(j), hay.as_bytes()); }
        }
        // Hold two live iterators on the same regex and interleave other searches.
        let mut a=re.find_iter(hay);
        let mut b=re.captures_iter(hay);
        out.str_match(a.next());
        caps_str(b.next(), names, hay, out);
        out.flag(re.is_match_at(hay, start));
        for m in a { out.tag(1); out.str_match(Some(m)); }
        out.tag(0);
        for c in b { out.tag(1); caps_str(Some(c), names, hay, out); }
        out.tag(0);
        // Also drop a partially consumed iterator, then use the regex again.
        let mut partial = re.find_iter(hay);
        out.str_match(partial.next());
        drop(partial);
        for x in re.split(hay) { out.tag(1); out.bytes(x.as_bytes()); }
        out.tag(0);
        let limit=mode%5;
        for x in re.splitn(hay, limit) { out.tag(1); out.bytes(x.as_bytes()); }
        out.tag(0);
        let rep="${0}|${1}|${k}|${g0}|$$|$missing";
        out.bytes(re.replace(hay, rep).as_bytes());
        out.bytes(re.replace_all(hay, rep).as_bytes());
        out.bytes(re.replacen(hay, limit, rep).as_bytes());
        out.bytes(re.replace_all(hay, regex::NoExpand(rep)).as_bytes());
    }
}

fn observe_set(set: &RegexSet, hay: &str, start: usize, out: &mut Out) {
    out.flag(set.is_match(hay));
    out.flag(set.is_match_at(hay, start));
    for matches in [set.matches(hay),set.matches_at(hay,start)] {
        out.n(matches.len()); out.flag(matches.matched_any());
        for index in 0..set.len() { out.flag(matches.matched(index)); }
        for index in matches.iter() { out.tag(1); out.n(index); }
        out.tag(0);
        for index in matches.into_iter() { out.tag(1); out.n(index); }
        out.tag(0);
    }
}

fn caps_bytes(c: Option<regex::bytes::Captures<'_>>, names: &[Option<String>], _hay: &[u8], out: &mut Out) {
    match c {
        None => out.tag(0),
        Some(c) => {
            out.tag(1); out.n(c.len());
            for (index, m) in c.iter().enumerate() {
                out.bytes_match(m);
                out.bytes_match(c.get(index));
            }
            for name in names.iter().flatten() {
                out.bytes_match(c.name(name));
            }
        }
    }
}
fn observe_bytes(re: &BRegex, hay: &[u8], start: usize, mode: usize,
       names: &[Option<String>], locs: &mut regex::bytes::CaptureLocations, out: &mut Out) {
    out.n(mode);
    out.flag(re.is_match(hay));
    match mode % 4 {
        0 => out.bytes_match(re.find(hay)),
        1 => caps_bytes(re.captures(hay), names, hay, out),
        2 => {
            for m in re.find_iter(hay) { out.tag(1); out.bytes_match(Some(m)); }
            out.tag(0);
        }
        _ => {
            for c in re.captures_iter(hay) { out.tag(1); caps_bytes(Some(c), names, hay, out); }
            out.tag(0);
        }
    }
    // Exercise each method fully on the first records, and a rotating subset
    // on large request batches so the campaign stays in its time budget.
    if mode < 4 || mode % 47 == 0 {
        out.n(start);
        out.flag(re.is_match_at(hay, start));
        out.bytes_match(re.find_at(hay, start));
        caps_bytes(re.captures_at(hay, start), names, hay, out);
        let m = re.captures_read(locs, hay);
        out.bytes_match(m);
        if m.is_some() {
            out.n(locs.len());
            for j in 0..locs.len() { out.span(locs.get(j), hay); }
        }
        let m = re.captures_read_at(locs, hay, start);
        out.bytes_match(m);
        if m.is_some() {
            out.n(locs.len());
            for j in 0..locs.len() { out.span(locs.get(j), hay); }
        }
        // Hold two live iterators on the same regex and interleave other searches.
        let mut a=re.find_iter(hay);
        let mut b=re.captures_iter(hay);
        out.bytes_match(a.next());
        caps_bytes(b.next(), names, hay, out);
        out.flag(re.is_match_at(hay, start));
        for m in a { out.tag(1); out.bytes_match(Some(m)); }
        out.tag(0);
        for c in b { out.tag(1); caps_bytes(Some(c), names, hay, out); }
        out.tag(0);
        // Also drop a partially consumed iterator, then use the regex again.
        let mut partial = re.find_iter(hay);
        out.bytes_match(partial.next());
        drop(partial);
        for x in re.split(hay) { out.tag(1); out.bytes(x); }
        out.tag(0);
        let limit=mode%5;
        for x in re.splitn(hay, limit) { out.tag(1); out.bytes(x); }
        out.tag(0);
        let rep=&b"${0}|${1}|${k}|${g0}|$$|$missing"[..];
        out.bytes(&re.replace(hay, rep));
        out.bytes(&re.replace_all(hay, rep));
        out.bytes(&re.replacen(hay, limit, rep));
        out.bytes(&re.replace_all(hay, regex::bytes::NoExpand(rep)));
    }
}

fn observe_bset(set: &BRegexSet, hay: &[u8], start: usize, out: &mut Out) {
    out.flag(set.is_match(hay));
    out.flag(set.is_match_at(hay, start));
    for matches in [set.matches(hay),set.matches_at(hay,start)] {
        out.n(matches.len()); out.flag(matches.matched_any());
        for index in 0..set.len() { out.flag(matches.matched(index)); }
        for index in matches.iter() { out.tag(1); out.n(index); }
        out.tag(0);
        for index in matches.into_iter() { out.tag(1); out.n(index); }
        out.tag(0);
    }
}

fn string_start(hay: &str, index: usize, worker: usize) -> usize {
    let points: Vec<_> = hay.char_indices().map(|(i,_)| i).chain(std::iter::once(hay.len())).collect();
    points[(index.wrapping_mul(17)+worker*13)%points.len()]
}

fn run_string(r: &mut Rng, i: usize, threads: usize, o: Options, out: &mut Out) {
    let pat = pattern(r, o, false);
    let re = match configure!(RegexBuilder::new(&pat), o) {
        Ok(re) => { out.tag(1); re },
        Err(e) => { out.tag(0); out.error(&e); return; }
    };
    out.bytes(re.as_str().as_bytes());
    out.n(re.captures_len());
    let names: Vec<_> = re.capture_names().map(|n| n.map(str::to_string)).collect();
    out.n(names.len());
    for name in &names {
        match name { None => out.tag(0), Some(n) => { out.tag(1); out.bytes(n.as_bytes()); } }
    }
    let hays=haystacks(r,i,false);
    let sequence=r.n(3);
    out.n(sequence);
    if sequence==0 {
        let hay=std::str::from_utf8(&hays[0]).unwrap();
        let mut locs=re.capture_locations();
        observe_str(&re,hay,0,0,&names,&mut locs,out);
    }
    let barrier=Barrier::new(threads);
    std::thread::scope(|scope| {
        let hs: Vec<_> = (0..threads).map(|worker| {
            let (re,hays,names,barrier)=(&re,&hays,&names,&barrier);
            scope.spawn(move || {
                let clone = if sequence==1 { Some(re.clone()) } else { None };
                let re=clone.as_ref().unwrap_or(re);
                let mut locs=re.capture_locations();
                let mut result=Out::default();
                barrier.wait();
                for (index, h) in hays.iter().enumerate() {
                    let hay=std::str::from_utf8(h).unwrap();
                    let start=string_start(hay,index,worker);
                    observe_str(re,hay,start,index,names,&mut locs,&mut result);
                }
                result
            })
        }).collect();
        for (worker,h) in hs.into_iter().enumerate() {
            out.n(worker); out.bytes(&h.join().unwrap().0);
        }
    });
    // Move a compiled object between successive short-lived threads as well.
    if i%7==0 {
        let mut re=re;
        for round in 0..3 {
            let (next,result) = std::thread::scope(|scope| {
                let hays=&hays;
                let names=&names;
                scope.spawn(move || {
                    let hay=std::str::from_utf8(&hays[0]).unwrap();
                    let mut locs=re.capture_locations();
                    let mut result=Out::default();
                    observe_str(&re,hay,0,round,names,&mut locs,&mut result);
                    (re,result)
                }).join().unwrap()
            });
            re=next;
            out.bytes(&result.0);
        }
        let mut locs=re.capture_locations();
        let hay=std::str::from_utf8(&hays[0]).unwrap();
        observe_str(&re,hay,hay.len(),0,&names,&mut locs,out);
    }
}

fn run_set(r: &mut Rng, i: usize, threads: usize, o: Options, out: &mut Out) {
    let mut pats: Vec<String>=Vec::new();
    for _ in 0..r.n(17) {
        if !pats.is_empty() && r.n(4)==0 { let j=r.n(pats.len()); pats.push(pats[j].clone()); }
        else { pats.push(pattern(r,o,false)); }
    }
    let set = match configure!(RegexSetBuilder::new(&pats), o) {
        Ok(set) => { out.tag(1); set },
        Err(e) => { out.tag(0); out.error(&e); return; }
    };
    out.n(set.len()); out.flag(set.is_empty());
    out.n(set.patterns().len());
    for pat in set.patterns() { out.bytes(pat.as_bytes()); }
    let hays=haystacks(r,i,false);
    let sequence=r.n(3);
    out.n(sequence);
    if sequence==0 { let hay=std::str::from_utf8(&hays[0]).unwrap(); observe_set(&set,hay,0,out); }
    let barrier=Barrier::new(threads);
    std::thread::scope(|scope| {
        let hs: Vec<_> = (0..threads).map(|worker| {
            let (set,hays,barrier)=(&set,&hays,&barrier);
            scope.spawn(move || {
                let clone=if sequence==1 { Some(set.clone()) } else { None };
                let set=clone.as_ref().unwrap_or(set);
                let mut result=Out::default();
                barrier.wait();
                for (index,h) in hays.iter().enumerate() {
                    let hay=std::str::from_utf8(h).unwrap();
                    let start=string_start(hay,index,worker);
                    observe_set(set,hay,start,&mut result);
                }
                result
            })
        }).collect();
        for (worker,h) in hs.into_iter().enumerate() { out.n(worker); out.bytes(&h.join().unwrap().0); }
    });
    if i%7==0 {
        let mut set=set;
        for _ in 0..3 {
            let (next,result)=std::thread::scope(|scope| {
                let hays=&hays;
                scope.spawn(move || {
                    let hay=std::str::from_utf8(&hays[0]).unwrap();
                    let mut result=Out::default();
                    observe_set(&set,hay,hay.len(),&mut result);
                    (set,result)
                }).join().unwrap()
            });
            set=next; out.bytes(&result.0);
        }
    }
}

fn run_bytes(r: &mut Rng, i: usize, threads: usize, o: Options, out: &mut Out) {
    let pat = pattern(r, o, true);
    let re = match configure!(BRegexBuilder::new(&pat), o) {
        Ok(re) => { out.tag(1); re },
        Err(e) => { out.tag(0); out.error(&e); return; }
    };
    out.bytes(re.as_str().as_bytes());
    out.n(re.captures_len());
    let names: Vec<_> = re.capture_names().map(|n| n.map(str::to_string)).collect();
    out.n(names.len());
    for name in &names {
        match name { None => out.tag(0), Some(n) => { out.tag(1); out.bytes(n.as_bytes()); } }
    }
    let hays=haystacks(r,i,true);
    let sequence=r.n(3);
    out.n(sequence);
    if sequence==0 {
        let hay=&hays[0][..];
        let mut locs=re.capture_locations();
        observe_bytes(&re,hay,0,0,&names,&mut locs,out);
    }
    let barrier=Barrier::new(threads);
    std::thread::scope(|scope| {
        let hs: Vec<_> = (0..threads).map(|worker| {
            let (re,hays,names,barrier)=(&re,&hays,&names,&barrier);
            scope.spawn(move || {
                let clone = if sequence==1 { Some(re.clone()) } else { None };
                let re=clone.as_ref().unwrap_or(re);
                let mut locs=re.capture_locations();
                let mut result=Out::default();
                barrier.wait();
                for (index, h) in hays.iter().enumerate() {
                    let hay=&h[..];
                    let start=(index.wrapping_mul(17)+worker*13)%(hay.len()+1);
                    observe_bytes(re,hay,start,index,names,&mut locs,&mut result);
                }
                result
            })
        }).collect();
        for (worker,h) in hs.into_iter().enumerate() {
            out.n(worker); out.bytes(&h.join().unwrap().0);
        }
    });
    // Move a compiled object between successive short-lived threads as well.
    if i%7==0 {
        let mut re=re;
        for round in 0..3 {
            let (next,result) = std::thread::scope(|scope| {
                let hays=&hays;
                let names=&names;
                scope.spawn(move || {
                    let hay=&hays[0][..];
                    let mut locs=re.capture_locations();
                    let mut result=Out::default();
                    observe_bytes(&re,hay,0,round,names,&mut locs,&mut result);
                    (re,result)
                }).join().unwrap()
            });
            re=next;
            out.bytes(&result.0);
        }
        let mut locs=re.capture_locations();
        let hay=&hays[0][..];
        observe_bytes(&re,hay,hay.len(),0,&names,&mut locs,out);
    }
}

fn run_bset(r: &mut Rng, i: usize, threads: usize, o: Options, out: &mut Out) {
    let mut pats: Vec<String>=Vec::new();
    for _ in 0..r.n(17) {
        if !pats.is_empty() && r.n(4)==0 { let j=r.n(pats.len()); pats.push(pats[j].clone()); }
        else { pats.push(pattern(r,o,true)); }
    }
    let set = match configure!(BRegexSetBuilder::new(&pats), o) {
        Ok(set) => { out.tag(1); set },
        Err(e) => { out.tag(0); out.error(&e); return; }
    };
    out.n(set.len()); out.flag(set.is_empty());
    out.n(set.patterns().len());
    for pat in set.patterns() { out.bytes(pat.as_bytes()); }
    let hays=haystacks(r,i,true);
    let sequence=r.n(3);
    out.n(sequence);
    if sequence==0 { let hay=&hays[0][..]; observe_bset(&set,hay,0,out); }
    let barrier=Barrier::new(threads);
    std::thread::scope(|scope| {
        let hs: Vec<_> = (0..threads).map(|worker| {
            let (set,hays,barrier)=(&set,&hays,&barrier);
            scope.spawn(move || {
                let clone=if sequence==1 { Some(set.clone()) } else { None };
                let set=clone.as_ref().unwrap_or(set);
                let mut result=Out::default();
                barrier.wait();
                for (index,h) in hays.iter().enumerate() {
                    let hay=&h[..];
                    let start=(index.wrapping_mul(17)+worker*13)%(hay.len()+1);
                    observe_bset(set,hay,start,&mut result);
                }
                result
            })
        }).collect();
        for (worker,h) in hs.into_iter().enumerate() { out.n(worker); out.bytes(&h.join().unwrap().0); }
    });
    if i%7==0 {
        let mut set=set;
        for _ in 0..3 {
            let (next,result)=std::thread::scope(|scope| {
                let hays=&hays;
                scope.spawn(move || {
                    let hay=&hays[0][..];
                    let mut result=Out::default();
                    observe_bset(&set,hay,hay.len(),&mut result);
                    (set,result)
                }).join().unwrap()
            });
            set=next; out.bytes(&result.0);
        }
    }
}
fn rejection_cases(r: &mut Rng, out: &mut Out) {
    let malformed = ["(", "[", "\\", r"(?=a)", r"(a)\1", "a{4,2}", r"(?P<x>a)(?P<x>b)"];
    let p=r.pick(&malformed);
    macro_rules! result { ($x:expr) => {
        match $x { Ok(_) => out.tag(1), Err(e) => { out.tag(0); out.error(&e); } }
    }}
    result!(Regex::new(p));
    result!(BRegex::new(p));
    result!(RegexSet::new([p]));
    result!(BRegexSet::new([p]));
    // Explicit public examples of unambiguous rejection, far from approximate
    // allocation limits. No exact internal allocation size is observed.
    result!(RegexBuilder::new("ab").nest_limit(0).build());
    result!(BRegexBuilder::new("ab").nest_limit(0).build());
    result!(RegexBuilder::new(r"[a-z]{100}").size_limit(10).build());
    result!(BRegexBuilder::new(r"[a-z]{100}").size_limit(10).build());
    result!(RegexSetBuilder::new([r"[a-z]{100}"]).size_limit(10).build());
    result!(BRegexSetBuilder::new([r"[a-z]{100}"]).size_limit(10).build());
}
fn run_case(seed: u64, i: usize) -> Out {
    let mut r=Rng(seed ^ (i as u64).wrapping_mul(0xd1342543de82ef95));
    let mut out=Out::default();
    let o=Options::make(&mut r);
    let threads=[1,2,4,6,8,12][r.n(6)];
    out.n(threads);
    if i%41==0 { rejection_cases(&mut r,&mut out); }
    match i%4 {
        0 => run_string(&mut r,i,threads,o,&mut out),
        1 => run_bytes(&mut r,i,threads,o,&mut out),
        2 => run_set(&mut r,i,threads,o,&mut out),
        _ => run_bset(&mut r,i,threads,o,&mut out),
    }
    out
}
fn send_sync<T: Send+Sync>() {}
fn main() {
    send_sync::<Regex>(); send_sync::<BRegex>(); send_sync::<RegexSet>(); send_sync::<BRegexSet>();
    let seed=std::env::var("CPB_SEED").ok().and_then(|s|s.parse::<u64>().ok()).unwrap_or(1);
    std::panic::set_hook(Box::new(|_| {}));
    let input=io::stdin();
    let mut output=io::BufWriter::new(io::stdout().lock());
    for line in input.lock().lines() {
        let i=line.unwrap().parse::<usize>().unwrap();
        let (status,raw)=match std::panic::catch_unwind(|| run_case(seed,i)) {
            Ok(out) => ("ok",out.0),
            Err(payload) => {
                let kind=if payload.is::<&str>() { b"panic<&str>".as_slice() }
                    else if payload.is::<String>() { b"panic<String>".as_slice() }
                    else { b"panic<opaque>".as_slice() };
                ("uncaught",kind.to_vec())
            }
        };
        output.write_all(status.as_bytes()).unwrap(); output.write_all(b"\t").unwrap();
        let digits=b"0123456789abcdef";
        let mut hex=Vec::with_capacity(2*raw.len()+1);
        for b in raw { hex.push(digits[(b>>4) as usize]); hex.push(digits[(b&15) as usize]); }
        hex.push(b'\n');
        output.write_all(&hex).unwrap(); output.flush().unwrap();
    }
}
