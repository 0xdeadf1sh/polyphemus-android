//! Read-only SQL and Starlark over tables the caller chose to load. No file, no network, no clock.

uniffi::setup_scaffolding!();

mod ffi;
mod script;
mod sql;

pub use script::RunOutput;
pub use sql::{Cell, Rows, Table};

use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

#[derive(Debug, thiserror::Error, PartialEq)]
pub enum SandboxError {
    /// The model's mistake; the text goes back to it verbatim.
    #[error("{0}")]
    Refused(String),
    #[error("too slow: stopped after {0} s")]
    Timeout(u64),
    #[error("could not load the data: {0}")]
    Load(String),
}

/// Ceilings on one call. The process it runs in is the real bound on memory.
#[derive(Clone, Copy, Debug)]
pub struct Limits {
    pub time: Duration,
    pub heap_bytes: usize,
    /// Rows a script's `sql()` may take at once; more is an error, never a silent cut.
    pub script_rows: usize,
    pub output_chars: usize,
}

impl Default for Limits {
    fn default() -> Self {
        Self { time: Duration::from_secs(10), heap_bytes: 128 << 20, script_rows: 50_000, output_chars: 4_000 }
    }
}

type Deadline = Arc<Mutex<Option<Instant>>>;

fn passed(deadline: &Deadline) -> bool {
    deadline.lock().map(|d| d.is_some_and(|at| Instant::now() >= at)).unwrap_or(true)
}

pub struct Sandbox {
    db: rusqlite::Connection,
    deadline: Deadline,
    limits: Limits,
}

impl Sandbox {
    /// Copies `tables` into a private in-memory database, then locks it to reading.
    pub fn new(tables: &[Table], limits: Limits) -> Result<Self, SandboxError> {
        let deadline = Deadline::default();
        let db = sql::open(tables, deadline.clone())?;
        Ok(Self { db, deadline, limits })
    }

    /// Replaces the copy with `tables`, reusing the rows they keep. An error leaves it unchanged.
    pub fn update(&mut self, tables: &[Table]) -> Result<(), SandboxError> {
        sql::update(&mut self.db, tables)
    }

    /// The first `max_rows` rows; [`Rows::more`] says whether others were left out.
    pub fn query(&self, text: &str, max_rows: usize) -> Result<Rows, SandboxError> {
        self.timed(|| sql::query(&self.db, text, max_rows))
    }

    pub fn run(&self, code: &str) -> Result<RunOutput, SandboxError> {
        self.timed(|| script::run(self, code))
    }

    fn timed<T>(&self, work: impl FnOnce() -> Result<T, SandboxError>) -> Result<T, SandboxError> {
        *self.deadline.lock().expect("deadline lock") = Some(Instant::now() + self.limits.time);
        let out = work();
        let late = passed(&self.deadline);
        *self.deadline.lock().expect("deadline lock") = None;
        match out {
            Err(_) if late => Err(SandboxError::Timeout(self.limits.time.as_secs())),
            other => other,
        }
    }
}
