use super::*;

fn visible_chat() -> Engine {
    let mut e = active();
    e.command(&json!({"cmd":"open","id":77}));
    e.history.read = 100;
    e.requests.clear();
    e
}

fn media(e: &mut Engine, id: i64, size: i64) {
    e.put_message(
        &json!({"@type":"message","id":id,"chat_id":77,"can_be_saved":true,
        "content":{"@type":"messageVideo","video":{"video":{"id":id+1000,"size":size}}}}),
        true,
    );
}

fn seen(e: &mut Engine, ids: &[i64]) {
    e.command(&json!({"cmd":"seen","chat":e.chat,"generation":e.generation,"ids":ids}));
}

fn profile(e: &mut Engine, network: &str, types: &[&str], max: i64) {
    e.command(&json!({"cmd":"autoDownload","network":network,"types":types,"maxBytes":max}));
}

const MIB: i64 = 1024 * 1024;

#[test]
fn auto_download_skips_estimated_sizes_and_files_that_need_no_transfer() {
    let mut e = visible_chat();
    profile(&mut e, "mobile", &["video"], MIB);
    for (index, file) in [
        json!({"id":11,"size":0,"expected_size":1000}),
        json!({"id":12,"size":500,"local":{"is_downloading_completed":true}}),
        json!({"id":13,"size":500,"local":{"can_be_downloaded":false}}),
        json!({"id":14,"size":500,"local":{"is_downloading_active":true}}),
    ]
    .into_iter()
    .enumerate()
    {
        e.put_message(
            &json!({"id":index+1,"chat_id":77,"can_be_saved":true,
            "content":{"@type":"messageVideo","video":{"video":file}}}),
            true,
        );
    }
    seen(&mut e, &[1, 2, 3, 4]);
    assert!(e.requests.is_empty());
    e.command(&json!({"cmd":"media","chat":77,"id":2}));
    assert_eq!(e.requests[0]["file_id"], 12);
    assert_eq!(e.requests[0]["priority"], 24);
}

#[test]
fn auto_download_account_identity_is_not_restored_after_logout() {
    let mut e = active();
    let me = json!({"@type":"user","id":123,"first_name":"Тест","@extra":["me"]});
    e.update(&me);
    assert_eq!(e.events.pop().unwrap()["id"], 123);
    state(&mut e, "LoggingOut");
    e.events.clear();
    e.update(&me);
    assert!(!e.events.iter().any(|u| u["event"] == "me"));
}

#[test]
fn auto_download_categories_reject_unknown_networks_and_oversized_limits() {
    for (content, category) in [
        (
            json!({"@type":"messagePhoto","photo":{"sizes":[{"type":"x","width":400,"height":400,"photo":{"id":17,"size":300}}]}}),
            "photo",
        ),
        (
            json!({"@type":"messageVoiceNote","voice_note":{"voice":{"id":17,"size":300}}}),
            "audio",
        ),
        (
            json!({"@type":"messageAudio","audio":{"audio":{"id":17,"size":300}}}),
            "audio",
        ),
        (
            json!({"@type":"messageVideoNote","video_note":{"video":{"id":17,"size":300}}}),
            "video",
        ),
        (
            json!({"@type":"messageAnimation","animation":{"mime_type":"image/gif","animation":{"id":17,"size":300}}}),
            "video",
        ),
        (
            json!({"@type":"messageDocument","document":{"document":{"id":17,"size":300}}}),
            "document",
        ),
    ] {
        let mut e = visible_chat();
        e.put_message(
            &json!({"id":1,"chat_id":77,"can_be_saved":true,"content":content}),
            true,
        );
        seen(&mut e, &[1]);
        profile(&mut e, "vpn", &[category], MIB);
        profile(&mut e, "wifi", &[category], 11 * MIB);
        profile(&mut e, "mobile", &["other"], MIB);
        assert!(e.requests.is_empty());
        profile(&mut e, "wifi", &[category], 5 * MIB);
        assert_eq!(e.requests.len(), 1, "{content}");
        assert_eq!(e.requests[0]["file_id"], 17);
        assert_eq!(e.requests[0]["limit"], 5 * MIB);
    }
}

#[test]
fn auto_download_stops_on_policy_change_and_never_cancels_a_manual_open() {
    let mut e = visible_chat();
    media(&mut e, 2, MIB);
    profile(&mut e, "wifi", &["video"], MIB);
    seen(&mut e, &[2]);
    let old = e.requests.pop().unwrap();
    profile(&mut e, "mobile", &["photo"], MIB);
    assert_eq!(ty(&e.requests.pop().unwrap()), "cancelDownloadFile");
    profile(&mut e, "mobile", &["video"], MIB);
    let current = e.requests.pop().unwrap();
    assert_ne!(old["@extra"], current["@extra"]);
    e.update(&json!({"@type":"error","@extra":old["@extra"]}));
    e.command(&json!({"cmd":"media","chat":77,"id":2}));
    assert_eq!(e.requests.len(), 1);
    let manual = e.requests.pop().unwrap();
    assert_eq!(manual["file_id"], 1002);
    assert_eq!(manual["priority"], 24);
    profile(&mut e, "off", &[], 0);
    assert!(e.requests.is_empty());
    e.update(&json!({"@type":"file","@extra":current["@extra"],"id":1002}));
    assert_eq!(e.download, 1002);
    assert_eq!(e.events.len(), 1);
    assert_eq!(e.events[0]["event"], "loading");
}

#[test]
fn auto_download_obeys_permissions_spoilers_timers_and_visibility() {
    let mut e = visible_chat();
    profile(&mut e, "wifi", &["video"], 5 * MIB);
    for (i, key) in [
        "has_spoiler",
        "is_secret",
        "auto_delete_in",
        "self_destruct_type",
        "ephemeral_content",
        "is_outgoing",
        "sending_state",
        "can_be_saved",
    ]
    .iter()
    .enumerate()
    {
        let id = i + 1;
        let mut m = json!({"id":id,"chat_id":77,"can_be_saved":true,
            "content":{"@type":"messageVideo","video":{"video":{"id":id+1000,"size":1000}}}});
        match *key {
            "has_spoiler" | "is_secret" => m["content"][*key] = json!(true),
            "auto_delete_in" => m[*key] = json!(0.5),
            "can_be_saved" => m[*key] = json!(false),
            _ => m[*key] = json!(true),
        }
        e.put_message(&m, true);
    }
    media(&mut e, 9, MIB);
    seen(&mut e, &[1, 2, 3, 4, 5, 6, 7, 8]);
    e.command(&json!({"cmd":"seen","chat":77,"generation":e.generation+1,"ids":[9]}));
    e.command(&json!({"cmd":"seen","chat":77,"generation":e.generation,"topic":123,"ids":[9]}));
    for key in ["protected", "secret", "timer"] {
        e.chats.get_mut(&77).unwrap()[key] = if key == "protected" {
            json!(true)
        } else {
            json!(1)
        };
        seen(&mut e, &[9]);
        e.chats.get_mut(&77).unwrap()[key] = V::Null;
    }
    assert!(e.requests.is_empty());
    seen(&mut e, &[9]);
    assert_eq!(ty(&e.requests.pop().unwrap()), "downloadFile");
    e.update(
        &json!({"@type":"updateChatHasProtectedContent","chat_id":77,"has_protected_content":true}),
    );
    assert_eq!(ty(&e.requests.pop().unwrap()), "cancelDownloadFile");
}

#[test]
fn auto_download_revokes_pending_files_after_edit_delete_pause_and_navigation() {
    for kind in ["edit", "delete", "pause", "leave", "logout", "scroll"] {
        let mut e = visible_chat();
        profile(&mut e, "mobile", &["video"], 10 * MIB);
        media(&mut e, 1, MIB);
        seen(&mut e, &[1]);
        let old = e.requests.pop().unwrap();
        match kind {
            "edit"=>e.update(&json!({"@type":"updateMessageContent","chat_id":77,"message_id":1,
                "new_content":{"@type":"messageVideo","has_spoiler":true,"video":{"video":{"id":1001,"size":100}}}})),
            "delete"=>e.update(&json!({"@type":"updateDeleteMessages","chat_id":77,"message_ids":[1]})),
            "pause"=>e.command(&json!({"cmd":"foreground","active":false})),
            "leave"=>e.command(&json!({"cmd":"open","id":55})),
            "logout"=>state(&mut e,"LoggingOut"),
            _=>seen(&mut e,&[]),
        }
        assert!(
            e.requests
                .iter()
                .any(|r| ty(r) == "cancelDownloadFile" && r["file_id"] == 1001),
            "{kind}"
        );
        e.requests.clear();
        e.events.clear();
        e.update(&json!({"@type":"error","message":"discard","@extra":old["@extra"]}));
        assert!(e.events.is_empty());
        assert!(e.requests.is_empty());
    }
}

#[test]
fn auto_download_prefetches_visible_files_with_bounded_size_and_concurrency() {
    let mut e = visible_chat();
    for id in 1..=5 {
        media(&mut e, id, MIB);
    }
    media(&mut e, 6, MIB + 1);
    media(&mut e, 7, 0);
    seen(&mut e, &[6, 7, 3, 3, 1, 2, 4]);
    assert!(e.requests.is_empty());
    profile(&mut e, "mobile", &["photo"], MIB);
    assert!(e.requests.is_empty());
    profile(&mut e, "wifi", &["video"], MIB);
    seen(&mut e, &[6, 7, 3, 3, 1, 2, 4]);
    assert_eq!(e.requests.len(), 2);
    for (r, id) in e.requests.iter().zip([1003, 1001]) {
        assert_eq!(ty(r), "downloadFile");
        assert_eq!(r["file_id"], id);
        assert_eq!(r["priority"], 1);
        assert_eq!(r["limit"], MIB);
        assert_eq!(r["synchronous"], true);
    }
    let first = std::mem::take(&mut e.requests);
    e.update(&json!({"@type":"file","@extra":first[0]["@extra"],"id":1003}));
    e.update(&json!({"@type":"error","message":"private","@extra":first[1]["@extra"]}));
    assert!(e.events.is_empty());
    assert_eq!(e.requests.len(), 2);
    assert_eq!(e.requests[0]["file_id"], 1002);
    assert_eq!(e.requests[1]["file_id"], 1004);
    e.requests.clear();
    seen(&mut e, &[6, 7, 3, 1, 2, 4]);
    assert!(e.requests.is_empty());
}
