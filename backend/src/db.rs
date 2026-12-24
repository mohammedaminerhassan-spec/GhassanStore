use anyhow::Context;
use sqlx::postgres::PgPoolOptions;
use sqlx::PgPool;

pub async fn connect(database_url: &str, max_connections: u32) -> anyhow::Result<PgPool> {
    let pool = PgPoolOptions::new()
        .max_connections(max_connections)
        .min_connections(1)
        .acquire_timeout(std::time::Duration::from_secs(10))
        .idle_timeout(std::time::Duration::from_secs(300))
        .max_lifetime(std::time::Duration::from_secs(1800))
        .connect(database_url)
        .await
        .context("connecting to PostgreSQL")?;
    let mut migrator = sqlx::migrate!("./migrations");
    // Existing installations may have applied the legacy append-only 1..65
    // history. The consolidated branch keeps exactly five new forward layers.
    migrator.set_ignore_missing(true);
    migrator.run(&pool).await.context("running migrations")?;
    Ok(pool)
}
