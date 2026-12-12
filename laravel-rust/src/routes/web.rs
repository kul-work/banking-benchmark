use laravel::http::middleware::PreventRequestForgery;
use laravel::prelude::*;

use crate::http::handlers::{tables, welcome};
use crate::models::User;

use serde_json::json;

pub fn routes(route: &mut Router) {
    route.get("/", welcome::show);

    route.get("/hello", async || "Hello, World!");
    route.get("/tables", tables::index);
    route.get("/health", async || Json(json!({
                "status": "healthy",
                "timestamp": chrono::Utc::now().to_rfc3339(),
                "version": env!("CARGO_PKG_VERSION")
            })));
    route.get("/users/{user}", async |user: User| user.name);

    route
        .fallback(async || laravel::abort(404))
        .without_middleware::<PreventRequestForgery>();
}
