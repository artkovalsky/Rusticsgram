use super::*;

fn signed_in() -> Engine {
    Engine {
        auth: "Ready".into(),
        foreground: true,
        me: 8,
        ..Default::default()
    }
}

pub(super) fn reply(e: &mut Engine, mut result: V) {
    let request = e.requests.pop().expect("expected TDLib request");
    result["@extra"] = request["@extra"].clone();
    e.update(&result);
}

#[test]
fn creates_a_private_group_or_channel_once_and_returns_the_new_chat() {
    for channel in [false, true] {
        let mut e = signed_in();
        let create = json!({"cmd":"community","action":"create","chat":0,"session":11,
            "title":"  Клуб  ","description":"Встречи","channel":channel});
        e.command(&create);
        e.command(&create);
        assert_eq!(e.requests.len(), 1);
        let req = &e.requests[0];
        assert_eq!(ty(req), "createNewSupergroupChat");
        assert_eq!(req["title"], "Клуб");
        assert_eq!(req["description"], "Встречи");
        assert_eq!(req["is_channel"], channel);
        assert_eq!(req["is_forum"], false);
        assert_eq!(req["for_import"], false);
        assert_eq!(req["message_auto_delete_time"], 0);
        assert_eq!(req["location"], V::Null);
        reply(
            &mut e,
            json!({"@type":"chat","id":-1000000000007_i64,"title":"Клуб",
            "type":{"@type":"chatTypeSupergroup","supergroup_id":7,"is_channel":channel}}),
        );
        let result = e.events.last().unwrap();
        assert_eq!(result["event"], "community");
        assert_eq!(result["kind"], "created");
        assert_eq!(result["session"], 11);
        assert_eq!(result["id"], -1000000000007_i64);
        assert_eq!(e.chat, 0);
        e.command(&json!({"cmd":"open","id":-1000000000007_i64}));
        assert_eq!(e.chat, -1000000000007_i64);
    }
}

#[test]
fn create_validates_input_does_not_repeat_and_ignores_dismissed_results() {
    let mut e = signed_in();
    let mut command =
        json!({"cmd":"community","action":"create","chat":0,"session":1,"channel":false});
    for title in [" ".to_owned(), "x".repeat(129), "две\nстроки".into()] {
        command["title"] = json!(title);
        e.command(&command);
        assert!(e.requests.is_empty());
        assert_eq!(e.events.pop().unwrap()["kind"], "error");
    }
    command["title"] = json!("Новая");
    command["description"] = json!("x".repeat(256));
    e.command(&command);
    assert!(e.requests.is_empty());
    command["description"] = json!("");
    e.command(&command);
    e.command(&json!({"cmd":"community","action":"close","chat":0,"session":1}));
    e.events.clear();
    reply(
        &mut e,
        json!({"@type":"error","message":"private debug text"}),
    );
    assert!(e.events.is_empty());
    command["session"] = json!(2);
    e.command(&command);
    reply(
        &mut e,
        json!({"@type":"chat","id":-111,"title":"Новая",
        "type":{"@type":"chatTypeSupergroup","supergroup_id":111,"is_channel":false}}),
    );
    e.command(&command);
    assert!(e.requests.is_empty());
}

pub(super) const CHAT: i64 = -1000000000041;

pub(super) fn group(channel: bool) -> Engine {
    let mut e = signed_in();
    e.update(
        &json!({"@type":"updateNewChat","chat":{"id":CHAT,"title":"Клуб",
        "type":{"@type":"chatTypeSupergroup","supergroup_id":41,"is_channel":channel}}}),
    );
    e.command(&json!({"cmd":"open","id":CHAT}));
    e.events.clear();
    e.requests.clear();
    e
}

pub(super) fn panel(action: &str) -> V {
    json!({"cmd":"community","chat":CHAT,"session":4,"action":action})
}

pub(super) fn owner() -> V {
    json!({"@type":"chatMemberStatusCreator","is_member":true})
}

pub(super) fn access(e: &mut Engine, status: V) {
    let channel = e.chats[&CHAT]["channel"] == true;
    assert_eq!(ty(e.requests.last().unwrap()), "getSupergroup");
    assert_eq!(e.requests.last().unwrap()["supergroup_id"], 41);
    reply(
        e,
        json!({"@type":"supergroup","status":status,"id":41,"is_channel":channel}),
    );
}

#[test]
fn management_requires_a_live_admin_role_and_is_scoped_to_the_current_group() {
    let mut e = group(true);
    e.command(&panel("open"));
    access(&mut e, json!({"@type":"chatMemberStatusMember"}));
    assert_eq!(e.events.pop().unwrap()["kind"], "denied");
    e.command(&panel("members"));
    assert!(e.requests.is_empty());
    let mut open = panel("open");
    open["session"] = json!(5);
    e.command(&open);
    access(
        &mut e,
        json!({"@type":"chatMemberStatusAdministrator",
        "rights":{"@type":"chatAdministratorRights","can_invite_users":true,"can_delete_messages":true}}),
    );
    let event = e.events.pop().unwrap();
    assert_eq!(event["kind"], "home");
    assert_eq!(event["chat"], CHAT);
    assert_eq!(event["session"], 5);
    assert_eq!(event["channel"], true);
    assert_eq!(event["invite"], true);
    assert_eq!(event["restrict"], false);
    assert_eq!(event["promote"], false);
    e.command(&panel("close"));
    e.command(&open);
    e.command(&json!({"cmd":"back"}));
    e.events.clear();
    e.update(&json!({"@type":"supergroup","status":owner(),"id":41,
        "is_channel":true,"@extra":e.requests[0]["@extra"]}));
    assert!(e.events.is_empty());
}

#[test]
fn member_search_exposes_only_actions_supported_by_the_actor_and_target() {
    let mut e = group(false);
    e.command(&panel("open"));
    access(
        &mut e,
        json!({"@type":"chatMemberStatusAdministrator","rights":{
        "@type":"chatAdministratorRights","can_promote_members":true,"can_delete_messages":true,
        "can_pin_messages":true,"can_post_messages":true,"can_manage_topics":true}}),
    );
    e.update(
        &json!({"@type":"updateUser","user":{"id":17,"first_name":"Анна","last_name":"Петрова"}}),
    );
    let mut query = panel("members");
    query["query"] = json!("  Анна ");
    e.command(&query);
    let req = e.requests.last().expect("search request");
    assert_eq!(ty(req), "searchChatMembers");
    assert_eq!(req["chat_id"], CHAT);
    assert_eq!(req["query"], "Анна");
    assert_eq!(ty(&req["filter"]), "chatMembersFilterMembers");
    let row = |id: i64, status: V| {
        json!({"member_id":{"@type":"messageSenderUser","user_id":id},
        "@type":"chatMember","status":status})
    };
    reply(
        &mut e,
        json!({"@type":"chatMembers","total_count":5,"members":[
        row(17,json!({"@type":"chatMemberStatusMember"})),
        row(8,json!({"@type":"chatMemberStatusMember"})),row(22,owner()),
        row(23,json!({"@type":"chatMemberStatusAdministrator","can_be_edited":false,
          "rights":{"can_delete_messages":true}})),
        {"@type":"chatMember","member_id":{"@type":"messageSenderChat","chat_id":45},
         "status":{"@type":"chatMemberStatusBanned"}}]}),
    );
    let event = e.events.pop().unwrap();
    assert_eq!(event["kind"], "members");
    let members = array(&event["items"]);
    assert_eq!(members.len(), 4);
    assert_eq!(members[0]["name"], "Анна Петрова");
    assert_eq!(members[0]["id"], 17);
    assert_eq!(members[0]["promote"], true);
    assert_eq!(members[0]["restrict"], false);
    for member in &members[1..] {
        assert_eq!(member["promote"], false);
        assert_eq!(member["restrict"], false);
    }
    let grantable = array(&event["grantable"]);
    assert!(grantable.contains(&json!("can_pin_messages")));
    for right in [
        "can_post_messages",
        "can_manage_topics",
        "can_invite_users",
        "can_restrict_members",
    ] {
        assert!(!grantable.contains(&json!(right)));
    }
}

fn member_record(id: i64, status: V) -> V {
    json!({"@type":"chatMember","member_id":{"@type":"messageSenderUser","user_id":id},"status":status})
}

fn member_page(e: &mut Engine, actor: V, status: V) {
    e.command(&panel("open"));
    access(e, actor);
    e.command(&panel("members"));
    reply(
        e,
        json!({"@type":"chatMembers","total_count":1,"members":[member_record(17,status)]}),
    );
    e.events.clear();
}

fn modify(action: &str) -> V {
    let mut c = panel(action);
    c["id"] = json!(17);
    c
}

#[test]
fn promotion_rechecks_both_members_and_only_grants_explicit_compatible_rights() {
    let mut e = group(true);
    let status = json!({"@type":"chatMemberStatusMember"});
    member_page(&mut e, owner(), status.clone());
    let mut command = modify("promote");
    command["rights"] = json!(["can_post_messages", "can_delete_messages"]);
    e.command(&command);
    e.command(&command);
    assert_eq!(e.requests.len(), 1);
    access(&mut e, owner());
    let req = e.requests.last().unwrap();
    assert_eq!(ty(req), "getChatMember");
    assert_eq!(req["chat_id"], CHAT);
    assert_eq!(
        req["member_id"],
        json!({"@type":"messageSenderUser","user_id":17})
    );
    reply(&mut e, member_record(17, status));
    let req = e.requests.last().unwrap();
    assert_eq!(ty(req), "setChatMemberStatus");
    assert_eq!(req["chat_id"], CHAT);
    assert_eq!(req["member_id"]["user_id"], 17);
    assert_eq!(ty(&req["status"]), "chatMemberStatusAdministrator");
    let rights = &req["status"]["rights"];
    assert_eq!(ty(rights), "chatAdministratorRights");
    for key in [
        "can_post_messages",
        "can_delete_messages",
        "can_manage_chat",
    ] {
        assert_eq!(rights[key], true);
    }
    for key in [
        "can_pin_messages",
        "can_manage_topics",
        "can_promote_members",
        "is_anonymous",
    ] {
        assert_ne!(rights[key], true);
    }
    reply(&mut e, json!({"@type":"ok"}));
    assert_eq!(e.events.pop().unwrap()["kind"], "done");
    e.command(&command);
    assert!(e.requests.is_empty());
}

#[test]
fn admin_edit_preserves_unavailable_privileges_and_rejects_stale_or_forged_grants() {
    let mut e = group(false);
    let status = json!({"@type":"chatMemberStatusAdministrator","can_be_edited":true,
        "rights":{"@type":"chatAdministratorRights","can_manage_chat":true,
            "can_change_info":true,"can_delete_messages":true}});
    let actor = json!({"@type":"chatMemberStatusAdministrator","rights":{"@type":"chatAdministratorRights",
        "can_manage_chat":true,"can_promote_members":true,"can_change_info":true,"can_pin_messages":true}});
    member_page(&mut e, actor.clone(), status.clone());
    let mut command = modify("promote");
    for key in [
        "can_restrict_members",
        "can_post_messages",
        "is_anonymous",
        "fake",
    ] {
        command["rights"] = json!([key]);
        e.command(&command);
        assert!(e.requests.is_empty());
    }
    command["rights"] = json!(["can_pin_messages"]);
    for user in [8, 0, 999] {
        command["id"] = json!(user);
        e.command(&command);
        assert!(e.requests.is_empty());
    }
    command["id"] = json!(17);
    e.command(&command);
    access(&mut e, actor.clone());
    reply(&mut e, member_record(17, owner()));
    assert!(e.requests.is_empty());
    assert_eq!(e.events.pop().unwrap()["kind"], "error");
    e.command(&command);
    access(&mut e, actor);
    reply(&mut e, member_record(17, status));
    let rights = &e.requests.pop().unwrap()["status"]["rights"];
    assert_eq!(rights["can_delete_messages"], true);
    assert_eq!(rights["can_change_info"], false);
    assert_eq!(rights["can_pin_messages"], true);
}

#[test]
fn member_actions_require_an_editable_target_and_fresh_permission() {
    let member = json!({"@type":"chatMemberStatusMember"});
    let admin = json!({"@type":"chatMemberStatusAdministrator","can_be_edited":true,"rights":{}});
    let banned = json!({"@type":"chatMemberStatusBanned","banned_until_date":0});
    for (action, old, result) in [
        ("remove", member.clone(), "chatMemberStatusLeft"),
        ("ban", member.clone(), "chatMemberStatusBanned"),
        ("unban", banned, "chatMemberStatusLeft"),
        ("demote", admin.clone(), "chatMemberStatusMember"),
    ] {
        let mut e = group(false);
        member_page(&mut e, owner(), old.clone());
        e.command(&modify(action));
        access(&mut e, owner());
        reply(&mut e, member_record(17, old));
        let req = e.requests.pop().unwrap();
        assert_eq!(ty(&req), "setChatMemberStatus");
        assert_eq!(ty(&req["status"]), result);
        assert_eq!(req["member_id"]["user_id"], 17);
        if action == "ban" {
            assert_eq!(req["status"]["banned_until_date"], 0)
        }
    }
    let mut e = group(false);
    member_page(&mut e, owner(), admin);
    e.command(&modify("ban"));
    assert!(e.requests.is_empty());
    e.command(&modify("demote"));
    access(
        &mut e,
        json!({"@type":"chatMemberStatusAdministrator","rights":{"can_invite_users":true}}),
    );
    assert!(e.requests.is_empty());
    assert_eq!(e.events.pop().unwrap()["kind"], "error");
    member_page(&mut e, owner(), member);
    e.command(&modify("remove"));
    access(&mut e, owner());
    e.command(&json!({"cmd":"community","action":"close","chat":CHAT,"session":4}));
    reply(
        &mut e,
        member_record(17, json!({"@type":"chatMemberStatusMember"})),
    );
    assert!(e.requests.is_empty());
    assert!(e.events.is_empty());
}

#[test]
fn adds_only_a_selected_contact_and_reports_telegram_privacy_refusals() {
    let mut e = group(true);
    e.command(&panel("open"));
    access(&mut e, owner());
    let mut query = panel("contacts");
    query["query"] = json!(" Мира ");
    e.command(&query);
    let req = e.requests.last().expect("search contacts");
    assert_eq!(ty(req), "searchContacts");
    assert_eq!(req["query"], "Мира");
    assert!(n(&req["limit"]) <= 50);
    e.update(&json!({"@type":"updateUser","user":{"id":17,"first_name":"Мира"}}));
    reply(
        &mut e,
        json!({"@type":"users","user_ids":[8,17],"total_count":2}),
    );
    let event = e.events.pop().unwrap();
    assert_eq!(event["kind"], "contacts");
    assert_eq!(event["items"], json!([{"id":17,"name":"Мира"}]));
    let mut add = modify("add");
    add["id"] = json!(99);
    e.command(&add);
    assert!(e.requests.is_empty());
    add["id"] = json!(17);
    e.command(&add);
    access(&mut e, owner());
    let req = e.requests.last().unwrap();
    assert_eq!(ty(req), "addChatMember");
    assert_eq!(req["chat_id"], CHAT);
    assert_eq!(req["user_id"], 17);
    assert_eq!(req["forward_limit"], 0);
    reply(
        &mut e,
        json!({"@type":"failedToAddMembers","failed_to_add_members":[
        {"@type":"failedToAddMember","user_id":17,"premium_required_to_send_messages":true}]}),
    );
    let event = e.events.pop().unwrap();
    assert_eq!(event["kind"], "error");
    assert!(s(&event["text"]).contains("ссылк"));
    e.command(&add);
    access(&mut e, owner());
    reply(
        &mut e,
        json!({"@type":"failedToAddMembers","failed_to_add_members":[]}),
    );
    assert_eq!(e.events.pop().unwrap()["kind"], "done");
}

#[test]
fn public_username_search_accepts_only_an_actual_other_user() {
    let mut e = group(false);
    e.command(&panel("open"));
    access(&mut e, owner());
    let mut query = panel("contacts");
    query["query"] = json!("@book_club");
    e.command(&query);
    assert_eq!(ty(e.requests.last().unwrap()), "searchPublicChat");
    assert_eq!(e.requests.last().unwrap()["username"], "book_club");
    reply(
        &mut e,
        json!({"@type":"chat","id":-111,"title":"Группа",
        "type":{"@type":"chatTypeSupergroup","supergroup_id":111}}),
    );
    assert_eq!(e.events.pop().unwrap()["items"], json!([]));
    query["query"] = json!("@bad	name");
    e.command(&query);
    assert!(e.requests.is_empty());
    query["query"] = json!("@daisy");
    e.command(&query);
    reply(
        &mut e,
        json!({"@type":"chat","id":17,"title":"Даша",
        "type":{"@type":"chatTypePrivate","user_id":17}}),
    );
    assert_eq!(
        e.events.pop().unwrap()["items"],
        json!([{"id":17,"name":"Даша"}])
    );
    e.command(&panel("members"));
    reply(&mut e, json!({"@type":"chatMembers","members":[]}));
    e.command(&modify("add"));
    assert!(e.requests.is_empty());
}

#[test]
fn revoked_role_between_permission_and_target_checks_stops_the_write() {
    let mut e = group(false);
    let status = json!({"@type":"chatMemberStatusMember"});
    member_page(&mut e, owner(), status.clone());
    e.command(&modify("ban"));
    access(&mut e, owner());
    for id in [42, 41] {
        e.update(
            &json!({"@type":"updateSupergroup","supergroup":{"@type":"supergroup","id":id,
            "is_channel":false,"status":{"@type":"chatMemberStatusMember"}}}),
        );
        if id == 42 {
            assert!(e.events.is_empty())
        }
    }
    reply(&mut e, member_record(17, status));
    assert!(e.requests.is_empty());
    assert_eq!(e.events.pop().unwrap()["kind"], "rightsChanged");
    e.command(&modify("ban"));
    assert!(e.requests.is_empty());
}

#[test]
fn basic_groups_use_their_own_identifier_and_only_creator_grants_a_fixed_admin_role() {
    let mut e = signed_in();
    e.update(
        &json!({"@type":"updateNewChat","chat":{"id":CHAT,"title":"Группа",
        "type":{"@type":"chatTypeBasicGroup","basic_group_id":52}}}),
    );
    e.command(&json!({"cmd":"open","id":CHAT}));
    e.requests.clear();
    let group_info = json!({"@type":"basicGroup","id":52,"is_active":true,"status":owner()});
    e.command(&json!({"cmd":"profile","chat":CHAT,"token":19}));
    reply(
        &mut e,
        json!({"@type":"chat","id":CHAT,"type":{"@type":"chatTypeBasicGroup","basic_group_id":52}}),
    );
    let req = e
        .requests
        .iter()
        .find(|r| ty(r) == "getBasicGroup")
        .unwrap();
    let mut info = group_info.clone();
    info["@extra"] = req["@extra"].clone();
    e.update(&info);
    assert_eq!(e.events.pop().unwrap()["manage"], true);
    e.requests.clear();
    e.command(&panel("open"));
    assert_eq!(e.requests[0]["basic_group_id"], 52);
    reply(&mut e, group_info.clone());
    assert_eq!(e.events.pop().unwrap()["basic"], true);
    e.command(&panel("members"));
    let status = json!({"@type":"chatMemberStatusMember"});
    reply(
        &mut e,
        json!({"@type":"chatMembers","total_count":1,"members":[member_record(17,status.clone())]}),
    );
    let mut command = modify("promote");
    command["rights"] = json!(["can_delete_messages"]);
    e.command(&command);
    assert!(
        e.requests.is_empty(),
        "a partial selection must not silently grant the full role"
    );
    command["rights"] =
        e.events.iter().find(|r| r["kind"] == "members").unwrap()["grantable"].clone();
    e.command(&command);
    reply(&mut e, group_info);
    reply(&mut e, member_record(17, status));
    let req = e.requests.last().unwrap();
    assert_eq!(ty(req), "setChatMemberStatus");
    let rights = &req["status"]["rights"];
    assert_eq!(rights["can_delete_messages"], true);
    assert_ne!(rights["can_post_messages"], true);
    assert_ne!(rights["can_promote_members"], true);
}

#[test]
fn further_member_pages_keep_the_query_and_drop_old_targets() {
    let mut e = group(true);
    e.command(&panel("open"));
    access(&mut e, owner());
    let mut cmd = panel("members");
    cmd["query"] = json!("Мира");
    e.command(&cmd);
    let status = json!({"@type":"chatMemberStatusMember"});
    let entries: Vec<_> = (17..67)
        .map(|id| member_record(id, status.clone()))
        .collect();
    reply(
        &mut e,
        json!({"@type":"chatMembers","total_count":51,"members":entries}),
    );
    let event = e.events.pop().unwrap();
    assert_eq!(event["more"], true);
    assert_eq!(event["offset"], 0);
    cmd["offset"] = json!(50);
    e.command(&cmd);
    assert_eq!(ty(e.requests.last().unwrap()), "getSupergroupFullInfo");
    reply(
        &mut e,
        json!({"@type":"supergroupFullInfo","can_get_members":false}),
    );
    assert!(e.requests.is_empty());
    assert_eq!(e.events.pop().unwrap()["kind"], "error");
    e.command(&cmd);
    reply(
        &mut e,
        json!({"@type":"supergroupFullInfo","can_get_members":true}),
    );
    let req = e.requests.last().unwrap();
    assert_eq!(ty(req), "getSupergroupMembers");
    assert_eq!(req["offset"], 50);
    assert_eq!(req["limit"], 50);
    assert_eq!(req["supergroup_id"], 41);
    assert_eq!(ty(&req["filter"]), "supergroupMembersFilterSearch");
    assert_eq!(req["filter"]["query"], "Мира");
    reply(
        &mut e,
        json!({"@type":"chatMembers","total_count":51,"members":[member_record(67,status)]}),
    );
    let result = e.events.pop().unwrap();
    assert_eq!(result["offset"], 50);
    assert_eq!(result["more"], false);
    assert_eq!(result["items"][0]["id"], 67);
    e.command(&modify("ban"));
    assert!(e.requests.is_empty());
}
