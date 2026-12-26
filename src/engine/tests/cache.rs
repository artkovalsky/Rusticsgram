use super::*;

#[test]
fn cache_clear_keeps_the_background_players_queue_intact() {
    let mut e = active();
    e.command(&json!({"cmd":"open","id":77}));
    e.put_message(
        &json!({"id":8,"chat_id":77,"can_be_saved":true,
        "content":{"@type":"messageAudio","audio":{"audio":{"id":12,"size":120}}}}),
        true,
    );
    e.command(&json!({"cmd":"media","playlist":true,"id":8,"chat":77,"generation":e.generation}));
    let queue = e.events.pop().unwrap();
    assert_eq!(queue["event"], "musicQueue");
    e.command(&json!({"cmd":"back"}));
    e.requests.clear();
    let snapshot = cache_snapshot(&mut e, 9);
    e.command(&json!({"cmd":"cacheClear","token":9,"snapshot":snapshot,"confirmed":true,"types":["audio"]}));
    assert!(e.requests.is_empty());
    assert_eq!(e.events.pop().unwrap()["event"], "cacheError");
    e.command(&json!({"cmd":"musicStop","session":queue["session"]}));
    let snapshot = cache_snapshot(&mut e, 10);
    e.command(&json!({"cmd":"cacheClear","token":10,"snapshot":snapshot,"confirmed":true,"types":["photo","audio"]}));
    assert_eq!(ty(&e.requests[0]), "optimizeStorage");
    assert_eq!(
        e.requests[0]["file_types"],
        json!([{"@type":"fileTypePhoto"},
        {"@type":"fileTypeLivePhotoVideo"},{"@type":"fileTypeAudio"}])
    );
}

#[test]
fn cache_sessions_cannot_cross_accounts_or_resurrect_a_closed_panel() {
    let mut e = active();
    e.command(&json!({"cmd":"cacheOpen","token":123}));
    let old = std::mem::take(&mut e.requests);
    state(&mut e, "LoggingOut");
    e.events.clear();
    e.command(&json!({"cmd":"cacheOpen","token":456}));
    for r in old {
        e.update(&json!({"@type":"error","message":"old session","@extra":r["@extra"]}));
    }
    assert!(e.events.is_empty());
    assert!(e.requests.is_empty());
    let mut e = active();
    let snapshot = cache_snapshot(&mut e, 55);
    e.command(&json!({"cmd":"cacheClose","token":55}));
    e.command(
        &json!({"cmd":"cacheLimit","token":55,"snapshot":snapshot,"field":"size","value":524288}),
    );
    assert!(e.requests.is_empty());
}

#[test]
fn cache_limits_use_kib_and_seconds_only_after_tdlib_accepts_them() {
    let mut e = active();
    let snapshot = cache_snapshot(&mut e, 8);
    for (field, value) in [
        ("size", -1),
        ("age", 1),
        ("storage_immunity_delay", 0),
        ("size", 268435456),
    ] {
        e.command(
            &json!({"cmd":"cacheLimit","token":8,"snapshot":snapshot,"field":field,"value":value}),
        );
    }
    assert!(e.requests.is_empty());
    let mut snapshot = snapshot;
    for (field, name, value) in [
        ("size", "storage_max_files_size", 262144),
        ("age", "storage_max_time_from_last_access", 604800),
        ("size", "storage_max_files_size", 0),
    ] {
        let cmd =
            json!({"cmd":"cacheLimit","token":8,"snapshot":snapshot,"field":field,"value":value});
        e.command(&cmd);
        assert!(e.events.is_empty());
        let req = e.requests.pop().unwrap();
        assert_eq!(ty(&req), "setOption");
        assert_eq!(req["name"], name);
        if value == 0 {
            assert_eq!(req["value"], json!({"@type":"optionValueEmpty"}));
        } else {
            assert_eq!(
                req["value"],
                json!({"@type":"optionValueInteger","value":value})
            );
        }
        e.update(&json!({"@type":"ok","@extra":req["@extra"]}));
        let event = e.events.pop().unwrap();
        assert_eq!(event[field], value);
        assert_eq!(event["total"], 210);
        snapshot = event["snapshot"].clone();
        e.command(&cmd);
        assert!(e.requests.is_empty());
    }
    e.command(
        &json!({"cmd":"cacheLimit","token":8,"snapshot":snapshot,"field":"age","value":259200}),
    );
    let req = e.requests.pop().unwrap();
    e.update(&json!({"@type":"error","message":"private","@extra":req["@extra"]}));
    let event = e.events.pop().unwrap();
    assert_eq!(event["event"], "cacheError");
    assert!(!event.to_string().contains("private"));
}

fn cache_snapshot(e: &mut Engine, token: i64) -> V {
    e.command(&json!({"cmd":"cacheOpen","token":token}));
    for r in std::mem::take(&mut e.requests) {
        let u = if ty(&r) == "getStorageStatistics" {
            json!({"@type":"storageStatistics","size":210,"count":3,"@extra":r["@extra"],
                "by_chat":[{"by_file_type":[
                    {"file_type":{"@type":"fileTypePhoto"},"size":80,"count":1},
                    {"file_type":{"@type":"fileTypeAudio"},"size":120,"count":1},
                    {"file_type":{"@type":"fileTypeSecure"},"size":10,"count":1}]}]})
        } else {
            json!({"@type":"optionValueEmpty","@extra":r["@extra"]})
        };
        e.update(&u);
    }
    let event = e.events.pop().unwrap();
    assert_eq!(event["event"], "cache");
    event["snapshot"].clone()
}

#[test]
fn cache_clear_consumes_a_confirmed_snapshot_and_never_uses_empty_filters() {
    let mut e = active();
    let snapshot = cache_snapshot(&mut e, 11);
    let mut clear = json!({"cmd":"cacheClear","token":11,"snapshot":snapshot,"confirmed":true});
    for invalid in [
        json!([]),
        json!(["other"]),
        json!(["photo", "secret"]),
        json!(["video"]),
        json!(["photo", "photo"]),
        json!(["fileTypePhoto"]),
    ] {
        clear["types"] = invalid;
        e.command(&clear);
    }
    clear["types"] = json!(["audio"]);
    clear["confirmed"] = json!(false);
    e.command(&clear);
    clear["confirmed"] = json!(true);
    clear["token"] = json!(10);
    e.command(&clear);
    clear["token"] = json!(11);
    clear["snapshot"] = json!(0);
    e.command(&clear);
    assert!(e.requests.is_empty());
    clear["snapshot"] = snapshot;
    e.command(&clear);
    e.command(&clear);
    assert_eq!(e.requests.len(), 1);
    let r = e.requests.pop().unwrap();
    assert_eq!(ty(&r), "optimizeStorage");
    assert_eq!(r["file_types"], json!([{"@type":"fileTypeAudio"}]));
    for field in ["size", "ttl", "count", "immunity_delay"] {
        assert_eq!(r[field], 0);
    }
    assert_eq!(r["return_deleted_file_statistics"], false);
    e.update(&json!({"@type":"storageStatistics","size":90,"count":2,"@extra":r["@extra"],
        "by_chat":[{"by_file_type":[{"file_type":{"@type":"fileTypePhoto"},"size":80,"count":1}]}]}));
    let event = e.events.pop().unwrap();
    assert_eq!(event["total"], 90);
    assert_eq!(event["items"]["other"]["bytes"], 10);
    assert_ne!(event["snapshot"], clear["snapshot"]);
    e.command(&clear);
    assert!(e.requests.is_empty());
}

#[test]
fn cache_blocks_cleanup_during_transfers_and_discards_obsolete_responses() {
    let mut e = active();
    let snapshot = cache_snapshot(&mut e, 3);
    let clear = json!({"cmd":"cacheClear","token":3,"snapshot":snapshot,"confirmed":true,"types":["audio"]});
    e.uploads.insert((55, 4), "local".into());
    e.command(&clear);
    assert!(e.requests.is_empty());
    assert_eq!(e.events.pop().unwrap()["event"], "cacheError");
    e.uploads.clear();
    e.command(&clear);
    assert!(e.requests.is_empty());
    let mut fresh = clear;
    fresh["snapshot"] = cache_snapshot(&mut e, 3);
    e.command(&fresh);
    let clear_request = e.requests.pop().unwrap();
    e.command(&json!({"cmd":"cacheClose","token":3}));
    e.command(&json!({"cmd":"cacheOpen","token":4}));
    assert!(
        e.requests.is_empty(),
        "a second scan can interrupt TDLib garbage collection"
    );
    e.update(&json!({"@type":"error","message":"private path","@extra":clear_request["@extra"]}));
    assert!(e.events.is_empty());
    assert_eq!(e.requests.len(), 3);
    let r = e.requests.pop().unwrap();
    e.update(&json!({"@type":"error","message":"private path","@extra":r["@extra"]}));
    let event = e.events.pop().unwrap();
    assert_eq!(event["event"], "cacheError");
    assert_eq!(event["token"], 4);
    assert!(!event.to_string().contains("private"));
    e.requests.clear();
    let before_pause = cache_snapshot(&mut e, 5);
    e.command(&json!({"cmd":"foreground","active":false}));
    e.command(&json!({"cmd":"foreground","active":true}));
    e.requests.clear();
    e.command(&json!({"cmd":"cacheClear","token":5,"snapshot":before_pause,"confirmed":true,"types":["audio"]}));
    assert!(e.requests.is_empty());
}

#[test]
fn cache_groups_account_bytes_and_reads_existing_tdlib_limits() {
    let mut e = active();
    e.command(&json!({"cmd":"cacheOpen","token":42}));
    let requests = std::mem::take(&mut e.requests);
    assert_eq!(requests.len(), 3);
    for r in requests.iter().rev() {
        let mut u = match (ty(r), s(&r["name"])) {
            ("getOption", "storage_max_files_size") => {
                json!({"@type":"optionValueInteger","value":"262144"})
            }
            ("getOption", "storage_max_time_from_last_access") => {
                json!({"@type":"optionValueEmpty"})
            }
            ("getStorageStatistics", "") => {
                assert_eq!(r["chat_limit"], 0);
                json!({"@type":"storageStatistics","size":5000000050i64,"count":7,
                    "by_chat":[{"by_file_type":[
                        {"file_type":{"@type":"fileTypePhoto"},"size":5000000000i64,"count":2},
                        {"file_type":{"@type":"fileTypeSecret"},"size":10,"count":1}]},
                        {"by_file_type":[
                        {"file_type":{"@type":"fileTypePhoto"},"size":5,"count":1},
                        {"file_type":{"@type":"fileTypeVideoNote"},"size":14,"count":1},
                        {"file_type":{"@type":"fileTypeFuture"},"size":21,"count":2}]}]})
            }
            _ => panic!("unexpected cache request {r}"),
        };
        assert!(e.events.is_empty());
        u["@extra"] = r["@extra"].clone();
        e.update(&u);
    }
    let event = e.events.last().unwrap();
    assert_eq!(event["event"], "cache");
    assert_eq!(event["token"], 42);
    assert_eq!(event["total"], 5000000050i64);
    assert_eq!(event["size"], 262144);
    assert_eq!(event["age"], 0);
    assert_eq!(
        event["items"]["photo"],
        json!({"bytes":5000000005i64,"count":3})
    );
    assert_eq!(event["items"]["round"]["bytes"], 14);
    assert_eq!(event["items"]["other"], json!({"bytes":31,"count":3}));
    assert!(n(&event["snapshot"]) > 0);
}
