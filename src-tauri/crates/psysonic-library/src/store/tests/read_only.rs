use rusqlite::Connection;

use super::super::LibraryStore;
use super::TestDatabase;

fn insert_artist(store: &LibraryStore, id: &str, name: &str) -> Result<(), String> {
    store.with_conn("test.insert_artist", |conn| {
        conn.execute(
            "INSERT INTO artist (server_id, id, name, synced_at, raw_json) VALUES ('s1', ?1, ?2, 1, '{}')",
            [id, name],
        )
        .map(|_| ())
    })
}

fn artist_names(store: &LibraryStore) -> Vec<String> {
    store
        .with_read_conn(|conn| {
            conn.prepare("SELECT name FROM artist ORDER BY psysonic_lower_name(name)")?
                .query_map([], |row| row.get(0))?
                .collect()
        })
        .unwrap()
}

#[test]
fn read_only_store_reads_what_the_app_left_and_refuses_writes() {
    let db = TestDatabase::new("read-only-closed-app");
    {
        let app = LibraryStore::open_path_for_test(&db.path).unwrap();
        insert_artist(&app, "a2", "band B").unwrap();
        insert_artist(&app, "a1", "Band A").unwrap();
    }

    let store = LibraryStore::open_read_only(&db.path).unwrap();

    assert_eq!(artist_names(&store), ["Band A", "band B"]);
    assert!(insert_artist(&store, "a3", "Band C").is_err());
}

#[test]
fn the_app_opens_and_writes_while_a_read_only_store_is_open() {
    let db = TestDatabase::new("read-only-then-app");
    drop(LibraryStore::open_path_for_test(&db.path).unwrap());
    let reader = LibraryStore::open_read_only(&db.path).unwrap();
    assert!(artist_names(&reader).is_empty());

    let app = LibraryStore::open_path_for_test(&db.path).unwrap();
    insert_artist(&app, "a1", "Band A").unwrap();

    assert_eq!(artist_names(&reader), ["Band A"]);
}

#[test]
fn read_only_open_leaves_a_missing_library_missing() {
    let db = TestDatabase::new("read-only-missing");

    assert!(LibraryStore::open_read_only(&db.path).is_err());
    assert!(!db.path.exists());
}

#[test]
fn read_only_open_refuses_a_library_the_app_still_has_to_migrate() {
    let db = TestDatabase::new("read-only-old-schema");
    drop(LibraryStore::open_path_for_test(&db.path).unwrap());
    Connection::open(&db.path)
        .unwrap()
        .execute(
            "DELETE FROM schema_migrations WHERE version = (SELECT MAX(version) FROM schema_migrations)",
            [],
        )
        .unwrap();

    assert!(LibraryStore::open_read_only(&db.path).is_err());
}

#[test]
fn read_only_store_reads_with_the_identity_keys_it_finds() {
    let db = TestDatabase::new("read-only-stale-keys");
    let app = LibraryStore::open_path_for_test(&db.path).unwrap();
    insert_artist(&app, "a1", "Band A").unwrap();
    app.with_conn("test.invalidate", |conn| {
        conn.execute(
            "INSERT INTO identity_invalidation (server_id, kind, entity_id) VALUES ('s1', 'server', '')",
            [],
        )
        .map(|_| ())
    })
    .unwrap();
    drop(app);

    let store = LibraryStore::open_read_only(&db.path).unwrap();

    // Only the app can bring the keys up to date; until then a list with the odd duplicate
    // beats none.
    assert_eq!(
        crate::identity::ensure_cluster_keys_built(&store, "s1"),
        Ok(0)
    );
}

#[test]
fn a_reader_that_comes_and_goes_leaves_the_library_the_app_writes_undamaged() {
    use std::sync::atomic::{AtomicBool, Ordering};
    const ROWS: usize = 3000;

    let db = TestDatabase::new("read-only-beside-writes");
    let app = LibraryStore::open_path_for_test(&db.path).unwrap();
    let done = AtomicBool::new(false);

    std::thread::scope(|threads| {
        let readers: Vec<_> = (0..3)
            .map(|_| {
                threads.spawn(|| {
                    let mut opened = 0;
                    while !done.load(Ordering::Relaxed) || opened == 0 {
                        // Closing one connection must not take the locks of the others along.
                        let car = LibraryStore::open_read_only(&db.path).unwrap();
                        let mut seen = 0;
                        for _ in 0..5 {
                            let now = artist_names(&car).len();
                            assert!(now >= seen, "rows vanished: {seen}, then {now}");
                            seen = now;
                        }
                        opened += 1;
                    }
                    opened
                })
            })
            .collect();
        for i in 0..ROWS {
            insert_artist(&app, &format!("a{i}"), &format!("Band {i}")).unwrap();
            if i % 500 == 0 {
                app.with_conn("test.checkpoint", |conn| {
                    conn.query_row("PRAGMA wal_checkpoint(TRUNCATE)", [], |_| Ok(()))
                })
                .unwrap();
            }
        }
        done.store(true, Ordering::Relaxed);
        for reader in readers {
            assert!(reader.join().unwrap() > 0);
        }
    });
    drop(app);

    let check: String = Connection::open(&db.path)
        .unwrap()
        .query_row("PRAGMA integrity_check", [], |row| row.get(0))
        .unwrap();
    assert_eq!(check, "ok");
    let left = LibraryStore::open_read_only(&db.path).unwrap();
    assert_eq!(artist_names(&left).len(), ROWS);
}
