use async_trait::async_trait;
use chrono::{DateTime, NaiveDateTime, Utc};
use sqlx::PgPool;
use uuid::Uuid;

use super::domain::{Event, EventChanges, EventError, EventId, NewEvent};
use super::service::EventRepository;
use crate::common::Violation;
use crate::venues::domain::{City, VenueId, VenueName, VenueSummary, time_zone};

pub struct PgEventRepository {
    pool: PgPool,
}

impl PgEventRepository {
    pub fn new(pool: PgPool) -> Self {
        Self { pool }
    }
}

// ---------- Righe del DB ----------

/// Riga "piatta" della JOIN event + venue.
#[derive(sqlx::FromRow)]
struct EventRow {
    id: i64,
    organizer_id: Uuid,
    name: String,
    currency: String,
    sale_start: NaiveDateTime,
    published_at: Option<DateTime<Utc>>,
    venue_id: i64,
    venue_name: String,
    venue_city: String,
    venue_time_zone: String,
}

impl EventRow {
    fn into_event(self) -> Result<Event, EventError> {
        Ok(Event {
            id: EventId(self.id),
            venue: venue_summary(
                self.venue_id,
                self.venue_name,
                self.venue_city,
                &self.venue_time_zone,
            )?,
            organizer_id: self.organizer_id,
            name: self.name,
            currency: self.currency,
            sale_start: self.sale_start,
            published_at: self.published_at,
        })
    }
}

#[derive(sqlx::FromRow)]
struct VenueRow {
    id: i64,
    name: String,
    city: String,
    time_zone: String,
}

fn venue_summary(
    id: i64,
    name: String,
    city: String,
    zone: &str,
) -> Result<VenueSummary, EventError> {
    let invalid =
        |v: Violation| EventError::Storage(format!("invalid venue {id} in the database: {v:?}"));
    Ok(VenueSummary {
        id: VenueId::new(id),
        name: VenueName::try_from(name).map_err(invalid)?,
        city: City::try_from(city).map_err(invalid)?,
        time_zone: time_zone(zone).map_err(invalid)?,
    })
}

// macro per permettere il concat
macro_rules! select_event {
    () => {
        "SELECT e.id, e.organizer_id, e.name, e.currency, e.sale_start, e.published_at,
                v.id AS venue_id, v.name AS venue_name, v.city AS venue_city,
                v.time_zone AS venue_time_zone
         FROM event e
         JOIN venue v ON v.id = e.venue_id"
    };
}

// ---------- Errori ----------

fn storage(err: sqlx::Error) -> EventError {
    tracing::error!(error = %err, "database error");
    EventError::Storage(err.to_string())
}

fn is_foreign_key_violation(err: &sqlx::Error) -> bool {
    matches!(err, sqlx::Error::Database(db) if db.is_foreign_key_violation())
}

// ---------- Implementazione della porta ----------

#[async_trait]
impl EventRepository for PgEventRepository {
    async fn find(&self, id: EventId) -> Result<Option<Event>, EventError> {
        let row: Option<EventRow> = sqlx::query_as(concat!(select_event!(), " WHERE e.id = $1"))
            .bind(id.0)
            .fetch_optional(&self.pool)
            .await
            .map_err(storage)?;
        row.map(EventRow::into_event).transpose()
    }

    async fn list_published(
        &self,
        city: Option<&str>,
        after: Option<EventId>,
        limit: i64,
    ) -> Result<Vec<Event>, EventError> {
        let sql = concat!(
            select_event!(),
            " WHERE e.published_at IS NOT NULL
                AND ($1::text IS NULL OR v.city = $1)
                AND ($2::bigint IS NULL OR e.id > $2)
              ORDER BY e.id
              LIMIT $3"
        );
        let rows: Vec<EventRow> = sqlx::query_as(sql)
            .bind(city)
            .bind(after.map(|a| a.0))
            .bind(limit)
            .fetch_all(&self.pool)
            .await
            .map_err(storage)?;
        rows.into_iter().map(EventRow::into_event).collect()
    }

    async fn venue_summary(&self, id: VenueId) -> Result<Option<VenueSummary>, EventError> {
        let row: Option<VenueRow> =
            sqlx::query_as("SELECT id, name, city, time_zone FROM venue WHERE id = $1")
                .bind(id.get())
                .fetch_optional(&self.pool)
                .await
                .map_err(storage)?;
        row.map(|r| venue_summary(r.id, r.name, r.city, &r.time_zone))
            .transpose()
    }

    async fn insert(&self, new: NewEvent) -> Result<Event, EventError> {
        let result: Result<(i64,), sqlx::Error> = sqlx::query_as(
            "INSERT INTO event (venue_id, organizer_id, name, currency, sale_start)
             VALUES ($1, $2, $3, $4, $5)
             RETURNING id",
        )
        .bind(new.venue_id.get())
        .bind(new.organizer_id)
        .bind(&new.name)
        .bind(&new.currency)
        .bind(new.sale_start)
        .fetch_one(&self.pool)
        .await;

        let (id,) = match result {
            Ok(row) => row,
            // Il venue è sparito tra il controllo del service e l'INSERT: la FK lo blocca.
            Err(e) if is_foreign_key_violation(&e) => {
                return Err(EventError::UnknownVenue(new.venue_id));
            }
            Err(e) => return Err(storage(e)),
        };

        let id = EventId(id);
        self.find(id).await?.ok_or(EventError::NotFound(id))
    }

    async fn update(&self, id: EventId, changes: &EventChanges) -> Result<Event, EventError> {
        // COALESCE($n, colonna): se il parametro è NULL (campo non inviato) resta il valore attuale.
        let result = sqlx::query(
            "UPDATE event SET
                 name       = COALESCE($2, name),
                 venue_id   = COALESCE($3, venue_id),
                 currency   = COALESCE($4, currency),
                 sale_start = COALESCE($5, sale_start)
             WHERE id = $1",
        )
        .bind(id.0)
        .bind(changes.name.as_deref())
        .bind(changes.venue_id.map(|v| v.get()))
        .bind(changes.currency.as_deref())
        .bind(changes.sale_start)
        .execute(&self.pool)
        .await;

        match result {
            Ok(done) if done.rows_affected() == 0 => return Err(EventError::NotFound(id)),
            Ok(_) => {}
            // TODO: con sessioni già create il venue non può cambiare (Foreign Key di session_seat):
            // il service dovrà rifiutarlo prima, con un 409.
            Err(e) if is_foreign_key_violation(&e) && changes.venue_id.is_some() => {
                return Err(EventError::UnknownVenue(changes.venue_id.unwrap()));
            }
            Err(e) => return Err(storage(e)),
        }

        self.find(id).await?.ok_or(EventError::NotFound(id))
    }

    async fn delete(&self, id: EventId) -> Result<(), EventError> {
        // Le Foreign Key non hanno ON DELETE CASCADE: si cancellano prima i figli, dal più "profondo".
        // Tutto in una transazione: o sparisce tutto, o non cambia niente.
        let mut tx = self.pool.begin().await.map_err(storage)?;
        for sql in [
            "DELETE FROM session_seat WHERE event_id = $1",
            "DELETE FROM price_tier WHERE event_id = $1",
            "DELETE FROM session WHERE event_id = $1",
            "DELETE FROM event WHERE id = $1",
        ] {
            sqlx::query(sql)
                .bind(id.0)
                .execute(&mut *tx)
                .await
                .map_err(storage)?;
        }
        tx.commit().await.map_err(storage)
    }
}

// ------------------------- STORE TESTS (real database) ------------------------

/// The store against a real Postgres. `sqlx::test` creates a fresh database through
/// `DATABASE_URL`, applies the migrations, runs the test and then drops the database.
/// Ignored by default because the CI has no database: run it with
/// `cargo test -- --ignored` while the Postgres of docker compose is up.
#[cfg(test)]
mod tests {
    use super::*;
    use crate::events::fake::new_event;

    async fn insert_venue(pool: &PgPool, city: &str) -> i64 {
        sqlx::query_scalar(
            "INSERT INTO venue (name, city, time_zone, owner_id)
             VALUES ('Teatro Regio', $1, 'Europe/Rome', $2) RETURNING id",
        )
        .bind(city)
        .bind(Uuid::new_v4())
        .fetch_one(pool)
        .await
        .unwrap()
    }

    async fn publish(pool: &PgPool, id: EventId) {
        sqlx::query("UPDATE event SET published_at = now() WHERE id = $1")
            .bind(id.0)
            .execute(pool)
            .await
            .unwrap();
    }

    #[sqlx::test]
    #[ignore = "needs a Postgres: run with `cargo test -- --ignored`"]
    async fn an_inserted_event_reads_back_with_its_venue(pool: PgPool) {
        let repo = PgEventRepository::new(pool.clone());
        let venue = insert_venue(&pool, "Torino").await;

        let created = repo.insert(new_event(venue, Uuid::new_v4())).await.unwrap();

        assert_eq!(repo.find(created.id).await.unwrap(), Some(created.clone()));
        assert_eq!(created.venue.city.as_str(), "Torino");
        assert!(created.published_at.is_none());
    }

    #[sqlx::test]
    #[ignore = "needs a Postgres: run with `cargo test -- --ignored`"]
    async fn inserting_with_a_missing_venue_is_unknown_venue(pool: PgPool) {
        let repo = PgEventRepository::new(pool);
        let err = repo
            .insert(new_event(999, Uuid::new_v4()))
            .await
            .unwrap_err();
        assert_eq!(err, EventError::UnknownVenue(VenueId::new(999)));
    }

    #[sqlx::test]
    #[ignore = "needs a Postgres: run with `cargo test -- --ignored`"]
    async fn update_changes_only_the_fields_sent(pool: PgPool) {
        let repo = PgEventRepository::new(pool.clone());
        let venue = insert_venue(&pool, "Torino").await;
        let created = repo.insert(new_event(venue, Uuid::new_v4())).await.unwrap();

        let changes = EventChanges {
            name: Some("Winter Tour".into()),
            ..Default::default()
        };
        let updated = repo.update(created.id, &changes).await.unwrap();

        assert_eq!(updated.name, "Winter Tour");
        assert_eq!(updated.currency, created.currency);
        assert_eq!(updated.sale_start, created.sale_start);
        assert_eq!(updated.venue, created.venue);
    }

    #[sqlx::test]
    #[ignore = "needs a Postgres: run with `cargo test -- --ignored`"]
    async fn updating_a_missing_event_is_not_found(pool: PgPool) {
        let repo = PgEventRepository::new(pool);
        let err = repo
            .update(EventId(42), &EventChanges::default())
            .await
            .unwrap_err();
        assert_eq!(err, EventError::NotFound(EventId(42)));
    }

    #[sqlx::test]
    #[ignore = "needs a Postgres: run with `cargo test -- --ignored`"]
    async fn list_returns_published_events_by_city_after_the_cursor(pool: PgPool) {
        let repo = PgEventRepository::new(pool.clone());
        let torino = insert_venue(&pool, "Torino").await;
        let milano = insert_venue(&pool, "Milano").await;
        let organizer = Uuid::new_v4();

        let a = repo.insert(new_event(torino, organizer)).await.unwrap();
        repo.insert(new_event(torino, organizer)).await.unwrap(); // stays a draft
        let c = repo.insert(new_event(torino, organizer)).await.unwrap();
        let d = repo.insert(new_event(milano, organizer)).await.unwrap();
        for id in [a.id, c.id, d.id] {
            publish(&pool, id).await;
        }

        let ids = |events: Vec<Event>| events.into_iter().map(|e| e.id).collect::<Vec<_>>();
        let all = repo.list_published(None, None, 10).await.unwrap();
        let torino_only = repo.list_published(Some("Torino"), None, 10).await.unwrap();
        let after_a = repo.list_published(None, Some(a.id), 10).await.unwrap();
        let first = repo.list_published(None, None, 1).await.unwrap();

        assert_eq!(ids(all), vec![a.id, c.id, d.id]);
        assert_eq!(ids(torino_only), vec![a.id, c.id]);
        assert_eq!(ids(after_a), vec![c.id, d.id]);
        assert_eq!(ids(first), vec![a.id]);
    }

    #[sqlx::test]
    #[ignore = "needs a Postgres: run with `cargo test -- --ignored`"]
    async fn delete_removes_the_event_and_its_sessions(pool: PgPool) {
        let repo = PgEventRepository::new(pool.clone());
        let venue = insert_venue(&pool, "Torino").await;
        let created = repo.insert(new_event(venue, Uuid::new_v4())).await.unwrap();
        sqlx::query(
            "INSERT INTO session (event_id, starts_at, ends_at, sale_end)
             VALUES ($1, '2026-12-05T20:00:00', '2026-12-05T22:00:00', '2026-12-05T19:00:00')",
        )
        .bind(created.id.0)
        .execute(&pool)
        .await
        .unwrap();

        repo.delete(created.id).await.unwrap();

        assert_eq!(repo.find(created.id).await.unwrap(), None);
        let sessions: i64 = sqlx::query_scalar("SELECT count(*) FROM session WHERE event_id = $1")
            .bind(created.id.0)
            .fetch_one(&pool)
            .await
            .unwrap();
        assert_eq!(sessions, 0);
    }
}
