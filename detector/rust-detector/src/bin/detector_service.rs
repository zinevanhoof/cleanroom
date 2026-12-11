//! HTTP service for the placeholder detector: loads a detector.json (detector/evaluate.py) once and scores the
//! columns it is sent.
//!
//!   cd detector/rust-detector && cargo run --release --bin detector_service
//!   docker compose -f infra/compose.yaml --profile detector up -d detector     # the image, with the model inside
//!
//! Settings (environment variables):
//!   DETECTOR_JSON         path to the detector.json (default: the trimmed nl/fr/de/en detector in detector/models;
//!                         in the image /detector/detector-qwen4b-final-nlfrdeen/detector.json)
//!   DETECTOR_INT8         int8 table (default 1: about 250 MB in memory with the trimmed model, the same recall and AP
//!                         as float32 on the test set); 0 = float32
//!   DETECTOR_ADDR         address to listen on (default 127.0.0.1:8095; the image listens on 0.0.0.0:8095)
//!   DETECTOR_MAX_BODY_MB  largest request body in MB (default 2048)
//!
//! API:
//!   GET  /health  -> {"status": "ok", "detector": "<path>", "int8": false}
//!   POST /score   -> {"columns": [{"scores": [-2.1, 4.7]}, ...]}
//!   Each column is its distinct values with how often each occurs (counts > 0). Every value is scored, however many
//!   a column has; scores come back in the order the values were sent, higher = more likely a placeholder. Send all
//!   columns of a dataset in one request. A request that does not fit gets 400 with {"error": "..."}. The request is
//!   either
//!     Content-Type: application/json
//!       {"columns": [{"values": ["Amsterdam", "onbekend"], "counts": [12, 3]}, ...]}
//!   or, for big columns, a stream of lines that is read as it comes in (one value per line, so no JSON array has
//!   to be held whole on either side):
//!     Content-Type: application/x-ndjson
//!       {"columns": 2}              first: how many columns
//!       [0, "Amsterdam", 12]        then per value: its column, the value, its count
//!       [0, "onbekend", 3]
//!       [1, "Utrecht", 1]
//!   The answer is written as it is serialized, a piece at a time.

use std::borrow::Cow;
use std::convert::Infallible;
use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Instant;

use axum::body::{Body, Bytes};
use axum::extract::{DefaultBodyLimit, FromRequest, Request, State};
use axum::http::{StatusCode, header};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use futures_util::StreamExt;
use rayon::prelude::*;
use rust_detector::{Detector, Strings};
use serde::Deserialize;
use serde_json::json;

/// the trimmed nl/fr/de/en detector made by detector/trim_vocab.py
const DEFAULT_DETECTOR: &str = concat!(env!("CARGO_MANIFEST_DIR"), "/../models/detector-qwen4b-final-nlfrdeen/detector.json");

const MB: usize = 1024 * 1024;

/// most columns one request may announce
const MAX_COLUMNS: usize = 100_000;

/// scores per piece of the answer
const SCORES_PER_PIECE: usize = 65_536;

#[derive(Deserialize)]
struct ScoreRequest {
    columns: Vec<ColumnIn>,
}

#[derive(Deserialize)]
struct ColumnIn {
    values: Vec<String>,
    counts: Vec<f64>,
}

/// the first line of an NDJSON request
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Header {
    columns: usize,
}

/// a value line of an NDJSON request: column, value, count
#[derive(Deserialize)]
struct Entry<'a>(usize, #[serde(borrow)] Cow<'a, str>, f64);

#[derive(Default, Debug)]
struct Column {
    values: Strings,
    counts: Vec<f64>,
}

struct AppState {
    detector: Detector,
    path: String,
    int8: bool,
    max_body_bytes: usize,
}

/// an error answered as {"error": "..."}
#[derive(Debug)]
struct ApiError(StatusCode, String);

impl ApiError {
    fn bad_request(message: String) -> Self {
        ApiError(StatusCode::BAD_REQUEST, message)
    }
}

impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        (self.0, Json(json!({"error": self.1}))).into_response()
    }
}

fn router(state: Arc<AppState>) -> Router {
    let max_body_bytes = state.max_body_bytes;
    Router::new()
        .route("/health", get(health))
        .route("/score", post(score))
        .layer(DefaultBodyLimit::max(max_body_bytes))
        .with_state(state)
}

async fn health(State(state): State<Arc<AppState>>) -> Json<serde_json::Value> {
    Json(json!({"status": "ok", "detector": state.path, "int8": state.int8}))
}

async fn score(State(state): State<Arc<AppState>>, request: Request) -> Result<Response, ApiError> {
    let ndjson = request
        .headers()
        .get(header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|v| v.starts_with("application/x-ndjson"));
    let columns = if ndjson {
        read_ndjson(request.into_body(), state.max_body_bytes).await?
    } else {
        let Json(request) = Json::<ScoreRequest>::from_request(request, &state)
            .await
            .map_err(|e| ApiError(e.status(), e.body_text()))?;
        from_json(request)?
    };
    for (i, column) in columns.iter().enumerate() {
        if column.counts.iter().any(|&c| !(c > 0.0 && c.is_finite())) {
            return Err(ApiError::bad_request(format!("column {i}: every count must be a positive number")));
        }
    }
    let started = Instant::now();
    let values: usize = columns.iter().map(|c| c.values.len()).sum();
    let count = columns.len();
    // scoring is CPU work: off the async threads, columns in parallel
    let scores: Vec<Vec<f64>> = tokio::task::spawn_blocking(move || {
        columns
            .par_iter()
            .map(|c| if c.values.is_empty() { Vec::new() } else { state.detector.score_column(&c.values, &c.counts) })
            .collect()
    })
    .await
    .map_err(|e| ApiError(StatusCode::INTERNAL_SERVER_ERROR, format!("scoring failed: {e}")))?;
    eprintln!("scored {count} columns, {values} values in {:.0} ms", started.elapsed().as_secs_f64() * 1000.0);
    Ok(([(header::CONTENT_TYPE, "application/json")], scores_body(scores)).into_response())
}

fn from_json(request: ScoreRequest) -> Result<Vec<Column>, ApiError> {
    request
        .columns
        .into_iter()
        .enumerate()
        .map(|(i, c)| {
            if c.values.len() != c.counts.len() {
                return Err(ApiError::bad_request(format!("column {i}: values and counts differ in length")));
            }
            Ok(Column { values: c.values.iter().collect(), counts: c.counts })
        })
        .collect()
}

/// Reads an NDJSON request line by line as it arrives, so only the values themselves are kept.
async fn read_ndjson(body: Body, max_bytes: usize) -> Result<Vec<Column>, ApiError> {
    let mut stream = body.into_data_stream();
    let mut reader = NdjsonColumns::default();
    let mut pending: Vec<u8> = Vec::new();
    let mut total = 0;
    while let Some(chunk) = stream.next().await {
        let chunk = chunk.map_err(|e| ApiError::bad_request(format!("reading the request failed: {e}")))?;
        total += chunk.len();
        if total > max_bytes {
            return Err(ApiError(StatusCode::PAYLOAD_TOO_LARGE, format!("the request is larger than {} MB", max_bytes / MB)));
        }
        let mut rest = &chunk[..];
        while let Some(end) = rest.iter().position(|&b| b == b'\n') {
            if pending.is_empty() {
                reader.line(&rest[..end])?;
            } else {
                pending.extend_from_slice(&rest[..end]);
                reader.line(&pending)?;
                pending.clear();
            }
            rest = &rest[end + 1..];
        }
        pending.extend_from_slice(rest);
    }
    reader.line(&pending)?; // a last line without a newline
    reader.finish()
}

/// The columns of an NDJSON request, filled a line at a time.
#[derive(Default)]
struct NdjsonColumns {
    columns: Option<Vec<Column>>,
    lines: usize,
}

impl NdjsonColumns {
    fn line(&mut self, line: &[u8]) -> Result<(), ApiError> {
        self.lines += 1;
        if line.iter().all(u8::is_ascii_whitespace) {
            return Ok(());
        }
        let number = self.lines;
        let bad = |message: String| ApiError::bad_request(format!("line {number}: {message}"));
        match &mut self.columns {
            None => {
                let header: Header = serde_json::from_slice(line)
                    .map_err(|e| bad(format!("expected the header {{\"columns\": <count>}} ({e})")))?;
                if header.columns > MAX_COLUMNS {
                    return Err(bad(format!("more than {MAX_COLUMNS} columns")));
                }
                self.columns = Some((0..header.columns).map(|_| Column::default()).collect());
            }
            Some(columns) => {
                let Entry(column, value, count) = serde_json::from_slice(line)
                    .map_err(|e| bad(format!("expected [<column>, <value>, <count>] ({e})")))?;
                let announced = columns.len();
                let column = columns
                    .get_mut(column)
                    .ok_or_else(|| bad(format!("column {column}, but the header announced {announced}")))?;
                column.values.push(&value);
                column.counts.push(count);
            }
        }
        Ok(())
    }

    fn finish(self) -> Result<Vec<Column>, ApiError> {
        self.columns.ok_or_else(|| ApiError::bad_request("the request has no header line".into()))
    }
}

/// {"columns":[{"scores":[...]},...]}, serialized a piece at a time while it is sent
fn scores_body(columns: Vec<Vec<f64>>) -> Body {
    if columns.is_empty() {
        return Body::from(r#"{"columns":[]}"#);
    }
    // (column, first score, last score + 1) per piece; an empty column is one empty piece
    let pieces: Vec<(usize, usize, usize)> = columns
        .iter()
        .enumerate()
        .flat_map(|(c, scores)| {
            let starts: Vec<usize> = if scores.is_empty() { vec![0] } else { (0..scores.len()).step_by(SCORES_PER_PIECE).collect() };
            starts.into_iter().map(move |start| (c, start, (start + SCORES_PER_PIECE).min(scores.len())))
        })
        .collect();
    let last = pieces.len() - 1;
    let pieces = pieces.into_iter().enumerate().map(move |(p, (c, start, end))| {
        let mut out = Vec::with_capacity((end - start) * 20 + 32);
        if start == 0 {
            out.extend_from_slice(if c == 0 { br#"{"columns":["# } else { b"," });
            out.extend_from_slice(br#"{"scores":["#);
        } else {
            out.push(b',');
        }
        for (k, score) in columns[c][start..end].iter().enumerate() {
            if k > 0 {
                out.push(b',');
            }
            serde_json::to_writer(&mut out, score).expect("a number serializes");
        }
        if end == columns[c].len() {
            out.extend_from_slice(b"]}");
        }
        if p == last {
            out.extend_from_slice(b"]}");
        }
        Ok::<_, Infallible>(Bytes::from(out))
    });
    Body::from_stream(futures_util::stream::iter(pieces))
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let path = std::env::var("DETECTOR_JSON").unwrap_or_else(|_| DEFAULT_DETECTOR.into());
    let addr: SocketAddr = std::env::var("DETECTOR_ADDR").unwrap_or_else(|_| "127.0.0.1:8095".into()).parse()?;
    let int8 = std::env::var("DETECTOR_INT8").map_or(true, |v| v != "0");
    let max_body_mb: usize = std::env::var("DETECTOR_MAX_BODY_MB").map_or(Ok(2048), |v| v.parse())?;

    let started = Instant::now();
    let detector = Detector::load_with(&path, int8)?;
    eprintln!("loaded {path}{} in {:.1}s", if int8 { " (int8)" } else { "" }, started.elapsed().as_secs_f64());

    let app = router(Arc::new(AppState { detector, path, int8, max_body_bytes: max_body_mb * MB }));
    let listener = tokio::net::TcpListener::bind(addr).await?;
    eprintln!("listening on http://{addr}");
    axum::serve(listener, app).with_graceful_shutdown(shutdown_signal()).await?;
    Ok(())
}

/// stop on Ctrl-C or SIGTERM (docker stop), finishing requests in progress
async fn shutdown_signal() {
    let terminate = async {
        if let Ok(mut signal) = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate()) {
            signal.recv().await;
        }
    };
    tokio::select! {
        _ = tokio::signal::ctrl_c() => {},
        _ = terminate => {},
    }
}

#[cfg(test)]
mod tests {
    //! Runs the router in-process with the default detector (trimmed, int8) from detector/models (gitignored, made
    //! by the training scripts); each test passes without checking anything when that detector is not on this machine.

    use std::sync::OnceLock;

    use axum::body::Body;
    use axum::http::Request;
    use http_body_util::BodyExt;
    use tower::ServiceExt;

    use super::*;

    fn app() -> Option<Router> {
        static STATE: OnceLock<Option<Arc<AppState>>> = OnceLock::new();
        let state = STATE.get_or_init(|| {
            if !std::path::Path::new(DEFAULT_DETECTOR).exists() {
                eprintln!("skipped: no detector at {DEFAULT_DETECTOR}");
                return None;
            }
            let detector = Detector::load_with(DEFAULT_DETECTOR, true).expect("detector loads");
            Some(Arc::new(AppState { detector, path: DEFAULT_DETECTOR.into(), int8: true, max_body_bytes: 16 * MB }))
        });
        state.clone().map(router)
    }

    async fn post_ndjson(app: Router, body: String) -> (StatusCode, serde_json::Value) {
        let request = Request::post("/score")
            .header("content-type", "application/x-ndjson")
            .body(Body::from(body))
            .unwrap();
        let response = app.oneshot(request).await.unwrap();
        let status = response.status();
        let bytes = response.into_body().collect().await.unwrap().to_bytes();
        (status, serde_json::from_slice(&bytes).unwrap())
    }

    fn cities() -> (Vec<&'static str>, Vec<f64>) {
        let mut values: Vec<&str> = vec![
            "Amsterdam", "Rotterdam", "Utrecht", "Eindhoven", "Groningen", "Tilburg", "Almere", "Breda", "Nijmegen",
            "Apeldoorn", "Haarlem", "Arnhem", "Enschede", "Amersfoort", "Zaanstad", "Leiden", "Maastricht",
            "Dordrecht", "Zoetermeer", "Zwolle",
        ];
        values.push("onbekend");
        let counts: Vec<f64> = (0..values.len()).map(|i| 3.0 + (i % 5) as f64).collect();
        (values, counts)
    }

    async fn post_score(app: Router, body: serde_json::Value) -> (StatusCode, serde_json::Value) {
        let request = Request::post("/score")
            .header("content-type", "application/json")
            .body(Body::from(body.to_string()))
            .unwrap();
        let response = app.oneshot(request).await.unwrap();
        let status = response.status();
        let bytes = response.into_body().collect().await.unwrap().to_bytes();
        (status, serde_json::from_slice(&bytes).unwrap())
    }

    #[tokio::test]
    async fn health_reports_the_loaded_detector() {
        let Some(app) = app() else { return };
        let response = app.oneshot(Request::get("/health").body(Body::empty()).unwrap()).await.unwrap();
        assert_eq!(response.status(), StatusCode::OK);
        let body: serde_json::Value =
            serde_json::from_slice(&response.into_body().collect().await.unwrap().to_bytes()).unwrap();
        assert_eq!(body["status"], "ok");
    }

    #[tokio::test]
    async fn the_placeholder_gets_the_highest_score() {
        let Some(app) = app() else { return };
        let (values, counts) = cities();

        let (status, body) =
            post_score(app, json!({"columns": [{"values": values, "counts": counts}, {"values": [], "counts": []}]})).await;

        assert_eq!(status, StatusCode::OK);
        let scores: Vec<f64> = serde_json::from_value(body["columns"][0]["scores"].clone()).unwrap();
        assert_eq!(scores.len(), values.len());
        let best = (0..scores.len()).max_by(|&a, &b| scores[a].total_cmp(&scores[b])).unwrap();
        assert_eq!(values[best], "onbekend");
        assert_eq!(body["columns"][1]["scores"], json!([]));
    }

    #[tokio::test]
    async fn ndjson_lines_score_the_same_as_json() {
        let Some(app) = app() else { return };
        let (values, counts) = cities();
        let other = ["ja", "nee", "-"];
        // three columns: the cities, an empty one, and one whose lines are mixed in with the cities'
        let mut lines = vec![json!({"columns": 3}).to_string()];
        for (i, (value, count)) in values.iter().zip(&counts).enumerate() {
            lines.push(json!([0, value, count]).to_string());
            if let Some(value) = other.get(i) {
                lines.push(json!([2, value, i + 1]).to_string());
            }
        }

        let (status, streamed) = post_ndjson(app.clone(), lines.join("\n") + "\n").await;
        let (_, whole) = post_score(app, json!({"columns": [
            {"values": values, "counts": counts},
            {"values": [], "counts": []},
            {"values": other, "counts": [1, 2, 3]}]})).await;

        assert_eq!(status, StatusCode::OK);
        assert_eq!(streamed, whole);
        assert_eq!(streamed["columns"][1]["scores"], json!([]));
    }

    #[tokio::test]
    async fn an_ndjson_count_that_is_not_positive_is_refused() {
        let Some(app) = app() else { return };
        let (status, body) = post_ndjson(app, "{\"columns\": 1}\n[0, \"a\", 0]".into()).await;
        assert_eq!(status, StatusCode::BAD_REQUEST);
        assert!(body["error"].as_str().unwrap().contains("every count must be a positive number"));
    }

    #[test]
    fn scores_body_writes_pieces_that_make_one_json_document() {
        let scores: Vec<f64> = (0..SCORES_PER_PIECE * 2 + 5).map(|i| i as f64 / 3.0).collect();
        let body = scores_body(vec![vec![], scores.clone(), vec![-1.5]]);
        let bytes = tokio::runtime::Runtime::new().unwrap().block_on(body.collect()).unwrap().to_bytes();
        let parsed: serde_json::Value = serde_json::from_slice(&bytes).unwrap();
        let columns: Vec<Vec<f64>> = parsed["columns"]
            .as_array()
            .unwrap()
            .iter()
            .map(|c| serde_json::from_value(c["scores"].clone()).unwrap())
            .collect();
        assert_eq!(columns.len(), 3);
        assert!(columns[0].is_empty());
        assert_eq!(columns[1].len(), scores.len());
        // serde_json's default parser can be one unit off in the last place
        assert!(columns[1].iter().zip(&scores).all(|(a, b)| (a - b).abs() <= 1e-12 * b.abs().max(1.0)));
        assert_eq!(columns[2], vec![-1.5]);
    }

    #[tokio::test]
    async fn ndjson_lines_split_across_chunks_are_read_whole() {
        let text = "{\"columns\": 2}\n[1, \"één\", 2]\n\n[0, \"a\\nb\", 1]\n[1, \"x\", 3]";
        // every few bytes a new chunk, splitting lines and characters
        let chunks: Vec<Result<Bytes, Infallible>> =
            text.as_bytes().chunks(3).map(|c| Ok(Bytes::copy_from_slice(c))).collect();

        let columns = read_ndjson(Body::from_stream(futures_util::stream::iter(chunks)), MB).await.unwrap();

        assert_eq!(columns.len(), 2);
        assert_eq!(columns[0].values.iter().collect::<Vec<_>>(), vec!["a\nb"]);
        assert_eq!(columns[1].values.iter().collect::<Vec<_>>(), vec!["één", "x"]);
        assert_eq!(columns[1].counts, vec![2.0, 3.0]);
    }

    #[tokio::test]
    async fn an_ndjson_request_must_start_with_its_header_and_stay_within_it() {
        let no_header = read_ndjson(Body::from("[0, \"a\", 1]\n"), MB).await.unwrap_err();
        assert_eq!(no_header.0, StatusCode::BAD_REQUEST);
        assert!(no_header.1.starts_with("line 1: expected the header"), "{}", no_header.1);

        let empty = read_ndjson(Body::from(""), MB).await.unwrap_err();
        assert!(empty.1.contains("no header line"), "{}", empty.1);

        let unknown = read_ndjson(Body::from("{\"columns\": 1}\n[0, \"a\", 1]\n[1, \"b\", 1]\n"), MB).await.unwrap_err();
        assert_eq!(unknown.1, "line 3: column 1, but the header announced 1");
    }

    #[tokio::test]
    async fn an_ndjson_request_above_the_limit_is_refused() {
        let error = read_ndjson(Body::from(format!("{{\"columns\": 1}}\n{}", "[0, \"a\", 1]\n".repeat(100))), 64)
            .await
            .unwrap_err();
        assert_eq!(error.0, StatusCode::PAYLOAD_TOO_LARGE);
    }

    #[tokio::test]
    async fn a_column_whose_counts_do_not_match_is_refused() {
        let Some(app) = app() else { return };
        let (status, body) = post_score(app, json!({"columns": [{"values": ["a", "b"], "counts": [1]}]})).await;
        assert_eq!(status, StatusCode::BAD_REQUEST);
        assert!(body["error"].as_str().unwrap().contains("differ in length"));
    }
}
