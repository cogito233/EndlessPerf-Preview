//! Public CSV contract observations, generated independently of any candidate patch.
use std::io::{self, Read, Write, Cursor};
use csv::{ByteRecord, StringRecord, Reader, ReaderBuilder, Position, Trim, Terminator, ErrorKind};

struct Rng(u64);
impl Rng {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9e3779b97f4a7c15);
        mix(self.0)
    }
    fn n(&mut self, n: usize) -> usize { (self.next() % n as u64) as usize }
}
fn mix(mut n: u64) -> u64 {
    n = (n ^ (n >> 30)).wrapping_mul(0xbf58476d1ce4e5b9);
    n = (n ^ (n >> 27)).wrapping_mul(0x94d049bb133111eb);
    n ^ (n >> 31)
}
#[derive(Default)]
struct Canon(Vec<u8>);
impl Canon {
    fn n(&mut self, n: u64) { self.0.extend_from_slice(&n.to_le_bytes()); }
    fn b(&mut self, b: &[u8]) { self.n(b.len() as u64); self.0.extend_from_slice(b); }
    fn tag(&mut self, s: &str) { self.b(s.as_bytes()); }
    fn pos(&mut self, p: Option<&Position>) {
        match p {
            None => self.n(0),
            Some(p) => { self.n(1); self.n(p.byte()); self.n(p.line()); self.n(p.record()); }
        }
    }
    fn rec(&mut self, r: &ByteRecord) {
        self.n(r.len() as u64);
        for f in r.iter() { self.b(f); }
        self.pos(r.position());
    }
    fn err(&mut self, e: &csv::Error) {
        self.tag("csv::Error");
        self.n(e.is_io_error() as u64);
        self.pos(e.position());
        match e.kind() {
            ErrorKind::Io(e) => { self.tag("Io"); self.tag(&format!("{:?}", e.kind())); }
            ErrorKind::Utf8 { err, .. } => { self.tag("Utf8"); self.n(err.field() as u64); self.n(err.valid_up_to() as u64); }
            ErrorKind::UnequalLengths { expected_len, len, .. } => { self.tag("UnequalLengths"); self.n(*expected_len); self.n(*len); }
            ErrorKind::Seek => self.tag("Seek"),
            ErrorKind::Serialize(_) => self.tag("Serialize"),
            ErrorKind::Deserialize { .. } => self.tag("Deserialize"),
            _ => self.tag("OtherErrorKind"),
        }
    }
    fn byte_result(&mut self, r: &csv::Result<ByteRecord>) {
        match r { Ok(r) => { self.tag("ok"); self.rec(r); }, Err(e) => { self.tag("err"); self.err(e); } }
    }
    fn str_result(&mut self, r: &csv::Result<StringRecord>) {
        match r { Ok(r) => { self.tag("ok"); self.rec(r.as_byte_record()); }, Err(e) => { self.tag("err"); self.err(e); } }
    }
}

#[derive(Clone)]
struct Config {
    delimiter: u8, term: Option<u8>, quote: u8, escape: Option<u8>,
    double: bool, quoting: bool, comment: bool, headers: bool, flexible: bool,
    trim: u8, capacity: usize, ascii: bool, header_mode: usize,
}
impl Config {
    fn builder(&self) -> ReaderBuilder {
        let mut b = ReaderBuilder::new();
        b.delimiter(self.delimiter).has_headers(self.headers).flexible(self.flexible)
            .quote(self.quote).escape(self.escape).double_quote(self.double)
            .quoting(self.quoting).comment(if self.comment { Some(b'#') } else { None })
            .trim(match self.trim { 0 => Trim::None, 1 => Trim::Headers, 2 => Trim::Fields, _ => Trim::All })
            .buffer_capacity(self.capacity);
        if let Some(t) = self.term { b.terminator(Terminator::Any(t)); }
        if self.ascii { b.ascii(); }
        b
    }
}
fn config(rng: &mut Rng, i: u64) -> Config {
    // Corpus v2 domain restriction (CONTRACT.md Out of contract §4):
    // Exclude non-\n/CRLF record terminators (CR, $, ASCII-RS 0x1e) because base
    // csv-core/src/reader.rs:667-688,1260-1273 fails to increment self.line inside
    // scan_and_copy and couples Position::line() to unused ByteRecord buffer capacity.
    let ascii = false;
    let quoting = rng.n(5) != 0;
    let double = rng.n(2) == 0;
    Config {
        delimiter: if i % 16 == 13 { 0x1f } else { [b',', b'\t', b';', b'|'][rng.n(4)] },
        term: [None, Some(b'\n')][rng.n(2)],
        quote: [b'"', b'\''][rng.n(2)],
        escape: if !double || rng.n(3) == 0 { Some(b'\\') } else { None },
        double, quoting, comment: rng.n(2) == 0,
        headers: rng.n(2) == 0, flexible: rng.n(3) != 0,
        trim: if i % 16 == 5 { 0 } else { rng.n(4) as u8 },
        capacity: [1, 2, 3, 7, 31, 64, 1024, 8192, 65536][rng.n(9)],
        ascii, header_mode: rng.n(6),
    }
}
const TOKENS: &[&[u8]] = &[
    b"", b"abc", b"012345", b" ", b"\t", b"\r", b"\n", b",", b";", b"|", b"$", b"\"", b"'", b"\\",
    "café".as_bytes(), "日本語".as_bytes(), "😀".as_bytes(), "\u{2003}".as_bytes(), "\u{a0}".as_bytes(),
    b"\0", b"\x1f", b"\x1e",
];
fn field(rng: &mut Rng, c: &Config, long: usize, invalid: bool) -> Vec<u8> {
    let target = if long != 0 { long } else { rng.n(5) * rng.n(9) };
    let mut f = Vec::new();
    while f.len() < target {
        let t = TOKENS[rng.n(TOKENS.len())];
        // Quotes need escaping only when quoting is enabled; unquoted data must
        // not contain structural separators, but can contain ordinary quotes.
        if !c.quoting && t.iter().any(|&b| b == c.delimiter || b == c.term.unwrap_or(b'\n') ||
                                    (c.term.is_none() && b == b'\r') || b == b'#') { continue; }
        f.extend_from_slice(t);
    }
    if invalid { f.extend_from_slice(&[0xff, 0xc3, 0x28]); }
    f
}
fn encoded(out: &mut Vec<u8>, c: &Config, f: &[u8]) {
    if !c.quoting { out.extend_from_slice(f); return; }
    out.push(c.quote);
    for &b in f {
        if Some(b) == c.escape || b == c.quote {
            if b == c.quote && c.double { out.push(c.quote); }
            else if let Some(e) = c.escape { out.push(e); }
        }
        out.push(b);
    }
    out.push(c.quote);
}
fn end_row(out: &mut Vec<u8>, c: &Config, rng: &mut Rng) {
    match c.term {
        Some(t) => out.push(t),
        None => out.extend_from_slice([&b"\n"[..], &b"\r\n"[..], &b"\r"[..]][rng.n(3)]),
    }
}
fn generate(rng: &mut Rng, c: &Config, i: u64) -> Vec<u8> {
    let kind = i % 16;
    let rows = match kind {
        0 => 0, 1 => rng.n(7), 2 => 1 + rng.n(80),
        3 => 1 + rng.n(20), 4 => 24000 + rng.n(6001), 5 => 24000 + rng.n(6001),
        6 => 100 + rng.n(500), _ => 10 + rng.n(300),
    };
    let k = 1 + rng.n(12);
    let long_at = if rows > 0 { rng.n(rows.min(9)) } else { 0 };
    let long2 = if rows > 0 { rows / 2 } else { 0 };
    let mut out = Vec::new();
    for row in 0..rows {
        if c.comment && row % 13 == 7 {
            out.extend_from_slice(format!("#note-{:x}", rng.next()).as_bytes());
            // Comment lines are physical lines (the API calls them lines).
            out.push(b'\n');
        }
        let nf = if kind == 8 || (c.flexible && rng.n(5) == 0) { 1 + rng.n(16) } else { k };
        for col in 0..nf {
            if col > 0 { out.push(c.delimiter); }
            let is_long = matches!(kind, 3 | 5 | 6 | 7 | 10 | 11 | 12 | 15) &&
                          ((row == long_at && col == 0) || (row == long2 && col + 1 == nf && kind == 6));
            let len = if is_long { 20_000 + rng.n(180_001) } else { 0 };
            let invalid = (kind == 7 && row > long_at && row % 7 == 0 && col == nf / 2) ||
                          (kind == 10 && row == 0 && col == nf / 2);
            let f = field(rng, c, len, invalid);
            encoded(&mut out, c, &f);
        }
        end_row(&mut out, c, rng);
    }
    // Empty input and an un-terminated final record are both valid API inputs.
    if rows > 0 && rng.n(3) == 0 {
        if out.ends_with(b"\r\n") { out.truncate(out.len() - 2); }
        else { out.pop(); }
    }
    out
}

fn headers<R: Read>(r: &mut Reader<R>, w: &mut Canon) {
    w.tag("byte_headers");
    match r.byte_headers() { Ok(h) => { w.tag("ok"); w.rec(h); }, Err(e) => { w.tag("err"); w.err(&e); } }
    w.tag("headers");
    match r.headers() { Ok(h) => { w.tag("ok"); w.rec(h.as_byte_record()); }, Err(e) => { w.tag("err"); w.err(&e); } }
}
fn setup<R: Read>(r: &mut Reader<R>, c: &Config, w: &mut Canon, nonce: &str) {
    if c.header_mode == 1 || c.header_mode == 2 {
        if c.header_mode == 1 { r.set_headers(StringRecord::from(vec![nonce, " h ", ""])); }
        else { r.set_byte_headers(ByteRecord::from(vec![nonce.as_bytes(), b"\xff ", b""])); }
    }
    if c.header_mode <= 3 { headers(r, w); }
    state(r, w);
}
fn state<R: Read>(r: &Reader<R>, w: &mut Canon) {
    w.tag("state"); w.pos(Some(r.position())); w.n(r.is_done() as u64); w.n(r.has_headers() as u64);
}
fn byte_views(r: &ByteRecord, w: &mut Canon) {
    w.n(r.is_empty() as u64); w.b(r.as_slice());
    for j in 0..=r.len() {
        match r.get(j) { Some(f) => { w.n(1); w.b(f); w.b(&r[j]); }, None => w.n(0) }
        match r.range(j) { Some(a) => { w.n(1); w.n(a.start as u64); w.n(a.end as u64); w.b(&r.as_slice()[a]); }, None => w.n(0) }
    }
    for f in r.iter().rev() { w.b(f); }
}
fn byte_mutations(r: &ByteRecord, w: &mut Canon, nonce: &str) {
    w.tag("byte_mutations"); byte_views(r, w);
    let mut copy = r.clone();
    w.n((copy == *r) as u64);
    copy.set_position(None); w.n((copy == *r) as u64);
    copy.push_field(nonce.as_bytes()); w.rec(&copy);
    copy.truncate(r.len() / 2); w.rec(&copy);
    copy.push_field(b"\t extra \r\n"); copy.trim(); w.rec(&copy);
    copy.clear(); w.rec(&copy);
    copy.push_field(b""); copy.push_field(nonce.as_bytes()); w.rec(&copy);
    match StringRecord::from_byte_record(r.clone()) {
        Ok(s) => { w.tag("valid"); w.rec(s.as_byte_record()); }
        Err(e) => { w.tag("invalid"); w.n(e.utf8_error().field() as u64); w.n(e.utf8_error().valid_up_to() as u64); w.rec(&e.into_byte_record()); }
    }
    let loss = StringRecord::from_byte_record_lossy(r.clone());
    w.rec(loss.as_byte_record());
}
fn str_mutations(r: &StringRecord, w: &mut Canon, nonce: &str) {
    w.tag("str_mutations");
    w.n(r.is_empty() as u64); w.b(r.as_slice().as_bytes());
    for j in 0..=r.len() {
        match r.get(j) { Some(f) => { w.n(1); w.b(f.as_bytes()); w.b(r[j].as_bytes()); }, None => w.n(0) }
        match r.range(j) { Some(a) => { w.n(1); w.n(a.start as u64); w.n(a.end as u64); w.b(r.as_slice()[a].as_bytes()); }, None => w.n(0) }
    }
    for f in r.iter().rev() { w.b(f.as_bytes()); }
    let mut s = r.clone();
    w.n((s == *r) as u64); s.set_position(None); w.n((s == *r) as u64);
    s.push_field(nonce); w.rec(s.as_byte_record());
    s.truncate(r.len() / 2); s.push_field("\u{2003} extra \u{a0}"); s.trim(); w.rec(s.as_byte_record());
    s.clear(); w.rec(s.as_byte_record()); s.push_field(""); s.push_field(nonce); w.rec(s.as_byte_record());
    let b = r.clone().into_byte_record(); w.rec(&b);
}
fn sample(n: usize) -> bool { n < 3 || n.is_power_of_two() }

fn byte_mode<R: Read>(r: Reader<R>, mode: usize, w: &mut Canon, nonce: &str) {
    let mut saved = Vec::new();
    let mut count = 0;
    let mut r = r;
    if mode == 0 {
        let mut it = r.byte_records();
        while let Some(result) = it.next() {
            w.byte_result(&result);
            if let Ok(rec) = result { if sample(count) { saved.push(rec); } }
            count += 1;
        }
        w.n(it.next().is_none() as u64); state(it.reader(), w);
    } else if mode == 1 {
        let mut it = r.into_byte_records();
        while let Some(result) = it.next() {
            w.byte_result(&result);
            if let Ok(rec) = result { if sample(count) { saved.push(rec); } }
            count += 1;
        }
        w.n(it.next().is_none() as u64); state(it.reader(), w); r = it.into_reader();
    } else {
        let mut rec = ByteRecord::with_capacity(1, 1);
        loop {
            match r.read_byte_record(&mut rec) {
                Ok(true) => { w.tag("ok"); w.rec(&rec); if sample(count) { saved.push(rec.clone()); } }
                Ok(false) => { w.tag("eof"); w.pos(rec.position()); break; }
                Err(e) => { w.tag("err"); w.err(&e); w.pos(rec.position()); }
            }
            count += 1;
        }
        match r.read_byte_record(&mut rec) {
            Ok(ok) => { w.tag("repeat_eof"); w.n(ok as u64); if ok { w.rec(&rec); } },
            Err(e) => { w.tag("repeat_error"); w.err(&e); }
        }
        w.pos(rec.position());
    }
    w.n(count as u64); state(&r, w); headers(&mut r, w);
    drop(r);
    for rec in saved { w.tag("retained"); w.rec(&rec); byte_mutations(&rec, w, nonce); }
}
fn str_mode<R: Read>(r: Reader<R>, mode: usize, w: &mut Canon, nonce: &str) {
    let mut saved = Vec::new();
    let mut count = 0;
    let mut r = r;
    if mode == 0 {
        let mut it = r.records();
        while let Some(result) = it.next() {
            w.str_result(&result);
            if let Ok(rec) = result { if sample(count) { saved.push(rec); } }
            count += 1;
        }
        w.n(it.next().is_none() as u64); state(it.reader(), w);
    } else if mode == 1 {
        let mut it = r.into_records();
        while let Some(result) = it.next() {
            w.str_result(&result);
            if let Ok(rec) = result { if sample(count) { saved.push(rec); } }
            count += 1;
        }
        w.n(it.next().is_none() as u64); state(it.reader(), w); r = it.into_reader();
    } else {
        let mut rec = StringRecord::with_capacity(1, 1);
        loop {
            match r.read_record(&mut rec) {
                Ok(true) => { w.tag("ok"); w.rec(rec.as_byte_record()); if sample(count) { saved.push(rec.clone()); } }
                Ok(false) => { w.tag("eof"); w.pos(rec.position()); break; }
                Err(e) => { w.tag("err"); w.err(&e); w.pos(rec.position()); }
            }
            count += 1;
        }
        match r.read_record(&mut rec) {
            Ok(ok) => { w.tag("repeat_eof"); w.n(ok as u64); if ok { w.rec(rec.as_byte_record()); } },
            Err(e) => { w.tag("repeat_error"); w.err(&e); }
        }
        w.pos(rec.position());
    }
    w.n(count as u64); state(&r, w); headers(&mut r, w);
    drop(r);
    for rec in saved { w.tag("retained"); w.rec(rec.as_byte_record()); str_mutations(&rec, w, nonce); }
}

struct Chunked<'a> { data: &'a [u8], at: usize, chunk: usize, fail_at: Option<usize>, kind: io::ErrorKind }
impl Read for Chunked<'_> {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        if self.fail_at.map_or(false, |at| self.at >= at) { return Err(io::Error::new(self.kind, "generated I/O error")); }
        let n = out.len().min(self.chunk).min(self.data.len() - self.at)
            .min(self.fail_at.unwrap_or(self.data.len()).saturating_sub(self.at));
        out[..n].copy_from_slice(&self.data[self.at..self.at+n]); self.at += n; Ok(n)
    }
}
fn mixed(data: &[u8], c: &Config, rng: &mut Rng, w: &mut Canon, nonce: &str) {
    w.tag("mixed_seek_sequence");
    let mut r = c.builder().from_reader(Cursor::new(data));
    headers(&mut r, w);
    let mut saved_pos = Vec::new();
    for step in 0..(8 + rng.n(40)) {
        let op = rng.n(6);
        if op == 0 {
            let mut it = r.records();
            if let Some(x) = it.next() {
                if let Ok(ref rec) = x { saved_pos.extend(rec.position().cloned()); }
                w.str_result(&x);
            } else { w.tag("end"); }
            state(it.reader(), w);
            // The mutable accessor is a documented way to inspect/adjust state.
            if step % 5 == 0 { headers(it.reader_mut(), w); }
        } else if op == 1 {
            let mut it = r.into_byte_records();
            if let Some(x) = it.next() {
                if let Ok(ref rec) = x { saved_pos.extend(rec.position().cloned()); }
                w.byte_result(&x);
            } else { w.tag("end"); }
            state(it.reader(), w); headers(it.reader_mut(), w); r = it.into_reader();
        } else if op == 2 {
            let mut rec = ByteRecord::new();
            match r.read_byte_record(&mut rec) {
                Ok(ok) => { w.n(ok as u64); if ok { w.rec(&rec); saved_pos.extend(rec.position().cloned()); } else { w.pos(rec.position()); } }
                Err(e) => { w.err(&e); w.pos(rec.position()); }
            }
        } else if op == 3 {
            r.set_headers(StringRecord::from(vec![nonce, "new", "header"])); headers(&mut r, w);
        } else if op == 4 {
            r.set_byte_headers(ByteRecord::from(vec![nonce.as_bytes(), b"\xff", b"h"])); headers(&mut r, w);
        } else if !saved_pos.is_empty() {
            let p = saved_pos[rng.n(saved_pos.len())].clone();
            w.tag("seek"); w.pos(Some(&p));
            match r.seek(p) { Ok(()) => w.tag("ok"), Err(e) => w.err(&e) }
        }
        state(&r, w);
    }
    // Exhaust the same reader, then seek back to a public record position.
    if !saved_pos.is_empty() {
        for x in r.byte_records() { w.byte_result(&x); }
        state(&r, w);
        let p = saved_pos[rng.n(saved_pos.len())].clone();
        w.tag("seek_after_eof"); w.pos(Some(&p));
        match r.seek(p) { Ok(()) => w.tag("ok"), Err(e) => w.err(&e) }
        state(&r, w);
        let mut it = r.into_records();
        headers(it.reader_mut(), w);
        for _ in 0..3 {
            match it.next() { Some(x) => w.str_result(&x), None => w.tag("end") }
        }
        state(it.reader(), w);
    }
}
fn case(seed: u64, i: u64) -> Vec<u8> {
    let mut rng = Rng(mix(seed) ^ mix(i.wrapping_add(0x1729)));
    let c = config(&mut rng, i);
    let data = generate(&mut rng, &c, i);
    let nonce = format!("case-{:016x}", rng.next());
    let mut w = Canon::default();
    for mode in 0..3 {
        w.tag("byte_mode"); w.n(mode as u64);
        let mut r = c.builder().from_reader(data.as_slice());
        setup(&mut r, &c, &mut w, &nonce);
        byte_mode(r, mode, &mut w, &nonce);
        w.tag("string_mode"); w.n(mode as u64);
        let mut r = c.builder().from_reader(data.as_slice());
        setup(&mut r, &c, &mut w, &nonce);
        str_mode(r, mode, &mut w, &nonce);
    }
    mixed(&data, &c, &mut rng, &mut w, &nonce);
    if i % 16 == 9 || i % 16 == 7 || i % 16 == 2 {
        let fail_at = if i % 16 == 9 { Some(rng.n(data.len().max(1))) } else { None };
        let kinds = [io::ErrorKind::Other, io::ErrorKind::UnexpectedEof, io::ErrorKind::PermissionDenied];
        let kind = kinds[rng.n(kinds.len())];
        for strings in [false, true] {
            let source = Chunked { data: &data, at: 0, chunk: 1 + rng.n(71), fail_at, kind };
            let mut r = c.builder().from_reader(source);
            setup(&mut r, &c, &mut w, &nonce);
            if strings { str_mode(r, 1, &mut w, &nonce); } else { byte_mode(r, 1, &mut w, &nonce); }
        }
    }
    w.0
}
fn main() {
    std::panic::set_hook(Box::new(|_| {}));
    let args: Vec<_> = std::env::args().collect();
    let start: u64 = args[1].parse().unwrap();
    let end: u64 = args[2].parse().unwrap();
    let seed = std::env::var("CPB_SEED").unwrap_or_else(|_| "1".to_owned()).parse().unwrap();
    let out = io::stdout();
    let mut out = io::BufWriter::new(out.lock());
    for i in start..end {
        let (st, observations) = match std::panic::catch_unwind(|| case(seed, i)) {
            Ok(v) => ("ok", v),
            Err(e) => {
                let class = if e.is::<String>() { "rust_panic:String" } else if e.is::<&str>() { "rust_panic:&str" } else { "rust_panic:Any" };
                ("uncaught", class.as_bytes().to_vec())
            }
        };
        writeln!(out, "{} {} {}", i, st, observations.len()).unwrap();
        out.write_all(&observations).unwrap(); out.flush().unwrap();
    }
}
