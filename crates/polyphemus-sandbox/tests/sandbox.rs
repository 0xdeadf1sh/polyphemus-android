use polyphemus_sandbox::{Cell, Limits, Sandbox, SandboxError, Table};
use std::time::{Duration, Instant};

fn table(name: &str, columns: &[&str], rows: Vec<Vec<Cell>>) -> Table {
    Table { name: name.into(), columns: columns.iter().map(|c| c.to_string()).collect(), rows }
}

fn sandbox() -> Sandbox {
    with(Limits::default())
}

fn with(limits: Limits) -> Sandbox {
    let bg = (0..100).map(|i| vec![Cell::Text(format!("2026-12-15 {:02}:{:02}", i / 12, i % 12 * 5)), Cell::Int(100 + i)]);
    let meal = vec![vec![Cell::Text("2026-12-15 08:00".into()), Cell::Text("oats".into()), Cell::Real(45.5)]];
    Sandbox::new(&[table("bg", &["ts", "mgdl"], bg.collect()), table("meal", &["ts", "name", "carbs_g"], meal)], limits)
        .unwrap()
}

fn refusal(r: Result<impl std::fmt::Debug, SandboxError>) -> String {
    match r.unwrap_err() {
        SandboxError::Refused(t) => t,
        other => panic!("{other:?}"),
    }
}

#[test]
fn reads_rows_and_says_when_it_stopped() {
    let s = sandbox();
    let all = s.query("SELECT avg(mgdl) AS m FROM bg;", 10).unwrap();
    assert_eq!(all.columns, ["m"]);
    assert_eq!(all.rows, [[Cell::Real(149.5)]]);
    assert!(!all.more);
    let some = s.query("SELECT * FROM bg", 10).unwrap();
    assert_eq!((some.rows.len(), some.more), (10, true));
}

#[test]
fn only_reading_is_allowed() {
    let s = sandbox();
    for q in [
        "DELETE FROM bg",
        "DROP TABLE bg",
        "CREATE TABLE x (a)",
        "INSERT INTO bg VALUES ('x', 1)",
        "UPDATE bg SET mgdl = 1",
        "ATTACH '/data/data/com.t1dm.app/databases/t1dm.db' AS r",
        "PRAGMA query_only = OFF",
        "SELECT * FROM pragma_database_list",
        "SELECT load_extension('x')",
        "VACUUM INTO '/tmp/x'",
        "SELECT 1; DROP TABLE bg",
    ] {
        assert!(matches!(s.query(q, 10), Err(SandboxError::Refused(_))), "{q} was not refused");
    }
    assert_eq!(s.query("SELECT count(*) FROM bg", 1).unwrap().rows, [[Cell::Int(100)]]);
}

#[test]
fn a_wrong_name_is_answered_with_the_right_ones() {
    let s = sandbox();
    let text = refusal(s.query("SELECT * FROM glucose", 10));
    assert!(text.contains("no such table: glucose") && text.contains("bg(ts, mgdl)"), "{text}");
    assert!(refusal(s.query("SELECT glucose FROM bg", 10)).contains("meal(ts, name, carbs_g)"));
}

#[test]
fn a_script_reads_tables_and_does_sums() {
    let s = sandbox();
    let code = "import statistics\nxs = [r['mgdl'] for r in sql('SELECT mgdl FROM bg')]\nprint(f'{len(xs)} readings')\nround(statistics.stdev(xs), 2)";
    assert_eq!(s.run(code).unwrap().text, "100 readings\n29.01");
    assert_eq!(s.run("print(sum([1, 2.5]), mean([1, 2]), median([3, 1, 2]))").unwrap().text, "3.5 1.5 2.0");
    assert_eq!(s.run("print(correlation([1, 2, 3], [2, 4, 6]))").unwrap().text, "1.0");
}

#[test]
fn a_script_error_names_its_line() {
    let s = sandbox();
    let text = refusal(s.run("a = 1\nprint(b)"));
    assert!(text.starts_with("line 2:") && text.contains('b'), "{text}");
    assert!(refusal(s.run("print(sql('DROP TABLE bg'))")).contains("only SELECT"));
    assert!(refusal(s.run("x = 1")).contains("print()"));
}

#[test]
fn a_script_reaches_nothing_outside() {
    let s = sandbox();
    for code in ["open('/etc/passwd')", "load('x', 'y')", "import os", "breakpoint()", "__import__('os')"] {
        assert!(s.run(code).is_err(), "{code} ran");
    }
}

#[test]
fn a_runaway_is_stopped_on_time() {
    let s = with(Limits { time: Duration::from_millis(300), ..Limits::default() });
    let began = Instant::now();
    let endless = "WITH RECURSIVE c(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM c) SELECT count(*) FROM c";
    assert!(matches!(s.query(endless, 1), Err(SandboxError::Timeout(_))));
    let code = "def f():\n  t = 0\n  for i in range(100000):\n    for j in range(100000):\n      t += j\n  return t\nf()";
    assert!(matches!(s.run(code), Err(SandboxError::Timeout(_))));
    assert!(began.elapsed() < Duration::from_secs(5));
    assert!(s.query("SELECT 1", 1).is_ok(), "the next call starts with a fresh clock");
}

#[test]
fn a_script_that_hoards_memory_is_refused() {
    let s = with(Limits { heap_bytes: 8 << 20, ..Limits::default() });
    let code = "def f():\n  xs = []\n  for i in range(10000000):\n    xs.append('x' * 100 + str(i))\n  return len(xs)\nf()";
    assert!(s.run(code).is_err());
}

#[test]
fn deep_recursion_is_an_error_not_a_crash() {
    assert!(sandbox().run("def f(n):\n  return f(n + 1)\nf(0)").is_err());
}

#[test]
fn long_output_is_cut_and_says_so() {
    let out = with(Limits { output_chars: 50, ..Limits::default() }).run("for i in range(100):\n  print(i)").unwrap();
    assert!(out.cut && out.text.chars().count() <= 50);
}
