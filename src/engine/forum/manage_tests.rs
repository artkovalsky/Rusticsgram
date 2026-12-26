use super::*;

fn forum_with_access(status: V) -> (Engine, V) {
    let mut e = Engine {
        auth: "Ready".into(),
        foreground: true,
        ..Default::default()
    };
    e.chats
        .insert(77, json!({"id":77,"title":"Группа","supergroup":42}));
    e.update(&json!({"@type":"updateConnectionState","state":{"@type":"connectionStateReady"}}));
    e.command(&json!({"cmd":"open","id":77}));
    let check = e.requests.last().unwrap().clone();
    e.update(&json!({"@type":"supergroup","id":42,"is_forum":true,
        "status":status,"@extra":check["@extra"]}));
    let access = e
        .requests
        .iter()
        .find(|r| ty(r) == "getChat")
        .unwrap()
        .clone();
    let page = e.requests.last().unwrap().clone();
    e.update(&json!({"@type":"forumTopics","topics":[
        {"info":{"chat_id":77,"forum_topic_id":1,"name":"Общая","is_general":true}},
        {"info":{"chat_id":77,"forum_topic_id":12,"name":"Чужая","is_outgoing":false}},
        {"info":{"chat_id":77,"forum_topic_id":13,"name":"Моя","is_outgoing":true}}
        ],"@extra":page["@extra"]}));
    e.requests.clear();
    e.events.clear();
    (e, access)
}

fn forum_as(status: V) -> Engine {
    forum_with_access(status).0
}

fn manage(e: &mut Engine, action: &str, data: V) {
    let mut command =
        json!({"cmd":"forumManage","chat":77,"generation":e.generation,"action":action});
    for (key, value) in data.as_object().unwrap() {
        command[key] = value.clone();
    }
    e.command(&command);
}

#[test]
fn forum_manage_creator_creates_a_named_topic() {
    let mut e = forum_as(json!({"@type":"chatMemberStatusCreator","is_member":true}));
    manage(&mut e, "create", json!({"title":"  Обсуждение  "}));
    assert_eq!(e.requests.len(), 1);
    let req = &e.requests[0];
    assert_eq!(ty(req), "createForumTopic");
    assert_eq!(req["chat_id"], 77);
    assert_eq!(req["name"], "Обсуждение");
    assert_eq!(req["icon"]["@type"], "forumTopicIcon");
}

#[test]
fn forum_manage_member_create_follows_current_chat_permissions() {
    let mut e = forum_as(json!({"@type":"chatMemberStatusMember"}));
    e.update(&json!({"@type":"updateChatPermissions","chat_id":77,
        "permissions":{"can_create_topics":true}}));
    manage(&mut e, "create", json!({"title":"Новая"}));
    assert_eq!(e.requests.len(), 1);
    assert_eq!(ty(&e.requests[0]), "createForumTopic");
    e.requests.clear();
    e.update(&json!({"@type":"updateChatPermissions","chat_id":77,
        "permissions":{"can_create_topics":false}}));
    manage(&mut e, "create", json!({"title":"Запрещено"}));
    assert!(e.requests.is_empty());
}

#[test]
fn forum_manage_waits_for_one_result_then_refreshes() {
    let mut e = forum_as(json!({"@type":"chatMemberStatusCreator","is_member":true}));
    manage(&mut e, "create", json!({"title":"Новая"}));
    let request = e.requests[0].clone();
    manage(&mut e, "create", json!({"title":"Новая"}));
    assert_eq!(e.requests.len(), 1);
    e.update(
        &json!({"@type":"forumTopicInfo","chat_id":77,"forum_topic_id":12,
        "name":"Новая","@extra":request["@extra"]}),
    );
    assert!(e
        .events
        .iter()
        .any(|v| v["event"] == "forumManage" && v["kind"] == "done"));
    assert_eq!(ty(e.requests.last().unwrap()), "getForumTopics");
}

#[test]
fn forum_manage_member_can_rename_only_own_topic() {
    let mut e = forum_as(json!({"@type":"chatMemberStatusMember"}));
    manage(&mut e, "edit", json!({"id":12,"title":"Чужая правка"}));
    assert!(e.requests.is_empty());
    manage(&mut e, "edit", json!({"id":13,"title":"  Новое имя  "}));
    let req = &e.requests[0];
    assert_eq!(ty(req), "editForumTopic");
    assert_eq!(req["forum_topic_id"], 13);
    assert_eq!(req["name"], "Новое имя");
    assert_eq!(req["edit_icon_custom_emoji"], false);
}

#[test]
fn forum_manage_closing_requires_permission_and_confirmation() {
    let mut member = forum_as(json!({"@type":"chatMemberStatusMember"}));
    manage(
        &mut member,
        "close",
        json!({"id":12,"value":true,"confirmed":true}),
    );
    assert!(member.requests.is_empty());
    manage(&mut member, "close", json!({"id":13,"value":true}));
    assert!(member.requests.is_empty());
    manage(
        &mut member,
        "close",
        json!({"id":13,"value":true,"confirmed":true}),
    );
    let req = &member.requests[0];
    assert_eq!(ty(req), "toggleForumTopicIsClosed");
    assert_eq!(req["forum_topic_id"], 13);
    assert_eq!(req["is_closed"], true);
}

#[test]
fn forum_manage_pinning_requires_manage_topics_right() {
    let mut member = forum_as(json!({"@type":"chatMemberStatusMember"}));
    manage(&mut member, "pin", json!({"id":13,"value":true}));
    assert!(member.requests.is_empty());
    let mut admin = forum_as(json!({"@type":"chatMemberStatusAdministrator",
        "rights":{"can_manage_topics":true}}));
    manage(&mut admin, "pin", json!({"id":12,"value":true}));
    let req = &admin.requests[0];
    assert_eq!(ty(req), "toggleForumTopicIsPinned");
    assert_eq!(req["forum_topic_id"], 12);
    assert_eq!(req["is_pinned"], true);
}

#[test]
fn forum_manage_hidden_general_survives_both_reconnect_orders_and_promotion() {
    for order in ["page_first", "role_first", "promotion"] {
        let mut e = forum_as(json!({"@type":"chatMemberStatusMember"}));
        e.update(&json!({"@type":"updateConnectionState",
            "state":{"@type":"connectionStateWaitingForNetwork"}}));
        e.update(
            &json!({"@type":"updateConnectionState","state":{"@type":"connectionStateReady"}}),
        );
        let extra = |kind| e.requests.iter().find(|r| ty(r) == kind).unwrap()["@extra"].clone();
        let page = json!({"@type":"forumTopics","topics":[],"@extra":extra("getForumTopics")});
        let role = json!({"@type":"supergroup","id":42,"is_forum":true,
            "status":{"@type":"chatMemberStatusAdministrator","rights":{"can_manage_topics":true}},
            "@extra":extra("getSupergroup")});
        e.requests.clear();
        if order == "role_first" {
            e.update(&role);
        }
        e.update(&page);
        if order == "page_first" {
            e.update(&role);
        } else if order == "promotion" {
            assert!(e.requests.is_empty());
            e.update(&json!({"@type":"updateSupergroup","supergroup":role}));
        }
        let lookups: Vec<_> = e
            .requests
            .iter()
            .filter(|r| r["@extra"][0] == "forumGeneral")
            .collect();
        assert_eq!(lookups.len(), 1, "{order}");
        let query = lookups[0].clone();
        assert_eq!(query["forum_topic_id"], 1);
        e.update(&json!({"@type":"forumTopic","info":{"forum_topic_id":1,
            "chat_id":77,"is_hidden":true},"@extra":query["@extra"]}));
        e.flush_forum();
        assert_eq!(e.events.last().unwrap()["generalHidden"], true, "{order}");
        manage(&mut e, "hide", json!({"id":1,"value":false}));
        assert_eq!(
            ty(e.requests.last().unwrap()),
            "toggleGeneralForumTopicIsHidden"
        );
    }
}

#[test]
fn forum_manage_hides_and_restores_only_the_general_topic() {
    let mut e = forum_as(json!({"@type":"chatMemberStatusAdministrator",
        "rights":{"can_manage_topics":true}}));
    manage(
        &mut e,
        "hide",
        json!({"id":12,"value":true,"confirmed":true}),
    );
    manage(&mut e, "hide", json!({"id":1,"value":true}));
    assert!(e.requests.is_empty());
    manage(
        &mut e,
        "hide",
        json!({"id":1,"value":true,"confirmed":true}),
    );
    let req = e.requests[0].clone();
    assert_eq!(ty(&req), "toggleGeneralForumTopicIsHidden");
    assert_eq!(req["is_hidden"], true);
    e.update(&json!({"@type":"updateForumTopicInfo","info":{"chat_id":77,
        "forum_topic_id":1,"is_general":true,"is_hidden":true,"is_closed":true}}));
    e.update(&json!({"@type":"ok","@extra":req["@extra"]}));
    e.requests.clear();
    manage(&mut e, "hide", json!({"id":1,"value":false}));
    assert_eq!(ty(&e.requests[0]), "toggleGeneralForumTopicIsHidden");
    assert_eq!(e.requests[0]["is_hidden"], false);
}

#[test]
fn forum_manage_delete_requires_confirmation_and_delete_right() {
    let mut moderator = forum_as(json!({"@type":"chatMemberStatusAdministrator",
        "rights":{"can_manage_topics":true,"can_delete_messages":false}}));
    manage(&mut moderator, "delete", json!({"id":12,"confirmed":true}));
    assert!(moderator.requests.is_empty());
    let mut deleter = forum_as(json!({"@type":"chatMemberStatusAdministrator",
        "rights":{"can_delete_messages":true}}));
    manage(&mut deleter, "delete", json!({"id":12}));
    assert!(deleter.requests.is_empty());
    manage(&mut deleter, "delete", json!({"id":12,"confirmed":true}));
    let req = &deleter.requests[0];
    assert_eq!(ty(req), "deleteForumTopic");
    assert_eq!(req["forum_topic_id"], 12);
}

#[test]
fn forum_manage_network_loss_discards_late_results_and_requires_fresh_rights() {
    let mut e = forum_as(json!({"@type":"chatMemberStatusCreator","is_member":true}));
    manage(&mut e, "create", json!({"title":"Новая"}));
    let request = e.requests[0].clone();
    e.update(&json!({"@type":"updateConnectionState",
        "state":{"@type":"connectionStateWaitingForNetwork"}}));
    assert!(e
        .events
        .iter()
        .any(|v| v["event"] == "forumManage" && v["kind"] == "unknown"));
    e.requests.clear();
    manage(&mut e, "create", json!({"title":"Повтор"}));
    assert!(e.requests.is_empty());
    e.update(&json!({"@type":"updateConnectionState","state":{"@type":"connectionStateReady"}}));
    e.events.clear();
    e.update(
        &json!({"@type":"forumTopicInfo","chat_id":77,"forum_topic_id":12,
        "@extra":request["@extra"]}),
    );
    assert!(!e
        .events
        .iter()
        .any(|v| v["event"] == "forumManage" && v["kind"] == "done"));
    e.requests.clear();
    manage(&mut e, "create", json!({"title":"До проверки прав"}));
    assert!(e.requests.is_empty());
}

#[test]
fn forum_manage_revoked_rights_invalidate_pending_changes() {
    let mut e = forum_as(json!({"@type":"chatMemberStatusAdministrator",
        "rights":{"can_manage_topics":true}}));
    manage(&mut e, "edit", json!({"id":12,"title":"Новое имя"}));
    let request = e.requests[0].clone();
    e.update(
        &json!({"@type":"updateSupergroup","supergroup":{"@type":"supergroup",
        "id":42,"is_forum":true,"status":{"@type":"chatMemberStatusMember"}}}),
    );
    assert!(e
        .events
        .iter()
        .any(|v| v["event"] == "forumManage" && v["kind"] == "unknown"));
    e.events.clear();
    e.requests.clear();
    e.update(&json!({"@type":"ok","@extra":request["@extra"]}));
    assert!(!e
        .events
        .iter()
        .any(|v| v["event"] == "forumManage" && v["kind"] == "done"));
    manage(&mut e, "edit", json!({"id":12,"title":"Запрещено"}));
    assert!(e.requests.is_empty());
}

#[test]
fn forum_manage_list_exposes_only_actions_available_to_this_member() {
    let mut e = forum_as(json!({"@type":"chatMemberStatusMember"}));
    let events = e.flush();
    let list = events.iter().find(|v| v["event"] == "forum").unwrap();
    assert_eq!(list["canCreate"], false);
    let topics = array(&list["items"]);
    let other = topics.iter().find(|t| t["id"] == 12).unwrap();
    let own = topics.iter().find(|t| t["id"] == 13).unwrap();
    assert_eq!(other["canEdit"], false);
    assert_eq!(own["canEdit"], true);
    assert_eq!(own["canClose"], true);
    assert_eq!(own["canPin"], false);
    assert_eq!(own["canDelete"], true);
    assert_eq!(list["busy"], false);
}

#[test]
fn forum_manage_back_reloads_permissions_after_a_stale_response() {
    let (mut e, access) = forum_with_access(json!({"@type":"chatMemberStatusMember"}));
    let generation = e.generation;
    e.command(&json!({"cmd":"forumOpen","chat":77,"generation":generation,"id":12}));
    e.update(
        &json!({"@type":"chat","id":77,"permissions":{"can_create_topics":true},
        "@extra":access["@extra"]}),
    );
    e.requests.clear();
    e.command(&json!({"cmd":"back"}));
    let access = e
        .requests
        .iter()
        .find(|r| ty(r) == "getChat")
        .expect("reload permissions")
        .clone();
    e.update(
        &json!({"@type":"chat","id":77,"permissions":{"can_create_topics":true},
        "@extra":access["@extra"]}),
    );
    e.requests.clear();
    manage(&mut e, "create", json!({"title":"Новая"}));
    assert_eq!(ty(&e.requests[0]), "createForumTopic");
}

#[test]
fn forum_manage_edits_only_a_returned_custom_icon() {
    let mut e = Engine {
        auth: "Ready".into(),
        foreground: true,
        ..Default::default()
    };
    e.chats
        .insert(77, json!({"id":77,"title":"Группа","supergroup":42}));
    e.update(&json!({"@type":"updateConnectionState","state":{"@type":"connectionStateReady"}}));
    e.command(&json!({"cmd":"open","id":77}));
    let check = e.requests.last().unwrap().clone();
    e.update(&json!({"@type":"supergroup","id":42,"is_forum":true,
        "status":{"@type":"chatMemberStatusCreator","is_member":true},"@extra":check["@extra"]}));
    let icons = e
        .requests
        .iter()
        .find(|r| ty(r) == "getForumTopicDefaultIcons")
        .expect("load supported icons")
        .clone();
    let page = e
        .requests
        .iter()
        .find(|r| ty(r) == "getForumTopics")
        .unwrap()
        .clone();
    e.update(&json!({"@type":"forumTopics","topics":[
        {"info":{"chat_id":77,"forum_topic_id":12,"name":"Тема"}}],"@extra":page["@extra"]}));
    e.update(&json!({"@type":"stickers","stickers":[
        {"emoji":"🌟","full_type":{"@type":"stickerFullTypeCustomEmoji","custom_emoji_id":"123"}}
        ],"@extra":icons["@extra"]}));
    let events = e.flush();
    let list = events.iter().find(|v| v["event"] == "forum").unwrap();
    assert_eq!(list["icons"][0]["id"], "123");
    e.requests.clear();
    manage(
        &mut e,
        "edit",
        json!({"id":12,"editIcon":true,"icon":"999"}),
    );
    assert!(e.requests.is_empty());
    manage(
        &mut e,
        "edit",
        json!({"id":12,"editIcon":true,"icon":"123"}),
    );
    let req = &e.requests[0];
    assert_eq!(ty(req), "editForumTopic");
    assert_eq!(req["name"], "");
    assert_eq!(req["edit_icon_custom_emoji"], true);
    assert_eq!(req["icon_custom_emoji_id"], "123");
}

#[test]
fn forum_manage_logout_invalidates_the_old_account_context() {
    let mut e = forum_as(json!({"@type":"chatMemberStatusCreator","is_member":true}));
    let generation = e.generation;
    manage(&mut e, "create", json!({"title":"Старая"}));
    let request = e.requests[0].clone();
    e.update(&json!({"@type":"updateAuthorizationState",
        "authorization_state":{"@type":"authorizationStateLoggingOut"}}));
    e.update(&json!({"@type":"updateAuthorizationState",
        "authorization_state":{"@type":"authorizationStateReady"}}));
    e.requests.clear();
    e.events.clear();
    e.update(
        &json!({"@type":"forumTopicInfo","chat_id":77,"forum_topic_id":12,
        "@extra":request["@extra"]}),
    );
    assert!(!e
        .events
        .iter()
        .any(|v| v["event"] == "forumManage" && v["kind"] == "done"));
    e.command(
        &json!({"cmd":"forumManage","chat":77,"generation":generation,
        "action":"create","title":"Не из нового аккаунта"}),
    );
    assert!(e.requests.is_empty());
}

#[test]
fn forum_manage_keeps_later_topics_reachable_without_retaining_the_whole_forum() {
    let mut e = forum_as(json!({"@type":"chatMemberStatusCreator","is_member":true}));
    let mut cursor = 0;
    for page in 0..12 {
        e.forum_page(page == 0);
        let request = e.requests.pop().unwrap();
        assert_eq!(ty(&request), "getForumTopics");
        assert_eq!(request["offset_forum_topic_id"], cursor);
        let topics: Vec<_> = (1..=48)
            .map(|i| json!({"info":{"chat_id":77,"forum_topic_id":cursor+i,"name":"Topic"}}))
            .collect();
        cursor += 48;
        e.update(&json!({"@type":"forumTopics","topics":topics,"next_offset_forum_topic_id":cursor,"@extra":request["@extra"]}));
        let f = e.forum.as_ref().unwrap();
        assert!(f.more, "page {page}");
        assert!(f.topics.len() <= TOPIC_LIMIT);
        assert!(f.topics.contains_key(&cursor));
    }
    e.flush_forum();
    let snapshot = e.events.last().unwrap();
    assert!(n(&snapshot["window"]) > 0);
    assert!(array(&snapshot["items"])
        .iter()
        .any(|r| r["id"] == cursor && r["canEdit"] == true));
    e.requests.clear();
    manage(&mut e, "edit", json!({"id":cursor,"title":"Новое имя"}));
    assert_eq!(ty(e.requests.last().unwrap()), "editForumTopic");
}
