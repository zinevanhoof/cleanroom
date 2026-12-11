//! The placeholder detector: a saved detector.json (detector/evaluate.py) run with model2vec-rs.
//!
//! Per column, for every distinct value:
//!   classifier  how placeholder-like the value's vector is (weights . vector + intercept)
//!   isolation   1 - mean cosine to its nearest neighbours in the column (big columns: only the classifier's top values)
//!   frequency   log of how often it occurs
//!   symbol      1 for a value of only punctuation, scaled down when the column is full of such values
//! The first three become z-scores within the column. How much each counts depends on the column's size: with
//! `signals.size_knots` in detector.json, every z-score is split over the size knots (linear in log10(distinct values)
//! between the two nearest knots, all on the first or last knot outside them); older detectors instead have each
//! z-score also times log10(distinct values) - 2. The combination weights turn the inputs into one score (higher =
//! more likely a placeholder).
//!
//! Every value of a column is scored, however many there are. A big column (above `two_stage_above` distinct values)
//! is embedded a block at a time, twice: once for the classifier, and once more to compare every value with the
//! classifier's top `candidates`. So its vectors are never all in memory; what grows with the column is its text and a
//! few numbers per value.
//!
//! Used by two programs: the HTTP service (src/bin/detector_service.rs) and the command line program that scores a
//! columns file (src/bin/score_file.rs).

use std::fs::File;
use std::ops::Range;
use std::sync::LazyLock;

use anyhow::{Context, Result, bail};
use model2vec_rs::model::StaticModel;
use ndarray::{Array1, Array2, ArrayView1, s};
use rayon::prelude::*;
use regex::Regex;
use serde::Deserialize;

/// the combination inputs of a detector without size knots, in detector.json's order
const LINEAR_INPUTS: [&str; 7] = [
    "z_classifier", "z_isolation", "z_log_count",
    "z_classifier*size", "z_isolation*size", "z_log_count*size", "symbol",
];
const SIGNALS: [&str; 3] = ["z_classifier", "z_isolation", "z_log_count"];

/// values embedded at once in a big column (a block's similarities to the candidates: block x candidates floats)
const BLOCK: usize = 1024;

/// rows of a small column compared with all its values at once (rows x values floats)
const ROWS_AT_ONCE: usize = 2048;

/// whitespace, Unicode punctuation and ASCII that is not a letter or digit; emoji and other symbols do not count
static PUNCTUATION: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[\s\p{P}[\x00-\x7F&&[^0-9A-Za-z]]]+$").unwrap());

// ---- a column's values ----------------------------------------------------------------------------------------------

/// Strings kept end to end in one buffer: a column can have millions of distinct values, and a `Vec<String>` costs
/// an allocation and 24 bytes for each.
#[derive(Default, Clone, Debug)]
pub struct Strings {
    text: String,
    ends: Vec<usize>,
}

impl Strings {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn push(&mut self, value: &str) {
        self.text.push_str(value);
        self.ends.push(self.text.len());
    }

    pub fn len(&self) -> usize {
        self.ends.len()
    }

    pub fn is_empty(&self) -> bool {
        self.ends.is_empty()
    }

    pub fn get(&self, i: usize) -> &str {
        let start = if i == 0 { 0 } else { self.ends[i - 1] };
        &self.text[start..self.ends[i]]
    }

    pub fn iter(&self) -> impl Iterator<Item = &str> {
        (0..self.len()).map(|i| self.get(i))
    }
}

impl<S: AsRef<str>> FromIterator<S> for Strings {
    fn from_iter<I: IntoIterator<Item = S>>(values: I) -> Self {
        let mut strings = Strings::new();
        for value in values {
            strings.push(value.as_ref());
        }
        strings
    }
}

// ---- detector.json --------------------------------------------------------------------------------------------------

#[derive(Deserialize)]
struct DetectorFile {
    embedding: Embedding,
    classifier: Weights,
    signals: Signals,
    combination: Combination,
}

#[derive(Deserialize)]
struct Embedding {
    models: Vec<String>,
}

#[derive(Deserialize)]
struct Weights {
    coef: Vec<f64>,
    intercept: f64,
}

#[derive(Deserialize)]
struct Signals {
    isolation: IsolationSettings,
    #[serde(default)]
    size_knots: Option<Vec<f64>>,
}

#[derive(Deserialize)]
struct IsolationSettings {
    neighbours: usize,
    two_stage_above: usize,
    candidates: usize,
}

#[derive(Deserialize)]
struct Combination {
    inputs: Vec<String>,
    coef: Vec<f64>,
    intercept: f64,
}

// ---- the detector ---------------------------------------------------------------------------------------------------

pub struct Detector {
    model: StaticModel,
    classifier: Array1<f32>,
    classifier_intercept: f64,
    isolation: IsolationSettings,
    combination: Vec<f64>,
    combination_intercept: f64,
    /// log10 of the size knots (distinct values); None: the older linear size inputs
    size_knots: Option<Vec<f64>>,
}

/// the combination inputs a detector must list: per knot the three z-scores (`z_classifier@100`, ...), then the symbol
fn knot_inputs(knots: &[f64]) -> Vec<String> {
    knots.iter().flat_map(|k| SIGNALS.iter().map(move |s| format!("{s}@{k}"))).chain(["symbol".to_string()]).collect()
}

/// the weight of each knot for a column of n distinct values; `log_knots` ascending, the weights sum to 1
fn knot_weights(n: usize, log_knots: &[f64]) -> Vec<f64> {
    let x = (n.max(1) as f64).log10();
    let mut w = vec![0.0; log_knots.len()];
    let last = log_knots.len() - 1;
    if x <= log_knots[0] {
        w[0] = 1.0;
    } else if x >= log_knots[last] {
        w[last] = 1.0;
    } else {
        let j = log_knots.iter().position(|&k| x <= k).unwrap(); // log_knots[j - 1] < x <= log_knots[j]
        let t = (x - log_knots[j - 1]) / (log_knots[j] - log_knots[j - 1]);
        w[j - 1] = 1.0 - t;
        w[j] = t;
    }
    w
}

impl Detector {
    pub fn load(path: &str) -> Result<Self> {
        Self::load_with(path, false)
    }

    /// `int8`: store the static model's table as int8 (one scale per row, a quarter of the memory); scores are close
    /// to, but not identical with, the float32 model's
    pub fn load_with(path: &str, int8: bool) -> Result<Self> {
        let file: DetectorFile = serde_json::from_reader(File::open(path).context("detector.json")?)?;
        if file.embedding.models.len() != 1 {
            bail!("expected one static model");
        }
        let expected: Vec<String> = match &file.signals.size_knots {
            Some(knots) if !knots.is_empty() => knot_inputs(knots),
            _ => LINEAR_INPUTS.iter().map(|s| s.to_string()).collect(),
        };
        if file.combination.inputs != expected || file.combination.coef.len() != expected.len() {
            bail!("expected the combination inputs {expected:?}");
        }
        let size_knots = file.signals.size_knots.as_ref().filter(|k| !k.is_empty()).map(|k| k.iter().map(|x| x.log10()).collect());
        Ok(Detector {
            // as in the model2vec-rs README; normalisation comes from the model's config.json
            model: {
                // a relative model path is relative to the folder of detector.json, so the pair can move together
                let model_path = std::path::Path::new(path).parent().unwrap_or(std::path::Path::new(".")).join(&file.embedding.models[0]);
                let model = StaticModel::from_pretrained(&model_path, None, None, None)?;
                if int8 { model.quantize_int8() } else { model }
            },
            classifier: file.classifier.coef.iter().map(|&w| w as f32).collect(),
            classifier_intercept: file.classifier.intercept,
            isolation: file.signals.isolation,
            combination: file.combination.coef,
            combination_intercept: file.combination.intercept,
            size_knots,
        })
    }

    /// one score per distinct value of a column (higher = more likely a placeholder); `counts` per value, above 0
    pub fn score_column(&self, values: &Strings, counts: &[f64]) -> Vec<f64> {
        let n = values.len();
        if n == 0 {
            return Vec::new();
        }
        let k = self.isolation.neighbours.min(n - 1);
        let (classifier, isolation) = if n <= self.isolation.two_stage_above {
            let vectors = self.embed(values, 0..n);
            let classifier = self.classify(&vectors);
            let isolation = isolation_of_all(&vectors, k);
            (classifier, isolation)
        } else {
            let classifier: Vec<f64> =
                blocks(n).into_par_iter().map(|range| self.classify(&self.embed(values, range))).collect::<Vec<_>>().concat();
            let isolation = self.isolation_of_candidates(values, &classifier, k);
            (classifier, isolation)
        };
        self.combine(values, counts, &classifier, &isolation)
    }

    /// one row per value in `range`; lower-cased, because the model was trained on lower-cased values
    fn embed(&self, values: &Strings, range: Range<usize>) -> Array2<f32> {
        let lowered: Vec<String> = range.map(|i| values.get(i).to_lowercase()).collect();
        Array2::from_shape_vec((lowered.len(), self.model.dim()), self.model.encode_flat(&lowered)).unwrap()
    }

    fn classify(&self, vectors: &Array2<f32>) -> Vec<f64> {
        vectors.dot(&self.classifier).iter().map(|&x| f64::from(x) + self.classifier_intercept).collect()
    }

    /// A big column's isolation: only for the classifier's top `candidates`, the others get the median. Every value's
    /// similarity to every candidate is computed a block at a time; per candidate only its k nearest are kept.
    fn isolation_of_candidates(&self, values: &Strings, classifier: &[f64], k: usize) -> Vec<f64> {
        let candidates = top_indices(classifier, self.isolation.candidates);
        let candidate_values: Strings = candidates.iter().map(|&i| values.get(i)).collect();
        let candidate_vectors = self.embed(&candidate_values, 0..candidates.len());
        let nearest = blocks(values.len())
            .into_par_iter()
            .map(|range| {
                let similarities = candidate_vectors.dot(&self.embed(values, range.clone()).t()); // candidates x block
                let mut nearest = vec![Largest::new(k); candidates.len()];
                for ((row, &itself), largest) in similarities.outer_iter().zip(&candidates).zip(&mut nearest) {
                    for (j, &similarity) in row.iter().enumerate() {
                        if range.start + j != itself {
                            largest.push(similarity);
                        }
                    }
                }
                nearest
            })
            .reduce(
                || vec![Largest::new(k); candidates.len()],
                |mut a, b| {
                    a.iter_mut().zip(&b).for_each(|(a, b)| a.merge(b));
                    a
                },
            );
        let of_candidates: Vec<f64> = nearest.iter().map(|largest| 1.0 - largest.mean()).collect();
        let mut out = vec![median(of_candidates.clone()); values.len()];
        for (&i, &isolation) in candidates.iter().zip(&of_candidates) {
            out[i] = isolation;
        }
        out
    }

    /// the combination of the signals: one z-score each, weighted for the column's size, plus the symbol signal
    fn combine(&self, values: &Strings, counts: &[f64], classifier: &[f64], isolation: &[f64]) -> Vec<f64> {
        let n = values.len();
        let log_count: Vec<f64> = counts.iter().map(|c| c.ln()).collect();
        let signals: [&[f64]; 3] = [classifier, isolation, &log_count];
        let z: Vec<ZScore> = signals.iter().map(|x| ZScore::of(x)).collect();
        // per signal, its weight summed over the inputs that use it (per size knot, or plain and times size)
        let weights: Vec<f64> = match &self.size_knots {
            Some(log_knots) => {
                let knots = knot_weights(n, log_knots);
                (0..SIGNALS.len()).map(|s| knots.iter().enumerate().map(|(k, w)| w * self.combination[k * SIGNALS.len() + s]).sum()).collect()
            }
            None => {
                let size = (n as f64).log10() - 2.0;
                (0..SIGNALS.len()).map(|s| self.combination[s] + size * self.combination[SIGNALS.len() + s]).collect()
            }
        };
        let symbol_weight = *self.combination.last().unwrap();
        let symbol = symbol_signal(values, counts);
        (0..n)
            .map(|i| {
                let mut score = self.combination_intercept;
                for s in 0..SIGNALS.len() {
                    score += weights[s] * z[s].at(signals[s][i]);
                }
                score + symbol_weight * symbol[i]
            })
            .collect()
    }
}

/// A small column's isolation: every value compared with all others, `ROWS_AT_ONCE` rows at a time.
fn isolation_of_all(vectors: &Array2<f32>, k: usize) -> Vec<f64> {
    let n = vectors.nrows();
    if k == 0 {
        return vec![0.0; n];
    }
    let mut out = vec![0.0; n];
    for start in (0..n).step_by(ROWS_AT_ONCE) {
        let end = (start + ROWS_AT_ONCE).min(n);
        let similarities = vectors.slice(s![start..end, ..]).dot(&vectors.t()); // rows x n cosines
        for (row, i) in similarities.outer_iter().zip(start..end) {
            out[i] = 1.0 - mean_of_largest(row, i, k);
        }
    }
    out
}

// ---- small helpers --------------------------------------------------------------------------------------------------

/// the index ranges of a column's blocks
fn blocks(n: usize) -> Vec<Range<usize>> {
    (0..n).step_by(BLOCK).map(|start| start..(start + BLOCK).min(n)).collect()
}

/// (x - mean) / std over a column (std 0 -> 1)
struct ZScore {
    mean: f64,
    std: f64,
}

impl ZScore {
    fn of(x: &[f64]) -> Self {
        let n = x.len() as f64;
        let mean = x.iter().sum::<f64>() / n;
        let std = (x.iter().map(|v| (v - mean).powi(2)).sum::<f64>() / n).sqrt();
        ZScore { mean, std: if std == 0.0 { 1.0 } else { std } }
    }

    fn at(&self, x: f64) -> f64 {
        (x - self.mean) / self.std
    }
}

/// the k largest of a stream of similarities
#[derive(Clone)]
struct Largest {
    k: usize,
    values: Vec<f32>,
    /// position of the smallest of `values` once there are k
    smallest: usize,
}

impl Largest {
    fn new(k: usize) -> Self {
        Largest { k, values: Vec::with_capacity(k), smallest: 0 }
    }

    fn push(&mut self, value: f32) {
        if self.values.len() < self.k {
            self.values.push(value);
            if self.values.len() == self.k {
                self.find_smallest();
            }
        } else if self.k > 0 && value > self.values[self.smallest] {
            self.values[self.smallest] = value;
            self.find_smallest();
        }
    }

    fn merge(&mut self, other: &Largest) {
        other.values.iter().for_each(|&v| self.push(v));
    }

    fn find_smallest(&mut self) {
        self.smallest = (0..self.values.len()).min_by(|&a, &b| self.values[a].total_cmp(&self.values[b])).unwrap_or(0);
    }

    fn mean(&self) -> f64 {
        self.values.iter().map(|&s| f64::from(s)).sum::<f64>() / self.k as f64
    }
}

fn punctuation_only(value: &str) -> bool {
    !value.trim().is_empty() && PUNCTUATION.is_match(value)
}

/// 1 for punctuation-only values, times (1 - the share of the column's cells that are punctuation-only)
fn symbol_signal(values: &Strings, counts: &[f64]) -> Vec<f64> {
    let flags: Vec<f64> = (0..values.len()).into_par_iter().map(|i| if punctuation_only(values.get(i)) { 1.0 } else { 0.0 }).collect();
    let share = flags.iter().zip(counts).map(|(f, c)| f * c).sum::<f64>() / counts.iter().sum::<f64>();
    flags.iter().map(|f| f * (1.0 - share)).collect()
}

/// mean of the k largest similarities in a row, leaving out the value itself
fn mean_of_largest(row: ArrayView1<f32>, itself: usize, k: usize) -> f64 {
    let mut others: Vec<f32> = row.iter().enumerate().filter(|(j, _)| *j != itself).map(|(_, &s)| s).collect();
    let start = others.len() - k;
    others.select_nth_unstable_by(start, f32::total_cmp); // the k largest end up at the end
    others[start..].iter().map(|&s| f64::from(s)).sum::<f64>() / k as f64
}

/// the indexes of the `count` highest scores, highest first (equal scores: lowest index first)
fn top_indices(scores: &[f64], count: usize) -> Vec<usize> {
    let by_score = |a: &usize, b: &usize| scores[*b].total_cmp(&scores[*a]).then(a.cmp(b));
    let mut order: Vec<usize> = (0..scores.len()).collect();
    if count < order.len() {
        order.select_nth_unstable_by(count, by_score);
        order.truncate(count);
    }
    order.sort_unstable_by(by_score);
    order
}

fn median(mut x: Vec<f64>) -> f64 {
    x.sort_by(f64::total_cmp);
    let n = x.len();
    if n % 2 == 1 { x[n / 2] } else { (x[n / 2 - 1] + x[n / 2]) / 2.0 }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn strings_keep_each_value() {
        let strings: Strings = ["Amsterdam", "", "Één"].into_iter().collect();
        assert_eq!(strings.len(), 3);
        assert_eq!(strings.iter().collect::<Vec<_>>(), vec!["Amsterdam", "", "Één"]);
    }

    #[test]
    fn top_indices_puts_the_lower_index_first_on_equal_scores() {
        assert_eq!(top_indices(&[1.0, 3.0, 3.0, 2.0, 3.0], 3), vec![1, 2, 4]);
        assert_eq!(top_indices(&[1.0, 2.0], 5), vec![1, 0]);
    }

    #[test]
    fn largest_keeps_the_k_largest() {
        let mut a = Largest::new(3);
        [0.1, 0.9, 0.3].into_iter().for_each(|v| a.push(v));
        let mut b = Largest::new(3);
        [0.5, 0.2, 0.8, 0.0].into_iter().for_each(|v| b.push(v));
        a.merge(&b);
        assert!((a.mean() - (0.9 + 0.8 + 0.5) / 3.0).abs() < 1e-6);
    }

    /// With the default detector from detector/models (gitignored, made by the training scripts); passes without
    /// checking anything when it is not on this machine.
    #[test]
    fn a_big_columns_isolation_is_the_same_as_comparing_all_vectors_at_once() {
        let path = concat!(env!("CARGO_MANIFEST_DIR"), "/../models/detector-qwen4b-final-nlfrdeen/detector.json");
        if !std::path::Path::new(path).exists() {
            eprintln!("skipped: no detector at {path}");
            return;
        }
        let detector = Detector::load_with(path, true).unwrap();
        let words = ["straat", "laan", "weg", "plein", "rue", "strasse", "road", "onbekend", "n.v.t.", "-", "gracht"];
        let values: Strings =
            (0..2 * BLOCK + 300).map(|i| format!("{} {} {}", words[i % words.len()], i / 7, words[i * 7 % words.len()])).collect();
        let n = values.len();
        let k = detector.isolation.neighbours;
        let vectors = detector.embed(&values, 0..n);
        let classifier = detector.classify(&vectors);

        let blockwise = detector.isolation_of_candidates(&values, &classifier, k);

        // the same as before blocks: the candidates' rows against the whole column's vectors, the others the median
        let candidates = top_indices(&classifier, detector.isolation.candidates);
        let mut expected = vec![f64::NAN; n];
        for &i in &candidates {
            expected[i] = 1.0 - mean_of_largest(vectors.dot(&vectors.row(i)).view(), i, k);
        }
        let fill = median(candidates.iter().map(|&i| expected[i]).collect());
        for (i, (got, want)) in blockwise.iter().zip(expected.iter().map(|x| if x.is_nan() { fill } else { *x })).enumerate() {
            assert!((got - want).abs() < 1e-5, "value {i}: {got} != {want}");
        }
    }
}
