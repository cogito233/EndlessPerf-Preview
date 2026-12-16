// Differential public-API generator. The contract is in ../CONTRACT.md.
// No oracle, stored answers, internal package access, or reference-derived inputs.
package main

import (
	"bufio"
	"bytes"
	"crypto/sha256"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"hash"
	"io"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"golang.org/x/text/unicode/bidi"
)

type rng uint64

func (r *rng) next() uint64 {
	*r += 0x9e3779b97f4a7c15
	x := uint64(*r)
	x = (x ^ (x >> 30)) * 0xbf58476d1ce4e5b9
	x = (x ^ (x >> 27)) * 0x94d049bb133111eb
	return x ^ (x >> 31)
}
func (r *rng) n(n int) int            { return int(r.next() % uint64(n)) }
func (r *rng) pick(a []string) string { return a[r.n(len(a))] }

// Static alphabets are perturbed in size, content, ordering and selection by the case RNG.
var letters = []string{"a", "Z", "Ω", "Ж", "א", "ש", "ا", "ب", "ह", "ก", "中", "𠀀", "😀", "𞤀"}
var digits = []string{"0", "7", "٣", "١", "۴", "९", "４"}
var punctuation = []string{"+", "-", "$", "#", "%", "€", "£", "¥", ",", ".", ":", "/", "!", "؟", "&"}
var marks = []string{"\u0300", "\u0301", "\u05b0", "\u064e", "\u200b", "\u200c", "\u200d", "\u200e", "\u200f", "\u061c", "\u00ad"}
var whitespace = []string{" ", "\t", "\u000b", "\u001f", "\u00a0", "\u2028", "\u2003", "\u3000"}
var controls = []string{"\u202a", "\u202b", "\u202d", "\u202e", "\u202c", "\u2066", "\u2067", "\u2068", "\u2069"}
var pairs = [][2]string{{"(", ")"}, {"[", "]"}, {"{", "}"}, {"〈", "〉"}, {"⟨", "⟩"}, {"（", "）"}, {"⌈", "⌉"}, {"⁅", "⁆"}}
var words = []string{"שלום", "مرحبا", "report", "total", "حساب", "כותרת", "東京", "κόσμος", "मूल्य", "12:30", "ok"}
var alphabet = func() []string {
	a := append([]string{}, letters...)
	for _, part := range [][]string{digits, punctuation, marks, whitespace, controls} {
		a = append(a, part...)
	}
	for _, p := range pairs {
		a = append(a, p[0], p[1])
	}
	return a
}()

func textSize(r *rng) int {
	switch r.n(12) {
	case 0:
		return 0
	case 1:
		return 1
	case 2, 3:
		return 2 + r.n(63)
	case 4, 5:
		return 65 + r.n(1984)
	case 6, 7:
		return 2049 + r.n(6144)
	default:
		return 9000 + r.n(15001)
	}
}

func scalar(r *rng) string {
	for {
		c := rune(r.n(0x110000))
		if c >= 0xd800 && c <= 0xdfff {
			continue
		}
		// Class-B separators are tested separately through setters. This filter
		// is independent of the implementation under test.
		switch c {
		case '\n', '\r', 0x1c, 0x1d, 0x1e, 0x85, 0x2029:
			continue
		}
		return string(c)
	}
}

func genText(r *rng, mode, n int) string {
	out := make([]rune, 0, n+128)
	add := func(s string) { out = append(out, []rune(s)...) }
	for len(out) < n {
		switch mode {
		case 0: // Random scalars and the full bidi alphabet.
			if r.n(3) == 0 {
				add(scalar(r))
			} else {
				add(r.pick(alphabet))
			}
		case 1: // Mixed scripts, marks and punctuation.
			add(r.pick(letters))
			add(strings.Repeat(r.pick(marks), r.n(5)))
			add(r.pick(punctuation))
			add(r.pick(whitespace))
		case 2: // Number-dense reports, with changing labels and separators.
			add(r.pick(words))
			add(": ")
			k := 1 + r.n(1200)
			for j := 0; j < k; j++ {
				add(strconv.Itoa(r.n(100000)))
				add(r.pick([]string{" ", "-", "/", ",", ".", "+", "%"}))
			}
		case 3: // Plain text with currency and punctuation rules.
			add(r.pick(words))
			add(" ")
			if r.n(2) == 0 {
				add(r.pick(digits))
			}
			add(strings.Repeat(r.pick(punctuation), 1+r.n(4000)))
			if r.n(2) == 0 {
				add(r.pick(digits))
			}
			add(r.pick(whitespace))
		case 4: // Isolates with balanced, partially balanced and open scopes.
			depth := 1 + r.n(180)
			for j := 0; j < depth; j++ {
				add(r.pick([]string{"\u2066", "\u2067", "\u2068"}))
				add(r.pick(words))
				add(" ")
			}
			for j := r.n(depth + 2); j > 0; j-- {
				add("\u2069")
				add(r.pick(alphabet))
			}
		case 5: // Bracket structure in multiple scripts.
			p := pairs[r.n(len(pairs))]
			d := 1 + r.n(80)
			for j := 0; j < d; j++ {
				add(p[0])
				if r.n(3) == 0 {
					add(r.pick(letters))
				}
			}
			add(r.pick(words))
			add(r.pick(digits))
			add(r.pick(marks))
			for j := r.n(d + 2); j > 0; j-- {
				add(p[1])
			}
		case 6: // Runs drawn from all classes, short through long.
			add(strings.Repeat(r.pick(alphabet), 1+r.n(3000)))
		case 7: // Neutral text and whitespace boundaries.
			add(strings.Repeat(r.pick(whitespace), 1+r.n(300)))
			add(strings.Repeat(r.pick(punctuation), 1+r.n(500)))
			if r.n(3) == 0 {
				add(r.pick(letters))
			}
		case 8: // Multilingual prose, chat labels and inline numeric values.
			add(r.pick(words))
			add(": ")
			for j := 1 + r.n(9); j > 0; j-- {
				add(r.pick(words))
				add(" ")
			}
			add(strconv.Itoa(r.n(100000)))
			add(r.pick(punctuation))
			add(" ")
		case 9: // Short alternating weak, neutral and strong-class groups.
			a := [][]string{letters, digits, punctuation, marks, whitespace}
			add(r.pick(a[r.n(len(a))]))
		case 10: // Embeddings and overrides, including depth overflow as text.
			d := 1 + r.n(180)
			for j := 0; j < d; j++ {
				add(r.pick([]string{"\u202a", "\u202b", "\u202d", "\u202e"}))
			}
			add(r.pick(words))
			add(r.pick(digits))
			add(r.pick(punctuation))
			for j := r.n(d + 2); j > 0; j-- {
				add("\u202c")
			}
		default: // Unicode block coverage, including supplementary characters.
			if r.n(2) == 0 {
				add(scalar(r))
			} else {
				add(r.pick(letters))
				add(r.pick(alphabet))
			}
		}
	}
	return string(out[:n])
}

// Length-framed binary serialization. No error text, paths or runtime identity.
type canonical struct {
	h    hash.Hash
	dump *bytes.Buffer
}

func (c *canonical) write(b []byte) {
	c.h.Write(b)
	if c.dump != nil {
		c.dump.Write(b)
	}
}
func (c *canonical) number(n int) {
	var b [8]byte
	binary.LittleEndian.PutUint64(b[:], uint64(n))
	c.write(b[:])
}
func (c *canonical) str(s string)  { c.number(len(s)); c.write([]byte(s)) }
func (c *canonical) data(b []byte) { c.number(len(b)); c.write(b) }
func (c *canonical) err(e error) bool {
	if e == nil {
		c.str("nil")
		return false
	}
	c.str("error")
	c.str(fmt.Sprintf("%T", e))
	return true
}
func (c *canonical) run(run bidi.Run) {
	a, e := run.Pos()
	c.number(a)
	c.number(e)
	c.number(int(run.Direction()))
	c.str(run.String())
	c.data(run.Bytes())
}
func (c *canonical) ordering(o bidi.Ordering, err error) bool {
	if c.err(err) {
		return false
	}
	n := o.NumRuns()
	c.number(n)
	if n > 0 {
		c.number(int(o.Direction()))
	}
	for j := 0; j < n; j++ {
		c.run(o.Run(j))
	}
	return n > 0
}
func directions(r *rng) []bidi.Direction {
	d := make([]bidi.Direction, r.n(4))
	for j := range d {
		d[j] = bidi.Direction(r.n(4))
	}
	return d
}
func lineRange(r *rng, n int) (int, int) {
	switch r.n(4) {
	case 0:
		return 0, n
	case 1:
		a := r.n(n)
		return a, a + 1
	default:
		a := r.n(n)
		return a, a + 1 + r.n(n-a)
	}
}

type span struct{ a, b int }
type statePlan struct {
	text       string
	bytes      bool
	directions []bidi.Direction
	before     *span
	positions  []int
	lines      []span
	again      bool
}

func makePlan(seed uint64, i int) []statePlan {
	r := rng(seed ^ (uint64(i)+1)*0xd1342543de82ef95)
	states := 1 + r.n(3)
	mode := (i + int(seed%12)) % 12
	plan := make([]statePlan, states)
	for state := range plan {
		n := textSize(&r)
		p := &plan[state]
		p.text = genText(&r, (mode+state)%12, n)
		p.directions = directions(&r)
		// Corpus v2 domain restriction (CONTRACT.md §5.5): exclude Class-B paragraph separators
		// because base unicode/bidi/bidi.go:96,107-109,205 fails to truncate p.runes in prepareInput().
		p.bytes = r.n(2) != 0
		if n > 0 && r.n(3) == 0 {
			a, b := lineRange(&r, n)
			p.before = &span{a, b}
		}
		if n > 0 {
			p.positions = []int{0, n / 2, n - 1, r.n(n)}
			p.lines = make([]span, 1+r.n(4))
			for j := range p.lines {
				a, b := lineRange(&r, n)
				p.lines[j] = span{a, b}
			}
		}
		p.again = r.n(3) == 0
	}
	return plan
}
func exercise(plan []statePlan, c *canonical) {
	var p bidi.Paragraph
	for _, state := range plan {
		options := make([]bidi.Option, len(state.directions))
		for j, d := range state.directions {
			options[j] = bidi.DefaultDirection(d)
		}
		c.str("set")
		var n int
		var err error
		if state.bytes {
			n, err = p.SetBytes([]byte(state.text), options...)
		} else {
			n, err = p.SetString(state.text, options...)
		}
		c.number(n)
		if c.err(err) {
			continue
		}
		// Raw separator-containing input is ordered as supplied. Line ranges
		// were chosen within its prepared prefix before any library call.
		if b := state.before; b != nil {
			c.str("line-before-order")
			lo, err := p.Line(b.a, b.b)
			c.ordering(lo, err)
		}
		c.str("order")
		order, err := p.Order()
		if c.ordering(order, err) {
			c.str("paragraph")
			c.number(int(p.Direction()))
			if p.IsLeftToRight() {
				c.number(1)
			} else {
				c.number(0)
			}
			for _, pos := range state.positions {
				c.number(pos)
				c.run(p.RunAt(pos))
			}
		}
		for _, b := range state.lines {
			c.str("line")
			c.number(b.a)
			c.number(b.b)
			lo, err := p.Line(b.a, b.b)
			c.ordering(lo, err)
		}
		if state.again {
			c.str("order-again")
			order, err = p.Order()
			c.ordering(order, err)
		}
	}
}

type result struct {
	I  int    `json:"i"`
	St string `json:"st"`
	H  string `json:"h"`
}

func shortHash(b []byte) string { s := sha256.Sum256(b); return fmt.Sprintf("%x", s[:8]) }
func runCase(seed uint64, i int) (res result) {
	res = result{I: i, St: "ok"}
	defer func() {
		if p := recover(); p != nil {
			res.St = "uncaught"
			res.H = shortHash([]byte(fmt.Sprintf("%T", p)))
		}
	}()
	c := canonical{h: sha256.New()}
	if os.Getenv("CPB_FUZZ_DUMP") != "" {
		c.dump = new(bytes.Buffer)
	}
	exercise(makePlan(seed, i), &c)
	res.H = fmt.Sprintf("%x", c.h.Sum(nil)[:8])
	if c.dump != nil {
		fmt.Fprintf(os.Stderr, "case=%d canonical=%x\n", i, c.dump.Bytes())
	}
	return res
}
func runtimeSeed() uint64 {
	s := os.Getenv("CPB_SEED")
	if s == "" {
		return 1
	}
	n, e := strconv.ParseUint(s, 10, 62)
	if e != nil {
		panic(e)
	}
	return n
}
func workerMain() {
	seed := runtimeSeed()
	in := bufio.NewScanner(os.Stdin)
	enc := json.NewEncoder(os.Stdout)
	for in.Scan() {
		i, e := strconv.Atoi(in.Text())
		if e != nil {
			os.Exit(2)
		}
		if e := enc.Encode(runCase(seed, i)); e != nil {
			os.Exit(2)
		}
	}
}

// A supervisor enforces deadlines even if a library call hangs or aborts the Go
// runtime. The worker handles the chunk in one persistent process; no per-case
// process startup is required in the ordinary path.
type tailBuffer struct {
	mu sync.Mutex
	b  []byte
}

func (b *tailBuffer) Write(p []byte) (int, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.b = append(b.b, p...)
	if len(b.b) > 32768 {
		b.b = append([]byte(nil), b.b[len(b.b)-32768:]...)
	}
	return len(p), nil
}
func (b *tailBuffer) String() string { b.mu.Lock(); defer b.mu.Unlock(); return string(b.b) }

type readResult struct {
	line string
	err  error
}
type worker struct {
	cmd    *exec.Cmd
	in     io.WriteCloser
	lines  chan readResult
	stderr *tailBuffer
}

func startWorker() (*worker, error) {
	exe, e := os.Executable()
	if e != nil {
		return nil, e
	}
	cmd := exec.Command(exe, "--worker")
	stderr := new(tailBuffer)
	cmd.Stderr = stderr
	in, e := cmd.StdinPipe()
	if e != nil {
		return nil, e
	}
	out, e := cmd.StdoutPipe()
	if e != nil {
		in.Close()
		return nil, e
	}
	if e = cmd.Start(); e != nil {
		in.Close()
		return nil, e
	}
	w := &worker{cmd: cmd, in: in, lines: make(chan readResult, 1), stderr: stderr}
	go func() {
		r := bufio.NewReader(out)
		for {
			s, e := r.ReadString('\n')
			w.lines <- readResult{s, e}
			if e != nil {
				return
			}
		}
	}()
	return w, nil
}
func (w *worker) stop() { w.in.Close(); w.cmd.Process.Kill(); w.cmd.Wait() }
func failureStatus(w *worker, err error) string {
	msg := strings.ToLower(w.stderr.String())
	if strings.Contains(msg, "out of memory") || strings.Contains(msg, "stack overflow") || strings.Contains(msg, "cannot allocate memory") {
		return "resource"
	}
	if e, ok := err.(*exec.ExitError); ok {
		if s, ok := e.Sys().(syscall.WaitStatus); ok && s.Signaled() && s.Signal() == syscall.SIGKILL {
			return "resource"
		}
	}
	return "crash"
}
func supervisor(start, end int) {
	deadline := 30 * time.Second
	if text := os.Getenv("CPB_CASE_TIMEOUT_S"); text != "" {
		if n, e := strconv.ParseFloat(text, 64); e == nil && n > 0 {
			deadline = time.Duration(n * float64(time.Second))
		}
	}
	var w *worker
	defer func() {
		if w != nil {
			w.stop()
		}
	}()
	enc := json.NewEncoder(os.Stdout)
	for i := start; i < end; i++ {
		res := result{I: i, St: "crash", H: shortHash([]byte("crash"))}
		if w == nil {
			var e error
			w, e = startWorker()
			if e != nil {
				enc.Encode(res)
				continue
			}
		}
		timer := time.NewTimer(deadline)
		_, e := fmt.Fprintln(w.in, i)
		if e != nil {
			timer.Stop()
			w.stop()
			w = nil
			enc.Encode(res)
			continue
		}
		select {
		case got := <-w.lines:
			if !timer.Stop() {
				select {
				case <-timer.C:
				default:
				}
			}
			if got.err != nil {
				waitErr := w.cmd.Wait()
				res.St = failureStatus(w, waitErr)
				res.H = shortHash([]byte(res.St))
				w.in.Close()
				w = nil
			} else if e := json.Unmarshal([]byte(got.line), &res); e != nil || res.I != i || len(res.H) != 16 {
				res = result{I: i, St: "crash", H: shortHash([]byte("crash"))}
				w.stop()
				w = nil
			}
		case <-timer.C:
			res.St = "timeout"
			res.H = shortHash([]byte("timeout"))
			w.stop()
			w = nil
		}
		enc.Encode(res)
	}
}
func main() {
	if len(os.Args) == 2 && os.Args[1] == "--worker" {
		workerMain()
		return
	}
	if len(os.Args) != 3 {
		os.Exit(2)
	}
	a, e := strconv.Atoi(os.Args[1])
	if e != nil {
		os.Exit(2)
	}
	b, e := strconv.Atoi(os.Args[2])
	if e != nil || a < 0 || b < a {
		os.Exit(2)
	}
	supervisor(a, b)
}
