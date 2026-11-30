use crate::state::AppState;
use axum::Router;
use tower_http::trace::{DefaultOnResponse, TraceLayer};
use tracing::Level;

mod articles;
mod health;
mod thumb;

pub fn router() -> Router<AppState> {
    // Only /articles is logged. /health is called every 30 s by the container's health
    // check and /thumb once per image, so logging them buries everything else.
    // (A layer only wraps the routes added before it.)
    Router::new()
        .merge(articles::router())
        .layer(TraceLayer::new_for_http().on_response(DefaultOnResponse::new().level(Level::INFO)))
        .merge(health::router())
        .merge(thumb::router())
}
