//! uniffi face: JSON in, JSON out, so the process boundary above it carries one string each way.

use crate::{Cell, Limits, Rows, Sandbox, SandboxError, Table};
use serde_json::{json, Value};
use std::sync::{Arc, Mutex};

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum SandboxFault {
    #[error("{reason}")]
    Load { reason: String },
}

/// Serialises its calls; one per loaded copy of the record.
#[derive(uniffi::Object)]
pub struct SandboxHandle {
    inner: Mutex<Sandbox>,
}

#[uniffi::export]
impl SandboxHandle {
    /// `[{"name", "columns": [], "rows": [[]]}]`.
    #[uniffi::constructor]
    pub fn open(tables_json: Vec<u8>) -> Result<Arc<Self>, SandboxFault> {
        let sandbox = Sandbox::new(&parsed(&tables_json)?, Limits::default()).map_err(|e| fault(e.to_string()))?;
        Ok(Arc::new(Self { inner: Mutex::new(sandbox) }))
    }

    /// As [`Self::open`], where `"keep": n` leaves a table's first n rows in place.
    pub fn update(&self, tables_json: Vec<u8>) -> Result<(), SandboxFault> {
        let tables = parsed(&tables_json)?;
        let mut inner = self.inner.lock().map_err(|_| fault("the sandbox is broken".into()))?;
        inner.update(&tables).map_err(|e| fault(e.to_string()))
    }

    /// `{"ok", "text", "columns", "rows", "more"}`; a refusal has only `ok: false` and `text`.
    pub fn query(&self, sql: String, max_rows: u32) -> String {
        self.with(|s| s.query(&sql, max_rows as usize).map(|r| rows_reply(&r)))
    }

    /// `{"ok", "text", "more"}`.
    pub fn run(&self, code: String) -> String {
        self.with(|s| s.run(&code).map(|o| json!({"ok": true, "text": o.text, "more": o.cut})))
    }
}

impl SandboxHandle {
    fn with(&self, work: impl FnOnce(&Sandbox) -> Result<Value, SandboxError>) -> String {
        let done = match self.inner.lock() {
            Ok(s) => work(&s),
            Err(_) => Err(SandboxError::Refused("the sandbox is broken".into())),
        };
        done.unwrap_or_else(|e| json!({"ok": false, "text": e.to_string()})).to_string()
    }
}

fn fault(reason: String) -> SandboxFault {
    SandboxFault::Load { reason }
}

fn parsed(bytes: &[u8]) -> Result<Vec<Table>, SandboxFault> {
    tables(bytes).ok_or_else(|| fault("malformed tables".into()))
}

fn tables(bytes: &[u8]) -> Option<Vec<Table>> {
    let root: Value = serde_json::from_slice(bytes).ok()?;
    root.as_array()?
        .iter()
        .map(|t| {
            let columns: Option<Vec<String>> = t["columns"].as_array()?.iter().map(|c| c.as_str().map(str::to_owned)).collect();
            let rows: Option<Vec<Vec<Cell>>> =
                t["rows"].as_array()?.iter().map(|r| Some(r.as_array()?.iter().map(cell).collect())).collect();
            let keep = t["keep"].as_u64().unwrap_or(0) as usize;
            Some(Table { name: t["name"].as_str()?.to_owned(), columns: columns?, keep, rows: rows? })
        })
        .collect()
}

fn cell(v: &Value) -> Cell {
    match v {
        Value::Number(n) => n.as_i64().map(Cell::Int).or_else(|| n.as_f64().map(Cell::Real)).unwrap_or(Cell::Null),
        Value::String(s) => Cell::Text(s.clone()),
        Value::Bool(b) => Cell::Int(i64::from(*b)),
        _ => Cell::Null,
    }
}

fn rows_reply(r: &Rows) -> Value {
    let rows: Vec<Vec<Value>> = r.rows.iter().map(|row| row.iter().map(plain).collect()).collect();
    json!({"ok": true, "text": text(r), "columns": r.columns, "rows": rows, "more": r.more})
}

fn plain(c: &Cell) -> Value {
    match c {
        Cell::Null => Value::Null,
        Cell::Int(i) => json!(i),
        Cell::Real(x) => json!(x),
        Cell::Text(t) => json!(t),
    }
}

/// Tab-separated with a header: the fewest tokens that still name every value.
fn text(r: &Rows) -> String {
    if r.rows.is_empty() {
        return "no rows".into();
    }
    let mut out = r.columns.join("\t");
    for row in &r.rows {
        out.push('\n');
        out.push_str(&row.iter().map(shown).collect::<Vec<_>>().join("\t"));
    }
    out
}

fn shown(c: &Cell) -> String {
    match c {
        Cell::Null => "null".into(),
        Cell::Int(i) => i.to_string(),
        Cell::Real(x) if x.abs() >= 0.01 => ((x * 1000.0).round() / 1000.0).to_string(),
        Cell::Real(x) => x.to_string(),
        Cell::Text(t) => t.clone(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const TABLES: &str = r#"[{"name":"bg","columns":["ts","mgdl"],"rows":[["2026-12-15 08:00",101],["2026-12-15 08:05",null]]}]"#;

    fn reply(s: String) -> Value {
        serde_json::from_str(&s).unwrap()
    }

    #[test]
    fn answers_in_json() {
        let h = SandboxHandle::open(TABLES.into()).unwrap();
        let q = reply(h.query("SELECT * FROM bg".into(), 1));
        assert_eq!(q["text"], "ts\tmgdl\n2026-12-15 08:00\t101");
        assert_eq!((&q["more"], &q["rows"][0][1]), (&json!(true), &json!(101)));
        assert_eq!(reply(h.query("SELECT avg(mgdl)/3 AS a FROM bg".into(), 5))["text"], "a\n33.667");
        assert_eq!(reply(h.query("SELECT * FROM bg WHERE mgdl > 900".into(), 5))["text"], "no rows");
        assert_eq!(reply(h.run("print(len(sql('SELECT * FROM bg')))".into()))["text"], "2");
        let bad = reply(h.query("DROP TABLE bg".into(), 1));
        assert_eq!((&bad["ok"], &bad["text"]), (&json!(false), &json!("only SELECT is allowed")));
    }

    #[test]
    fn malformed_tables_are_refused() {
        for t in ["", "{}", r#"[{"name":"bg"}]"#, r#"[{"name":"b; DROP","columns":["a"],"rows":[]}]"#] {
            assert!(SandboxHandle::open(t.into()).is_err(), "{t}");
        }
    }
}
