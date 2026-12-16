use crate::{passed, Deadline, SandboxError};
use rusqlite::hooks::{AuthAction, AuthContext, Authorization};
use rusqlite::limits::Limit;
use rusqlite::types::{ToSqlOutput, Value, ValueRef};
use rusqlite::{params_from_iter, Connection, ToSql};

#[derive(Clone, Debug, PartialEq)]
pub enum Cell {
    Null,
    Int(i64),
    Real(f64),
    Text(String),
}

impl ToSql for Cell {
    fn to_sql(&self) -> rusqlite::Result<ToSqlOutput<'_>> {
        Ok(match self {
            Cell::Null => ToSqlOutput::Owned(Value::Null),
            Cell::Int(v) => ToSqlOutput::Owned(Value::Integer(*v)),
            Cell::Real(v) => ToSqlOutput::Owned(Value::Real(*v)),
            Cell::Text(v) => ToSqlOutput::Borrowed(ValueRef::Text(v.as_bytes())),
        })
    }
}

impl From<ValueRef<'_>> for Cell {
    fn from(v: ValueRef<'_>) -> Self {
        match v {
            ValueRef::Null => Cell::Null,
            ValueRef::Integer(i) => Cell::Int(i),
            ValueRef::Real(r) => Cell::Real(r),
            ValueRef::Text(t) => Cell::Text(String::from_utf8_lossy(t).into_owned()),
            ValueRef::Blob(b) => Cell::Text(format!("<{} bytes>", b.len())),
        }
    }
}

#[derive(Clone, Debug)]
pub struct Table {
    pub name: String,
    pub columns: Vec<String>,
    pub rows: Vec<Vec<Cell>>,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Rows {
    pub columns: Vec<String>,
    pub rows: Vec<Vec<Cell>>,
    pub more: bool,
}

/// SQLite asks between this many virtual-machine steps whether to stop.
const STEPS_PER_CHECK: i32 = 5_000;

pub fn open(tables: &[Table], deadline: Deadline) -> Result<Connection, SandboxError> {
    let load = |e: rusqlite::Error| SandboxError::Load(e.to_string());
    let mut db = Connection::open_in_memory().map_err(load)?;
    let tx = db.transaction().map_err(load)?;
    for t in tables {
        if !plain(&t.name) || t.columns.is_empty() || !t.columns.iter().all(|c| plain(c)) {
            return Err(SandboxError::Load(format!("bad table {}", t.name)));
        }
        tx.execute_batch(&format!("CREATE TABLE {} ({})", t.name, t.columns.join(", "))).map_err(load)?;
        let marks = vec!["?"; t.columns.len()].join(", ");
        let mut insert = tx.prepare(&format!("INSERT INTO {} VALUES ({marks})", t.name)).map_err(load)?;
        for row in &t.rows {
            insert.execute(params_from_iter(row)).map_err(load)?;
        }
        drop(insert);
        if t.columns.iter().any(|c| c == "ts") {
            tx.execute_batch(&format!("CREATE INDEX {0}_ts ON {0} (ts)", t.name)).map_err(load)?;
        }
    }
    tx.commit().map_err(load)?;
    // For the whole process, which holds nothing but this; set before the authorizer bars PRAGMA.
    db.query_row(&format!("PRAGMA hard_heap_limit = {SQL_HEAP}"), [], |_| Ok(())).map_err(load)?;
    // A large sort counts against that limit instead of looking for a disk.
    db.execute_batch("PRAGMA temp_store = MEMORY").map_err(load)?;
    db.set_limit(Limit::SQLITE_LIMIT_LENGTH, 1 << 20).map_err(load)?;
    db.set_limit(Limit::SQLITE_LIMIT_SQL_LENGTH, 16 << 10).map_err(load)?;
    db.set_limit(Limit::SQLITE_LIMIT_ATTACHED, 0).map_err(load)?;
    db.progress_handler(STEPS_PER_CHECK, Some(move || passed(&deadline)));
    db.authorizer(Some(allow));
    Ok(db)
}

/// Reading the loaded tables and nothing else: no write, ATTACH, PRAGMA or extension.
fn allow(ctx: AuthContext<'_>) -> Authorization {
    match ctx.action {
        AuthAction::Select | AuthAction::Recursive => Authorization::Allow,
        AuthAction::Read { .. } => Authorization::Allow,
        AuthAction::Function { function_name } if !function_name.eq_ignore_ascii_case("load_extension") => {
            Authorization::Allow
        }
        _ => Authorization::Deny,
    }
}

fn plain(name: &str) -> bool {
    !name.is_empty()
        && !name.starts_with(|c: char| c.is_ascii_digit())
        && name.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '_')
}

const SQL_HEAP: usize = 192 << 20;
const RESULT_BYTES: usize = 8 << 20;

pub fn query(db: &Connection, text: &str, max_rows: usize) -> Result<Rows, SandboxError> {
    let said = |e: rusqlite::Error| SandboxError::Refused(explain(db, &e));
    let mut stmt = db.prepare(text.trim().trim_end_matches(';')).map_err(said)?;
    if stmt.parameter_count() > 0 {
        return Err(SandboxError::Refused("write the values into the query; ? parameters are not supported".into()));
    }
    let columns: Vec<String> = stmt.column_names().into_iter().map(str::to_owned).collect();
    let mut found = stmt.raw_query();
    let mut rows = Vec::new();
    let mut bytes = 0;
    while let Some(r) = found.next().map_err(said)? {
        if rows.len() == max_rows {
            return Ok(Rows { columns, rows, more: true });
        }
        for i in 0..columns.len() {
            bytes += match r.get_ref(i).map_err(said)? {
                ValueRef::Text(b) | ValueRef::Blob(b) => b.len(),
                _ => 8,
            };
        }
        if bytes > RESULT_BYTES {
            return Err(SandboxError::Refused("the result is too large; select less".into()));
        }
        let cells = (0..columns.len()).map(|i| r.get_ref(i).map(Cell::from)).collect::<Result<_, _>>().map_err(said)?;
        rows.push(cells);
    }
    Ok(Rows { columns, rows, more: false })
}

/// SQLite's own words, plus the names that would have worked.
fn explain(db: &Connection, e: &rusqlite::Error) -> String {
    let text = match e {
        rusqlite::Error::SqliteFailure(_, Some(m)) => m.clone(),
        rusqlite::Error::SqlInputError { msg, .. } => msg.clone(),
        rusqlite::Error::MultipleStatement => return "one statement at a time".into(),
        other => other.to_string(),
    };
    if text.contains("not authorized") || text.contains("prohibited") {
        return "only SELECT is allowed".into();
    }
    if text.contains("no such table") || text.contains("no such column") {
        if let Some(schema) = schema(db) {
            return format!("{text}. Tables: {schema}");
        }
    }
    text
}

fn schema(db: &Connection) -> Option<String> {
    let mut stmt = db.prepare("SELECT sql FROM sqlite_schema WHERE type = 'table' ORDER BY name").ok()?;
    let lines = stmt.query_map([], |r| r.get::<_, String>(0)).ok()?;
    let all: Vec<String> = lines.flatten().map(|s| s.replace("CREATE TABLE ", "").replace(" (", "(")).collect();
    Some(all.join(" "))
}
