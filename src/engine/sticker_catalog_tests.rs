use super::*;

fn room() -> Engine {
    let mut engine = Engine {
        auth: "Ready".into(),
        foreground: true,
        me: 8,
        chat: 42,
        generation: 3,
        ..Default::default()
    };
    engine.chats.insert(42, json!({"id":42,"write":true}));
    engine
}

fn command(engine: &mut Engine, action: &str, kind: &str, token: i64) {
    engine.command(&json!({"cmd":"stickerCatalog","action":action,"kind":kind,
        "chat":42,"generation":3,"topic":0,"token":token}));
}

fn reply(engine: &mut Engine, mut result: V) {
    let request = engine.requests.pop().expect("expected TDLib request");
    result["@extra"] = request["@extra"].clone();
    engine.update(&result);
}

#[test]
fn sticker_catalog_installed_sets_are_typed_and_reported_to_the_room() {
    let mut engine = room();
    command(&mut engine, "installed", "emoji", 10);
    let request = engine.requests.last().expect("installed sets request");
    assert_eq!(ty(request), "getInstalledStickerSets");
    assert_eq!(ty(&request["sticker_type"]), "stickerTypeCustomEmoji");
    reply(
        &mut engine,
        json!({"@type":"stickerSets","sets":[
        {"@type":"stickerSetInfo","id":"123","title":"Cats","is_installed":true,
         "sticker_type":{"@type":"stickerTypeCustomEmoji"}}]}),
    );
    let event = engine.events.last().expect("catalog event");
    assert_eq!(event["event"], "stickerCatalog");
    assert_eq!(event["token"], 10);
    assert_eq!(event["items"][0]["id"], "123");
    assert_eq!(event["items"][0]["installed"], true);
}

#[test]
fn sticker_catalog_search_and_trending_use_the_selected_type() {
    let mut engine = room();
    engine.command(
        &json!({"cmd":"stickerCatalog","action":"search","kind":"regular",
        "chat":42,"generation":3,"topic":0,"token":11,"query":"  cats  "}),
    );
    let request = engine.requests.last().expect("search request");
    assert_eq!(ty(request), "searchStickerSets");
    assert_eq!(ty(&request["sticker_type"]), "stickerTypeRegular");
    assert_eq!(request["query"], "cats");
    reply(&mut engine, json!({"@type":"stickerSets","sets":[]}));
    assert_eq!(
        ty(engine.requests.last().unwrap()),
        "searchInstalledStickerSets"
    );
    reply(&mut engine, json!({"@type":"stickerSets","sets":[]}));
    assert_eq!(engine.events.last().unwrap()["action"], "search");

    command(&mut engine, "trending", "emoji", 12);
    let request = engine.requests.last().expect("trending request");
    assert_eq!(ty(request), "getTrendingStickerSets");
    assert_eq!(ty(&request["sticker_type"]), "stickerTypeCustomEmoji");
    assert_eq!(request["offset"], 0);
    assert_eq!(request["limit"], 30);
    reply(
        &mut engine,
        json!({"@type":"trendingStickerSets","total_count":0,"sets":[]}),
    );
    assert_eq!(engine.events.last().unwrap()["ok"], true);
}

#[test]
fn sticker_catalog_preview_requires_confirmation_before_install_or_remove() {
    let mut engine = room();
    command(&mut engine, "installed", "emoji", 20);
    reply(
        &mut engine,
        json!({"@type":"stickerSets","sets":[
        {"@type":"stickerSetInfo","id":"123","title":"Cats","is_installed":true,
         "sticker_type":{"@type":"stickerTypeCustomEmoji"}}]}),
    );
    let cmd = |action: &str, confirmed: bool| {
        json!({"cmd":"stickerCatalog","action":action,
        "kind":"emoji","chat":42,"generation":3,"topic":0,"token":21,
        "set":"123","confirmed":confirmed,"install":false})
    };
    engine.command(&cmd("preview", false));
    assert_eq!(
        ty(engine.requests.last().expect("preview request")),
        "getStickerSet"
    );
    reply(
        &mut engine,
        json!({"@type":"stickerSet","id":"123","title":"Cats","is_installed":true,
        "sticker_type":{"@type":"stickerTypeCustomEmoji"},"stickers":[
         {"@type":"sticker","width":512,"height":512,"emoji":"🐈",
          "sticker":{"id":51},"full_type":{"@type":"stickerFullTypeCustomEmoji","custom_emoji_id":"987"}}]}),
    );
    let event = engine.events.last().unwrap();
    assert_eq!(event["set"]["installed"], true);
    assert_eq!(event["items"][0]["customId"], "987");
    engine.command(&cmd("change", false));
    assert!(engine.requests.is_empty());
    engine.command(&cmd("change", true));
    let request = engine.requests.last().expect("remove request");
    assert_eq!(ty(request), "changeStickerSet");
    assert_eq!(request["is_installed"], false);
    assert_eq!(request["is_archived"], false);
    reply(&mut engine, json!({"@type":"ok"}));
    assert_eq!(engine.events.last().unwrap()["ok"], true);
}

#[test]
fn sticker_catalog_retries_after_network_loss_and_ignores_the_old_reply() {
    let mut engine = room();
    command(&mut engine, "installed", "regular", 30);
    let old = engine.requests.pop().unwrap();
    engine.update(&json!({"@type":"updateConnectionState",
        "state":{"@type":"connectionStateWaitingForNetwork"}}));
    assert!(engine
        .events
        .iter()
        .any(|e| e["event"] == "stickerCatalog" && e["token"] == 30 && e["offline"] == true));
    command(&mut engine, "installed", "regular", 31);
    assert!(engine.requests.is_empty());
    assert!(engine
        .events
        .iter()
        .any(|e| e["token"] == 31 && e["offline"] == true));
    engine.update(&json!({"@type":"updateConnectionState",
        "state":{"@type":"connectionStateReady"}}));
    command(&mut engine, "installed", "regular", 32);
    assert_eq!(
        ty(engine.requests.last().unwrap()),
        "getInstalledStickerSets"
    );
    let mut stale = json!({"@type":"stickerSets","sets":[]});
    stale["@extra"] = old["@extra"].clone();
    engine.update(&stale);
    reply(&mut engine, json!({"@type":"stickerSets","sets":[]}));
    assert_eq!(engine.events.last().unwrap()["token"], 32);
    assert!(!engine
        .events
        .iter()
        .any(|e| e["token"] == 30 && e["ok"] == true));
}

#[test]
fn sticker_catalog_reports_stale_previews_after_reconnecting() {
    let mut engine = room();
    command(&mut engine, "installed", "regular", 39);
    reply(
        &mut engine,
        json!({"@type":"stickerSets","sets":[
        {"id":"123","title":"Cats","is_installed":true,"sticker_type":{"@type":"stickerTypeRegular"}}]}),
    );
    for state in ["connectionStateWaitingForNetwork", "connectionStateReady"] {
        engine.update(&json!({"@type":"updateConnectionState","state":{"@type":state}}));
    }
    engine.events.clear();
    let mut stale = json!({"cmd":"stickerCatalog","action":"preview","kind":"regular","token":42,
        "chat":42,"generation":3,"topic":0,"set":"123","install":false,"confirmed":true});
    for action in ["preview", "change"] {
        stale["action"] = json!(action);
        engine.command(&stale);
        let event = engine
            .events
            .pop()
            .expect("replace the loading panel with a retry action");
        assert_eq!(event["action"], action);
        assert_eq!(event["token"], 42);
        assert_eq!(event["ok"], false);
    }
    assert!(!engine.requests.iter().any(|r| ty(r) == "changeStickerSet"));
}

#[test]
fn sticker_catalog_only_downloads_a_bounded_preview_for_a_known_sticker() {
    let mut engine = room();
    command(&mut engine, "installed", "regular", 40);
    reply(
        &mut engine,
        json!({"@type":"stickerSets","sets":[
        {"id":"123","title":"Cats","is_installed":true,"sticker_type":{"@type":"stickerTypeRegular"}}]}),
    );
    let cmd = |action: &str, file: i64| {
        json!({"cmd":"stickerCatalog","action":action,
        "kind":"regular","chat":42,"generation":3,"topic":0,"token":41,"set":"123","file":file})
    };
    engine.command(&cmd("preview", 0));
    reply(
        &mut engine,
        json!({"@type":"stickerSet","id":"123","is_installed":true,
        "sticker_type":{"@type":"stickerTypeRegular"},"stickers":[
         {"@type":"sticker","format":{"@type":"stickerFormatTgs"},"sticker":{"id":51},
          "thumbnail":{"format":{"@type":"thumbnailFormatWebp"},"file":{"id":61,"size":4000}}}]}),
    );
    engine.command(&cmd("asset", 999));
    assert!(engine.requests.is_empty());
    engine.command(&cmd("asset", 51));
    let request = engine.requests.last().expect("preview thumbnail request");
    assert_eq!(ty(request), "downloadFile");
    assert_eq!(request["file_id"], 61);
    assert_eq!(request["limit"], STICKER_LIMIT);
    reply(
        &mut engine,
        json!({"@type":"file","id":61,"size":4000,
        "local":{"is_downloading_completed":true,"path":"/tmp/preview.webp"}}),
    );
    assert_eq!(engine.events.last().unwrap()["path"], "/tmp/preview.webp");
}

#[test]
fn sticker_catalog_jump_delivers_an_error_only_to_its_own_latest_page() {
    for leave in [false, true] {
        let mut engine = room();
        engine.history.detached = true;
        engine.command(
            &json!({"cmd":"sticker","chat":42,"topic":0,"latest":true,"generation":3,
            "file":51,"width":512,"height":512,"emoji":"🐈"}),
        );
        let request = engine.requests.pop().unwrap();
        assert_eq!(ty(&request), "sendMessage");
        assert!(!engine.history.detached);
        assert!(engine.generation > 3);
        if leave {
            engine.open(42);
        }
        engine.events.clear();
        engine.update(&json!({"@type":"error","code":400,"message":"CHAT_WRITE_FORBIDDEN","@extra":request["@extra"]}));
        assert_eq!(engine.events.iter().any(|e| e["event"] == "error"), !leave);
    }
}

#[test]
fn sticker_catalog_selection_rechecks_generation_and_chat_permissions() {
    let send = |generation: u64| {
        json!({"cmd":"sticker","chat":42,"topic":0,
        "generation":generation,"file":51,"width":512,"height":512,"emoji":"🐈"})
    };
    let mut engine = room();
    engine.command(&send(2));
    assert!(engine.requests.is_empty());
    engine.chats.insert(
        42,
        json!({"id":42,"write":true,
        "deniedMedia":["can_send_other_messages"]}),
    );
    engine.command(&send(3));
    assert!(engine.requests.is_empty());
    // Secret chats use their existing send path and don't inherit group media restrictions.
    engine.chats.insert(
        42,
        json!({"id":42,"write":true,"secret":7,
        "deniedMedia":["can_send_other_messages"]}),
    );
    engine
        .secret
        .insert(7, ("secretChatStateClosed".into(), String::new()));
    engine.command(&send(3));
    assert!(engine.requests.is_empty());
    engine
        .secret
        .insert(7, ("secretChatStateReady".into(), String::new()));
    engine.command(&send(3));
    assert_eq!(ty(engine.requests.last().unwrap()), "sendMessage");
}

#[test]
fn sticker_catalog_search_includes_installed_and_uninstalled_sets_once() {
    let mut engine = room();
    engine.command(
        &json!({"cmd":"stickerCatalog","action":"search","kind":"regular",
        "chat":42,"generation":3,"topic":0,"token":50,"query":"cats"}),
    );
    let set = |id: &str, installed: bool| {
        json!({"id":id,"title":"Cats",
        "is_installed":installed,"sticker_type":{"@type":"stickerTypeRegular"}})
    };
    reply(
        &mut engine,
        json!({"@type":"stickerSets","sets":[set("11",false)]}),
    );
    assert_eq!(
        ty(engine.requests.last().expect("installed search request")),
        "searchInstalledStickerSets"
    );
    reply(
        &mut engine,
        json!({"@type":"stickerSets","sets":[set("12",true),set("11",true)]}),
    );
    let items = &engine.events.last().unwrap()["items"];
    assert_eq!(items.as_array().unwrap().len(), 2);
    assert_eq!(items[0]["id"], "12");
    assert_eq!(items[1]["id"], "11");
}

#[test]
fn sticker_catalog_failed_install_does_not_report_the_set_as_installed() {
    let mut engine = room();
    command(&mut engine, "trending", "regular", 60);
    reply(
        &mut engine,
        json!({"@type":"trendingStickerSets","total_count":1,"sets":[
        {"id":"123","title":"Cats","is_installed":false,"sticker_type":{"@type":"stickerTypeRegular"}}]}),
    );
    let cmd = |action: &str| {
        json!({"cmd":"stickerCatalog","action":action,"kind":"regular",
        "chat":42,"generation":3,"topic":0,"token":61,"set":"123","confirmed":true,"install":true})
    };
    engine.command(&cmd("preview"));
    reply(
        &mut engine,
        json!({"@type":"stickerSet","id":"123","is_installed":false,
        "sticker_type":{"@type":"stickerTypeRegular"},"stickers":[]}),
    );
    engine.command(&cmd("change"));
    let request = engine.requests.last().unwrap();
    assert_eq!(ty(request), "changeStickerSet");
    assert_eq!(request["is_installed"], true);
    reply(
        &mut engine,
        json!({"@type":"error","code":500,"message":"NETWORK_ERROR"}),
    );
    let event = engine.events.last().unwrap();
    assert_eq!(event["ok"], false);
    assert_eq!(event["set"]["installed"], false);
}
