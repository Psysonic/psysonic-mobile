//! The one-time tag backfills (genre, mood, label) rebuild projections for tracks that were
//! stored before those projections existed. A library that is still empty has no such tracks:
//! every track that arrives later goes through ingest, which writes all three projections
//! itself. Marking the backfills done while the library is empty keeps them from running as a
//! blocking step on the first start after the initial sync.

use std::time::{SystemTime, UNIX_EPOCH};

use rusqlite::{params, Connection};

/// Marks `migration_id` complete when the library holds no live track; leaves it alone otherwise.
pub(crate) fn mark_done_while_empty(
    conn: &mut Connection,
    migration_id: &str,
) -> rusqlite::Result<()> {
    let now = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0);
    conn.execute(
        "INSERT INTO library_data_migration (id, cursor_rowid, started_at, completed_at) \
         SELECT ?1, 0, ?2, ?2 \
         WHERE NOT EXISTS (SELECT 1 FROM track WHERE deleted = 0) \
         ON CONFLICT(id) DO UPDATE SET \
           completed_at = COALESCE(library_data_migration.completed_at, excluded.completed_at)",
        params![migration_id, now],
    )?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use rusqlite::types::Value;

    use crate::genre_tags_backfill::{
        inspect_genre_tags_backfill, run_genre_tags_backfill_impl, GENRE_TAGS_MIGRATION_ID,
    };
    use crate::label_tags_backfill::{
        inspect_label_tags_backfill, run_label_tags_backfill_impl, LABEL_TAGS_MIGRATION_ID,
    };
    use crate::mood_tags_backfill::{
        inspect_mood_tags_backfill, run_mood_tags_backfill_impl, MOOD_TAGS_MIGRATION_ID,
    };
    use crate::repos::track::{TrackRepository, TrackRow};
    use crate::store::LibraryStore;

    fn tagged_track(id: &str, raw_json: &str) -> TrackRow {
        TrackRow {
            server_id: "s1".into(),
            id: id.into(),
            title: id.into(),
            title_sort: None,
            artist: Some("Artist".into()),
            artist_id: None,
            album: "Album".into(),
            album_id: Some("al1".into()),
            album_artist: None,
            duration_sec: 180,
            track_number: Some(1),
            disc_number: Some(1),
            year: Some(2026),
            genre: Some("Ambient".into()),
            suffix: Some("flac".into()),
            bit_rate: None,
            size_bytes: None,
            cover_art_id: None,
            starred_at: None,
            user_rating: None,
            play_count: None,
            played_at: None,
            server_path: None,
            library_id: Some("lib1".into()),
            isrc: None,
            mbid_recording: None,
            bpm: None,
            replay_gain_track_db: None,
            replay_gain_album_db: None,
            replay_gain_peak: None,
            content_hash: None,
            server_updated_at: None,
            server_created_at: None,
            deleted: false,
            synced_at: 1,
            raw_json: raw_json.into(),
        }
    }

    fn tracks() -> Vec<TrackRow> {
        vec![
            tagged_track(
                "t1",
                r#"{"genres":[{"name":"Ambient"},{"name":"Drone"}],"moods":["Calm","Nocturnal"],"recordLabels":[{"name":"Label A"}]}"#,
            ),
            tagged_track(
                "t2",
                r#"{"tags":{"mood":["Dark"],"recordlabel":["Label B"]}}"#,
            ),
            tagged_track("t3", "{}"),
        ]
    }

    fn needed(store: &LibraryStore) -> [bool; 3] {
        [
            inspect_genre_tags_backfill(store).unwrap().needed,
            inspect_mood_tags_backfill(store).unwrap().needed,
            inspect_label_tags_backfill(store).unwrap().needed,
        ]
    }

    fn snapshot(store: &LibraryStore) -> Vec<Vec<Value>> {
        store
            .with_read_conn(|conn| {
                let mut all = Vec::new();
                for table in ["track_genre", "track_mood", "track_label"] {
                    let mut stmt =
                        conn.prepare(&format!("SELECT * FROM {table} ORDER BY 1, 2, 3"))?;
                    let width = stmt.column_count();
                    let rows = stmt
                        .query_map([], |row| {
                            let mut values = vec![Value::Text(table.into())];
                            for i in 0..width {
                                values.push(row.get::<_, Value>(i)?);
                            }
                            Ok(values)
                        })?
                        .collect::<rusqlite::Result<Vec<_>>>()?;
                    all.extend(rows);
                }
                Ok(all)
            })
            .unwrap()
    }

    #[test]
    fn a_library_synced_from_empty_needs_no_tag_backfill() {
        let store = LibraryStore::open_in_memory();
        // The start before the initial sync.
        assert_eq!(needed(&store), [false, false, false]);

        TrackRepository::new(&store)
            .upsert_batch(&tracks())
            .unwrap();

        // The start after it.
        assert_eq!(needed(&store), [false, false, false]);
    }

    #[test]
    fn a_library_with_tracks_from_before_still_gets_its_backfills() {
        let store = LibraryStore::open_in_memory();
        TrackRepository::new(&store)
            .upsert_batch(&tracks())
            .unwrap();

        assert_eq!(needed(&store), [true, true, true]);
    }

    // Why skipping is safe: the backfills write exactly what ingest already wrote.
    #[test]
    fn the_backfills_change_nothing_after_ingest() {
        let store = LibraryStore::open_in_memory();
        TrackRepository::new(&store)
            .upsert_batch(&tracks())
            .unwrap();
        let after_ingest = snapshot(&store);
        assert!(
            after_ingest.len() >= 8,
            "fixture wrote too few tag rows: {after_ingest:?}"
        );

        run_genre_tags_backfill_impl(&store, None).unwrap();
        run_mood_tags_backfill_impl(&store, None).unwrap();
        run_label_tags_backfill_impl(&store, None).unwrap();

        assert_eq!(snapshot(&store), after_ingest);
        assert_eq!(needed(&store), [false, false, false]);
    }

    #[test]
    fn marking_leaves_a_started_backfill_on_a_full_library_alone() {
        let store = LibraryStore::open_in_memory();
        TrackRepository::new(&store)
            .upsert_batch(&tracks())
            .unwrap();
        for id in [
            GENRE_TAGS_MIGRATION_ID,
            MOOD_TAGS_MIGRATION_ID,
            LABEL_TAGS_MIGRATION_ID,
        ] {
            store
                .with_conn_mut("test.mark", |conn| super::mark_done_while_empty(conn, id))
                .unwrap();
        }

        assert_eq!(needed(&store), [true, true, true]);
    }
}
