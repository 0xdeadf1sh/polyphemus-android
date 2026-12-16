use polyphemus_sandbox::{Cell, Limits, Sandbox, SandboxError, Table};
use std::time::{Duration, Instant};

fn table(name: &str, columns: &[&str], rows: Vec<Vec<Cell>>) -> Table {
    Table { name: name.into(), columns: columns.iter().map(|c| c.to_string()).collect(), keep: 0, rows }
}

#[test]
fn an_update_keeps_appends_replaces_and_drops() {
    let mut s = sandbox();
    let late = vec![vec![Cell::Text("2026-12-15 09:00".into()), Cell::Int(500)]];
    let model = vec![vec![Cell::Text("a".into())], vec![Cell::Text("b".into())]];
    let bg = Table { keep: 99, ..table("bg", &["ts", "mgdl"], late) };
    s.update(&[bg.clone(), table("model", &["id"], model.clone())]).unwrap();
    let one = |s: &Sandbox, q: &str| s.query(q, 1).unwrap().rows[0].clone();
    assert_eq!(one(&s, "SELECT count(*), max(mgdl) FROM bg"), [Cell::Int(100), Cell::Int(500)]);
    assert!(refusal(s.query("SELECT * FROM meal", 1)).contains("no such table"));
    assert!(matches!(s.query("DELETE FROM bg", 1), Err(SandboxError::Refused(_))), "writing is barred again");

    s.update(&[Table { keep: 100, ..table("bg", &["ts", "mgdl"], vec![]) }, table("model", &["id"], model[..1].to_vec())]).unwrap();
    assert_eq!(one(&s, "SELECT (SELECT count(*) FROM bg), (SELECT count(*) FROM model)"), [Cell::Int(100), Cell::Int(1)]);
}

#[test]
fn a_failed_update_changes_nothing() {
    let mut s = sandbox();
    let more = Table { keep: 101, ..table("bg", &["ts", "mgdl"], vec![]) };
    let other = Table { keep: 1, ..table("bg", &["ts", "other"], vec![]) };
    let unknown = Table { keep: 1, ..table("model", &["id"], vec![]) };
    for t in [more, other, unknown] {
        assert!(matches!(s.update(&[t]), Err(SandboxError::Load(_))));
        assert_eq!(s.query("SELECT count(*) FROM bg", 1).unwrap().rows, [[Cell::Int(100)]]);
        assert!(s.query("SELECT * FROM meal", 1).is_ok());
        assert!(s.query("DROP TABLE bg", 1).is_err());
    }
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
fn a_query_cannot_take_the_phones_memory() {
    let s = sandbox();
    let endless = "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n)";
    let big = "hex(zeroblob(400000))";
    assert!(refusal(s.query(&format!("{endless} SELECT {big} FROM n"), 4_000)).contains("too large"));
    // Sorting has to hold every row before the first comes out.
    assert!(s.query(&format!("{endless} SELECT {big} || i AS x FROM n ORDER BY x"), 4_000).is_err());
    assert_eq!(s.query("SELECT count(*) FROM bg", 1).unwrap().rows.len(), 1);
}

/// Each of these is a script MedGemma wrote.
#[test]
fn python_habits_work_or_are_explained() {
    let s = sandbox();
    let total = "data = sql(\"SELECT mgdl FROM bg\")\ntotal = sum(item['mgdl'] for item in data)\nprint(total)";
    assert_eq!(s.run(total).unwrap().text, "14950.0");
    let nested = "rows = sql('SELECT mgdl FROM bg')\nprint(max(r['mgdl'] for r in rows if r['mgdl'] < 150), len([x for x in (y for y in [1, 2])]))";
    assert_eq!(s.run(nested).unwrap().text, "149 2");
    assert_eq!(s.run("# for (x in y\nfor i in range(2):\n  print('(a for b)', i)").unwrap().text, "(a for b) 0\n(a for b) 1");
    let shown = "xs = [r['mgdl'] for r in sql('SELECT mgdl FROM bg')]\nprint(f\"Mean {mean(xs):.2f} of {len(xs):d}, sum {sum(x for x in xs):.0f} {{x:.1f}}\")\nprint('{y:.1f}')";
    assert_eq!(s.run(shown).unwrap().text, "Mean 149.5 of 100, sum 14950.0 {x:.1f}\n{y:.1f}");
    assert!(refusal(s.run("print(datetime.now())")).contains("no import"));
    assert!(refusal(s.run("d = sql('SELECT mgdl FROM bg')\nprint(sum(d['mgdl']))")).contains("[r['name'] for r in rows]"));
    assert!(refusal(s.run("import datetime\nprint(1)")).contains("no import"));
    assert!(refusal(s.run("x = 0\nwhile x < 3:\n  x += 1")).contains("Use only def, for"));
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
