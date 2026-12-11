//! Command line program: score a columns file with a saved detector (the library in lib.rs), for comparing with the
//! Python reference (`python3 detect.py compare ...`) and for timing.
//!
//!   cd detector/rust-detector
//!   cargo run --release --bin score_file -- ../models/detector-qwen4b-knots-nlfrdeen/detector.json ../data/build/test_columns.jsonl ../results/scores-rust.jsonl
//!   RAYON_NUM_THREADS=1 cargo run --release -- ...        # on one core
//!   cargo run --release -- ... --int8                      # the static model's table as int8

use std::fs::File;
use std::io::{BufRead, BufReader, BufWriter, Write};
use std::time::Instant;

use anyhow::{Context, Result, bail};
use rayon::prelude::*;
use rust_detector::{Detector, Strings};
use serde::Deserialize;

#[derive(Deserialize)]
struct Column {
    id: String,
    values: Vec<String>,
    counts: Vec<f64>,
}

fn main() -> Result<()> {
    let args: Vec<String> = std::env::args().collect();
    let (args, int8) = match args.as_slice() {
        [rest @ .., last] if last == "--int8" => (rest, true),
        all => (all, false),
    };
    let [_, detector, columns, out] = args else {
        bail!("usage: score_file <detector.json> <columns.jsonl> <scores.jsonl> [--int8]");
    };
    let before = resident_mb();
    let started = Instant::now();
    let detector = Detector::load_with(detector, int8)?;
    let loaded = started.elapsed().as_secs_f64();
    let model_mb = resident_mb() - before;
    let columns: Vec<Column> = BufReader::new(File::open(columns).context("columns.jsonl")?)
        .lines()
        .map(|line| Ok(serde_json::from_str(&line?)?))
        .collect::<Result<_>>()?;

    let values: Vec<Strings> = columns.iter().map(|c| c.values.iter().collect()).collect();
    let t = Instant::now();
    let scores: Vec<Vec<f64>> =
        columns.par_iter().zip(&values).map(|(c, v)| detector.score_column(v, &c.counts)).collect();
    let score_s = t.elapsed().as_secs_f64();

    let mut file = BufWriter::new(File::create(out)?);
    for (c, s) in columns.iter().zip(&scores) {
        serde_json::to_writer(&mut file, &serde_json::json!({"id": c.id, "scores": s}))?;
        file.write_all(b"\n")?;
    }
    let n: usize = columns.iter().map(|c| c.values.len()).sum();
    println!("rust{}: {} columns, {n} values, {} threads; model in memory ~{model_mb:.0} MB",
             if int8 { " (int8)" } else { "" }, columns.len(), rayon::current_num_threads());
    println!("  load model {loaded:.2}s | embed + score {score_s:.2}s ({:.0} values/s)", n as f64 / score_s);
    Ok(())
}

/// resident memory of this process in MB (Linux)
fn resident_mb() -> f64 {
    std::fs::read_to_string("/proc/self/status").ok()
        .and_then(|s| s.lines().find(|l| l.starts_with("VmRSS:"))
            .and_then(|l| l.split_whitespace().nth(1)?.parse::<f64>().ok()))
        .map_or(0.0, |kb| kb / 1024.0)
}
