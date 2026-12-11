// Independent public-API reduction for owner review; not used by the fuzz generator.
use regex_syntax::hir::{ClassUnicode, ClassUnicodeRange as Range};
fn show(label: &str, c: &ClassUnicode) {
    let values: Vec<_> = c.iter().map(|r| (r.start() as u32, r.end() as u32)).collect();
    println!("{}: {:?}", label, values);
}
fn main() {
    let mut c = ClassUnicode::new([
        Range::new('\u{D7FF}', '\u{D7FF}'),
        Range::new('\u{E000}', '\u{E000}'),
    ]);
    show("initial", &c);
    c.negate();
    show("after negate", &c);
    let existing = c.ranges()[0];
    c.push(existing);
    show("after duplicate push", &c);
    c.negate();
    show("after second negate", &c);
}
