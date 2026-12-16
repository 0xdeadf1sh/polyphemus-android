use crate::{passed, sql, Cell, Sandbox, SandboxError};
use starlark::any::ProvidesStaticType;
use starlark::environment::{Globals, GlobalsBuilder, LibraryExtension, Module};
use starlark::eval::Evaluator;
use starlark::starlark_module;
use starlark::syntax::{AstModule, Dialect};
use starlark::values::dict::AllocDict;
use starlark::values::float::UnpackFloat;
use starlark::values::list::AllocList;
use starlark::values::list_or_tuple::UnpackListOrTuple;
use starlark::values::{Heap, Value};
use starlark::PrintHandler;
use std::cell::RefCell;

#[derive(Clone, Debug, PartialEq)]
pub struct RunOutput {
    /// What was printed, then the last expression's value.
    pub text: String,
    pub cut: bool,
}

const MAX_TICKS: u64 = 20_000_000;

#[derive(ProvidesStaticType)]
struct Host<'a> {
    sandbox: &'a Sandbox,
}

struct Printed {
    text: RefCell<String>,
    cut: RefCell<bool>,
    max: usize,
}

impl Printed {
    fn add(&self, line: &str) {
        let mut text = self.text.borrow_mut();
        let room = self.max.saturating_sub(text.chars().count());
        if line.chars().count() > room {
            text.extend(line.chars().take(room));
            *self.cut.borrow_mut() = true;
        } else if room > 0 {
            text.push_str(line);
            text.push('\n');
        }
    }
}

impl PrintHandler for Printed {
    fn println(&self, text: &str) -> starlark::Result<()> {
        self.add(text);
        Ok(())
    }
}

pub fn run(sandbox: &Sandbox, code: &str) -> Result<RunOutput, SandboxError> {
    let code = listed_generators(&plain_formats(&without_imports(code)));
    let refused = |e: starlark::Error| SandboxError::Refused(short(&code, &e));
    let dialect = Dialect { enable_load: false, enable_f_strings: true, ..Dialect::Extended };
    let ast = AstModule::parse("script", code.clone(), &dialect).map_err(refused)?;
    let printed = Printed { text: RefCell::default(), cut: RefCell::new(false), max: sandbox.limits.output_chars };
    let host = Host { sandbox };
    let globals = globals();
    Module::with_temp_heap(|module| {
        let mut eval = Evaluator::new(&module);
        eval.extra = Some(&host);
        eval.set_print_handler(&printed);
        eval.set_check_cancelled(Box::new(|| passed(&sandbox.deadline)));
        let limited = eval
            .set_max_heap_size(sandbox.limits.heap_bytes)
            .and_then(|()| eval.set_max_tick_count(MAX_TICKS))
            .and_then(|()| eval.set_max_callstack_size(64));
        limited.map_err(|e| SandboxError::Load(e.to_string()))?;
        let last = eval.eval_module(ast, &globals).map_err(refused)?;
        if !last.is_none() {
            printed.add(&last.to_str());
        }
        Ok(())
    })?;
    let text = printed.text.into_inner().trim_end().to_owned();
    if text.is_empty() {
        return Err(SandboxError::Refused("the script printed nothing; print() the answer".into()));
    }
    Ok(RunOutput { text, cut: printed.cut.into_inner() })
}

/// Python habits: the modules a model reaches for are already here, so the import line is blanked.
fn without_imports(code: &str) -> String {
    let known = ["import math", "import statistics", "from math import", "from statistics import"];
    code.lines().map(|l| if known.iter().any(|k| l.trim().starts_with(k)) { "" } else { l }).collect::<Vec<_>>().join("\n")
}

/// `f"{x:.1f}"` becomes `f"{round(x, 1)}"`; any other format is dropped, the value stays.
fn plain_formats(code: &str) -> String {
    let chars: Vec<char> = code.chars().collect();
    let mut out = String::with_capacity(code.len());
    let mut i = 0;
    while i < chars.len() {
        let c = chars[i];
        if c == '#' {
            let end = line_end(&chars, i);
            out.extend(&chars[i..end]);
            i = end;
        } else if c == '"' || c == '\'' {
            let end = (string_end(&chars, i, c) + 1).min(chars.len());
            let text: String = chars[i..end].iter().collect();
            let formatted = i > 0 && matches!(chars[i - 1], 'f' | 'F') && !word_char(i.checked_sub(2).and_then(|p| chars.get(p)));
            out.push_str(&if formatted { plain_fields(&text) } else { text });
            i = end;
        } else {
            out.push(c);
            i += 1;
        }
    }
    out
}

/// The `{}` fields of one f-string.
fn plain_fields(text: &str) -> String {
    let chars: Vec<char> = text.chars().collect();
    let mut out = String::with_capacity(text.len());
    let mut i = 0;
    while i < chars.len() {
        if chars[i] != '{' || chars.get(i + 1) == Some(&'{') {
            let n = if chars[i] == '{' { 2 } else { 1 };
            out.extend(&chars[i..(i + n).min(chars.len())]);
            i += n;
            continue;
        }
        let Some(end) = chars[i..].iter().position(|c| *c == '}').map(|n| i + n) else {
            out.extend(&chars[i..]);
            break;
        };
        let mut depth = 0;
        let colon = (i + 1..end).find(|&k| {
            depth += i32::from(matches!(chars[k], '[' | '(')) - i32::from(matches!(chars[k], ']' | ')'));
            chars[k] == ':' && depth == 0
        });
        let value = listed_generators(&chars[i + 1..colon.unwrap_or(end)].iter().collect::<String>());
        let spec: String = colon.map(|k| chars[k + 1..end].iter().collect()).unwrap_or_default();
        let digits = spec.split('.').nth(1).map(|d| d.trim_end_matches(['f', 'g', '%'])).and_then(|d| d.parse::<u32>().ok());
        match digits {
            Some(d) => out.push_str(&format!("{{round({value}, {d})}}")),
            None => out.push_str(&format!("{{{value}}}")),
        }
        i = end + 1;
    }
    out
}

fn word_char(c: Option<&char>) -> bool {
    c.is_some_and(|c| c.is_alphanumeric() || *c == '_')
}

/// Starlark has no generator expressions: `sum(x for x in xs)` becomes `sum([x for x in xs])`.
fn listed_generators(code: &str) -> String {
    let chars: Vec<char> = code.chars().collect();
    let mut open: Vec<(char, usize, bool)> = Vec::new();
    let mut marks: Vec<(usize, char)> = Vec::new();
    let mut i = 0;
    while i < chars.len() {
        match chars[i] {
            '#' => i = line_end(&chars, i),
            q @ ('"' | '\'') => i = string_end(&chars, i, q),
            c @ ('(' | '[' | '{') => open.push((c, i, false)),
            ')' | ']' | '}' => {
                if let Some(('(', at, true)) = open.pop() {
                    marks.push((at + 1, '['));
                    marks.push((i, ']'));
                }
            }
            'f' if word_at(&chars, i, "for") => {
                // Only the innermost bracket owns this `for`; one at statement level has none.
                if let Some(top) = open.last_mut() {
                    top.2 = true;
                }
            }
            _ => {}
        }
        i += 1;
    }
    marks.sort_by_key(|m| m.0);
    let mut out = String::with_capacity(code.len() + marks.len());
    let mut next = marks.into_iter().peekable();
    for (at, c) in chars.iter().enumerate() {
        while let Some((_, m)) = next.next_if(|m| m.0 == at) {
            out.push(m);
        }
        out.push(*c);
    }
    out
}

fn word_at(chars: &[char], i: usize, word: &str) -> bool {
    let n = word.chars().count();
    chars[i..].iter().take(n).copied().eq(word.chars())
        && !word_char(i.checked_sub(1).and_then(|p| chars.get(p)))
        && !word_char(chars.get(i + n))
}

fn line_end(chars: &[char], from: usize) -> usize {
    chars[from..].iter().position(|c| *c == '\n').map_or(chars.len(), |n| from + n)
}

/// The index of the closing quote, single or triple.
fn string_end(chars: &[char], from: usize, q: char) -> usize {
    let triple = chars.get(from + 1) == Some(&q) && chars.get(from + 2) == Some(&q);
    let mut i = from + if triple { 3 } else { 1 };
    while i < chars.len() {
        match chars[i] {
            '\\' => i += 1,
            c if c == q && !triple => return i,
            c if c == q && chars.get(i + 1) == Some(&q) && chars.get(i + 2) == Some(&q) => return i + 2,
            _ => {}
        }
        i += 1;
    }
    chars.len()
}

/// What to write instead, for the mistakes a model trained on Python makes most.
fn hint(code_line: &str, what: &str) -> &'static str {
    let line = code_line.trim_start();
    let absent = ["`datetime`", "`timedelta`", "`pd`", "`np`", "`statistics`"].iter().any(|m| what.contains(m));
    if line.starts_with("import ") || line.starts_with("from ") || absent {
        "There is no import. ts is text: compare it as text, or use date(ts) and strftime() in the SQL."
    } else if what.contains("Expected `int`, but got `string") {
        "sql() returns a list of dicts. Take a column with [r['name'] for r in rows]."
    } else if ["while ", "try:", "class ", "with "].iter().any(|k| line.starts_with(k)) {
        "Use only def, for, if and lists."
    } else {
        ""
    }
}

/// The message and its line, without the source snippet the model already wrote.
fn short(code: &str, e: &starlark::Error) -> String {
    let what = e.without_diagnostic().to_string();
    let at = e.span().map(|s| s.resolve_span().begin.line);
    let help = hint(at.and_then(|n| code.lines().nth(n)).unwrap_or(""), &what);
    let what = if help.is_empty() { what } else { format!("{}. {help}", what.trim_end_matches('.')) };
    match e.span() {
        Some(at) => format!("line {}: {what}", at.resolve_span().begin.line + 1),
        None => what,
    }
}

fn globals() -> Globals {
    let mut b = GlobalsBuilder::extended_by(&[
        LibraryExtension::Print,
        LibraryExtension::Map,
        LibraryExtension::Filter,
        LibraryExtension::SetType,
    ]);
    host_functions(&mut b);
    number_functions(&mut b);
    b.namespace("math", number_functions);
    b.namespace("statistics", number_functions);
    b.build()
}

fn value<'v>(heap: Heap<'v>, c: Cell) -> Value<'v> {
    match c {
        Cell::Null => Value::new_none(),
        Cell::Int(i) => heap.alloc(i),
        Cell::Real(r) => heap.alloc(r),
        Cell::Text(t) => heap.alloc(t),
    }
}

fn numbers(xs: UnpackListOrTuple<UnpackFloat>) -> anyhow::Result<Vec<f64>> {
    anyhow::ensure!(!xs.items.is_empty(), "the list is empty");
    Ok(xs.items.into_iter().map(|x| x.0).collect())
}

fn average(xs: &[f64]) -> f64 {
    xs.iter().sum::<f64>() / xs.len() as f64
}

#[starlark_module]
fn host_functions(b: &mut GlobalsBuilder) {
    /// Every row as a dict, keyed by column name.
    fn sql<'v>(query: &str, eval: &mut Evaluator<'v, '_, '_>) -> anyhow::Result<Value<'v>> {
        let host = eval.extra.and_then(|x| x.downcast_ref::<Host>()).expect("host is set before eval");
        let max = host.sandbox.limits.script_rows;
        let found = sql::query(&host.sandbox.db, query, max)?;
        anyhow::ensure!(!found.more, "more than {max} rows; aggregate in SQL");
        let heap = eval.heap();
        let rows: Vec<Value<'v>> = found
            .rows
            .into_iter()
            .map(|r| heap.alloc(AllocDict(found.columns.iter().map(String::as_str).zip(r.into_iter().map(|c| value(heap, c))))))
            .collect();
        Ok(heap.alloc(AllocList(rows)))
    }
}

#[starlark_module]
fn number_functions(b: &mut GlobalsBuilder) {
    fn sum(xs: UnpackListOrTuple<UnpackFloat>) -> anyhow::Result<f64> {
        Ok(xs.items.into_iter().map(|x| x.0).sum())
    }

    fn mean(xs: UnpackListOrTuple<UnpackFloat>) -> anyhow::Result<f64> {
        Ok(average(&numbers(xs)?))
    }

    fn median(xs: UnpackListOrTuple<UnpackFloat>) -> anyhow::Result<f64> {
        let mut v = numbers(xs)?;
        v.sort_by(f64::total_cmp);
        let mid = v.len() / 2;
        Ok(if v.len() % 2 == 1 { v[mid] } else { (v[mid - 1] + v[mid]) / 2.0 })
    }

    /// Sample standard deviation, as Python's `statistics.stdev`.
    fn stdev(xs: UnpackListOrTuple<UnpackFloat>) -> anyhow::Result<f64> {
        let v = numbers(xs)?;
        anyhow::ensure!(v.len() > 1, "stdev needs two values");
        let m = average(&v);
        Ok((v.iter().map(|x| (x - m).powi(2)).sum::<f64>() / (v.len() - 1) as f64).sqrt())
    }

    /// Pearson's r.
    fn correlation(
        xs: UnpackListOrTuple<UnpackFloat>,
        ys: UnpackListOrTuple<UnpackFloat>,
    ) -> anyhow::Result<f64> {
        let (x, y) = (numbers(xs)?, numbers(ys)?);
        anyhow::ensure!(x.len() == y.len(), "the lists differ in length");
        let (mx, my) = (average(&x), average(&y));
        let dot = |a: &[f64], ma: f64, b: &[f64], mb: f64| -> f64 {
            a.iter().zip(b).map(|(p, q)| (p - ma) * (q - mb)).sum()
        };
        let spread = (dot(&x, mx, &x, mx) * dot(&y, my, &y, my)).sqrt();
        anyhow::ensure!(spread > 0.0, "one list never changes");
        Ok(dot(&x, mx, &y, my) / spread)
    }

    fn sqrt(x: UnpackFloat) -> anyhow::Result<f64> {
        anyhow::ensure!(x.0 >= 0.0, "sqrt of a negative number");
        Ok(x.0.sqrt())
    }

    fn exp(x: UnpackFloat) -> anyhow::Result<f64> {
        Ok(x.0.exp())
    }

    fn log(x: UnpackFloat) -> anyhow::Result<f64> {
        anyhow::ensure!(x.0 > 0.0, "log of a number that is not positive");
        Ok(x.0.ln())
    }

    fn round(x: UnpackFloat, #[starlark(default = 0)] digits: i32) -> anyhow::Result<f64> {
        let scale = 10f64.powi(digits.clamp(-9, 9));
        Ok((x.0 * scale).round() / scale)
    }
}
