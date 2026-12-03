use laravel::db;
use laravel::prelude::*;

pub async fn index() -> laravel::Result<Json<Vec<String>>> {
    let tables = db::query!(
        "SELECT table_name::text FROM information_schema.tables
         WHERE table_schema = current_schema() AND table_type = 'BASE TABLE'
         ORDER BY table_name"
    )
    .select_as::<String>()
    .await?;

    Ok(Json(tables))
}
