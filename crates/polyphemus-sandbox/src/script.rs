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
    let refused = |e: starlark::Error| SandboxError::Refused(short(&e));
    let dialect = Dialect { enable_load: false, enable_f_strings: true, ..Dialect::Extended };
    let ast = AstModule::parse("script", without_imports(code), &dialect).map_err(refused)?;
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

/// The message and its line, without the source snippet the model already wrote.
fn short(e: &starlark::Error) -> String {
    let what = e.without_diagnostic().to_string();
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
