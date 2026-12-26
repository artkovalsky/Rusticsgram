use super::*;
use crate::engine::community_tests::{access, group, owner, panel, reply, CHAT};

fn link(url: &str, primary: bool) -> V {
    json!({"@type":"chatInviteLink","invite_link":url,"name":"Клуб",
        "creator_user_id":8,"date":100,"expiration_date":0,"member_limit":0,
        "member_count":2,"subscription_pricing":null,"creates_join_request":false,
        "is_primary":primary,"is_revoked":false})
}

fn open_links(e: &mut Engine, links: Vec<V>) -> V {
    e.command(&panel("open"));
    access(e, owner());
    e.command(&panel("links"));
    reply(
        e,
        json!({"@type":"chatInviteLinks","total_count":links.len(),"invite_links":links}),
    );
    e.events.last().unwrap().clone()
}

fn target(action: &str, id: &V) -> V {
    let mut command = panel(action);
    command["id"] = id.clone();
    command
}

#[test]
fn lists_own_links_including_primary_without_exposing_secrets() {
    let mut e = group(true);
    e.command(&panel("open"));
    access(&mut e, owner());
    e.events.clear();
    e.command(&panel("links"));
    let request = e.requests.last().expect("own links request");
    assert_eq!(ty(request), "getChatInviteLinks");
    assert_eq!(request["chat_id"], CHAT);
    assert_eq!(request["creator_user_id"], 8);
    assert_eq!(request["is_revoked"], false);
    assert_eq!(request["offset_date"], 0);
    assert_eq!(request["offset_invite_link"], "");
    reply(
        &mut e,
        json!({"@type":"chatInviteLinks","total_count":2,"invite_links":[
        link("https://t.me/+primary",true),link("https://t.me/+ordinary",false)]}),
    );
    let event = e.events.last().expect("links event");
    assert_eq!(event["kind"], "links");
    assert_eq!(array(&event["items"]).len(), 2);
    assert_eq!(event["items"][0]["primary"], true);
    assert_eq!(event["items"][0]["date"], 100);
    assert_eq!(event["items"][0]["editable"], false);
    assert_eq!(event["items"][1]["editable"], true);
    assert!(!event.to_string().contains("https://t.me/"));
}

#[test]
fn loads_the_next_page_using_the_last_verified_link_as_cursor() {
    let mut e = group(false);
    e.command(&panel("open"));
    access(&mut e, owner());
    e.command(&panel("links"));
    let links: Vec<_> = (0..30)
        .map(|i| link(&format!("https://t.me/+item{i}"), i == 0))
        .collect();
    reply(
        &mut e,
        json!({"@type":"chatInviteLinks","total_count":31,"invite_links":links}),
    );
    let event = e.events.last().unwrap();
    assert_eq!(event["more"], true);
    let last = event["items"][29]["id"].clone();
    let mut next = panel("inviteNext");
    next["id"] = last;
    e.command(&next);
    access(&mut e, owner());
    let request = e.requests.last().expect("next page request");
    assert_eq!(ty(request), "getChatInviteLinks");
    assert_eq!(request["offset_date"], 100);
    assert_eq!(request["offset_invite_link"], "https://t.me/+item29");
    assert!(!request["@extra"].to_string().contains("item29"));
    reply(
        &mut e,
        json!({"@type":"chatInviteLinks","total_count":31,
        "invite_links":[link("https://t.me/+last",false)]}),
    );
    let event = e.events.last().unwrap();
    assert_eq!(array(&event["items"]).len(), 31);
    assert_eq!(event["more"], false);
}

#[test]
fn copies_only_the_current_verified_target_after_a_fresh_lookup() {
    let mut e = group(false);
    let original = link("https://t.me/+ordinary", false);
    let page = open_links(&mut e, vec![original.clone()]);
    let id = &page["items"][0]["id"];
    e.command(&target("inviteCopy", id));
    access(&mut e, owner());
    let request = e.requests.last().expect("verify copy target");
    assert_eq!(ty(request), "getChatInviteLink");
    assert_eq!(request["invite_link"], "https://t.me/+ordinary");
    assert!(!request["@extra"].to_string().contains("ordinary"));
    reply(&mut e, original);
    assert_eq!(e.events.last().unwrap()["kind"], "inviteCopy");
    assert_eq!(e.events.last().unwrap()["url"], "https://t.me/+ordinary");
    e.command(&panel("links"));
    reply(
        &mut e,
        json!({"@type":"chatInviteLinks","total_count":0,"invite_links":[]}),
    );
    e.command(&target("inviteCopy", id));
    access(&mut e, owner());
    assert!(e.requests.is_empty());
    assert_eq!(e.events.last().unwrap()["kind"], "error");
    assert!(!e.events.last().unwrap().to_string().contains("ordinary"));
}

#[test]
fn creates_a_limited_link_and_rejects_conflicting_approval_and_limit() {
    let mut e = group(true);
    let page = open_links(&mut e, vec![]);
    let mut create = panel("inviteCreate");
    create["page"] = page["page"].clone();
    create["name"] = json!("  Клуб  ");
    create["seconds"] = json!(86400);
    create["limit"] = json!(50);
    create["approval"] = json!(true);
    e.command(&create);
    access(&mut e, owner());
    assert!(e.requests.is_empty());
    assert_eq!(e.events.last().unwrap()["kind"], "error");
    create["approval"] = json!(false);
    e.command(&create);
    access(&mut e, owner());
    let req = e.requests.last().expect("create link");
    assert_eq!(ty(req), "createChatInviteLink");
    assert_eq!(req["chat_id"], CHAT);
    assert_eq!(req["name"], "Клуб");
    assert_eq!(req["member_limit"], 50);
    assert_eq!(req["creates_join_request"], false);
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_secs() as i64;
    assert!((now + 86395..=now + 86405).contains(&n(&req["expiration_date"])));
    reply(&mut e, link("https://t.me/+new", false));
    assert_eq!(e.events.last().unwrap()["kind"], "inviteCreated");
    assert!(!e
        .events
        .last()
        .unwrap()
        .to_string()
        .contains("https://t.me/"));
}

#[test]
fn edits_an_ordinary_link_only_after_rechecking_the_same_target() {
    let mut e = group(false);
    let original = link("https://t.me/+ordinary", false);
    let page = open_links(&mut e, vec![original.clone()]);
    let mut edit = target("inviteEdit", &page["items"][0]["id"]);
    edit["name"] = json!("Новый");
    edit["seconds"] = json!(-1);
    edit["limit"] = json!(12);
    edit["approval"] = json!(false);
    e.command(&edit);
    access(&mut e, owner());
    assert_eq!(
        ty(e.requests.last().expect("verify edit target")),
        "getChatInviteLink"
    );
    reply(&mut e, original);
    let req = e.requests.last().expect("edit link");
    assert_eq!(ty(req), "editChatInviteLink");
    assert_eq!(req["invite_link"], "https://t.me/+ordinary");
    assert_eq!(req["name"], "Новый");
    assert_eq!(req["expiration_date"], 0);
    assert_eq!(req["member_limit"], 12);
    assert!(!req["@extra"].to_string().contains("ordinary"));
    let mut updated = link("https://t.me/+ordinary", false);
    updated["name"] = json!("Новый");
    updated["member_limit"] = json!(12);
    reply(&mut e, updated);
    assert_eq!(e.events.last().unwrap()["kind"], "inviteEdited");
}

#[test]
fn revokes_only_the_explicitly_confirmed_link_including_primary() {
    let mut e = group(true);
    let original = link("https://t.me/+primary", true);
    let page = open_links(&mut e, vec![original.clone()]);
    let id = &page["items"][0]["id"];
    e.command(&target("inviteRevoke", id));
    access(&mut e, owner());
    assert_eq!(
        ty(e.requests.last().expect("verify before confirmation")),
        "getChatInviteLink"
    );
    reply(&mut e, original.clone());
    let confirm = e.events.last().unwrap().clone();
    assert_eq!(confirm["kind"], "inviteRevokeConfirm");
    assert_eq!(confirm["id"], *id);
    assert!(confirm["ticket"].as_u64().unwrap() > 0);
    let mut command = target("inviteConfirmRevoke", id);
    command["ticket"] = confirm["ticket"].clone();
    e.command(&command);
    access(&mut e, owner());
    assert_eq!(
        ty(e.requests.last().expect("recheck before revoke")),
        "getChatInviteLink"
    );
    reply(&mut e, original.clone());
    let req = e.requests.last().expect("revoke");
    assert_eq!(ty(req), "revokeChatInviteLink");
    assert_eq!(req["invite_link"], "https://t.me/+primary");
    let mut revoked = original;
    revoked["is_revoked"] = json!(true);
    reply(
        &mut e,
        json!({"@type":"chatInviteLinks","total_count":2,"invite_links":[revoked,
        link("https://t.me/+replacement",true)]}),
    );
    assert_eq!(e.events.last().unwrap()["kind"], "inviteRevoked");
    e.command(&command);
    access(&mut e, owner());
    assert!(e.requests.is_empty());
    assert_eq!(e.events.last().unwrap()["kind"], "error");
}

#[test]
fn lists_join_requests_without_exposing_a_link() {
    let mut e = group(true);
    e.command(&panel("open"));
    access(&mut e, owner());
    e.command(&panel("requests"));
    let req = e.requests.last().expect("join requests");
    assert_eq!(ty(req), "getChatJoinRequests");
    assert_eq!(req["chat_id"], CHAT);
    assert_eq!(req["invite_link"], "");
    assert!(req["offset_request"].is_null());
    reply(
        &mut e,
        json!({"@type":"chatJoinRequests","total_count":1,"requests":[
        {"@type":"chatJoinRequest","user_id":17,"date":100,"bio":"Привет"}]}),
    );
    let event = e.events.last().unwrap();
    assert_eq!(event["kind"], "requests");
    assert_eq!(event["items"][0]["user"], 17);
    assert_eq!(event["items"][0]["bio"], "Привет");
    assert_eq!(event["more"], false);
}

#[test]
fn processes_only_the_confirmed_current_join_request() {
    for approve in [true, false] {
        let mut e = group(false);
        e.command(&panel("open"));
        access(&mut e, owner());
        e.command(&panel("requests"));
        let request = json!({"@type":"chatJoinRequest","user_id":17,"date":100,"bio":""});
        let page = json!({"@type":"chatJoinRequests","total_count":1,"requests":[request]});
        reply(&mut e, page.clone());
        let id = e.events.last().unwrap()["items"][0]["id"].clone();
        e.command(&target(
            if approve {
                "inviteApprove"
            } else {
                "inviteDecline"
            },
            &id,
        ));
        access(&mut e, owner());
        let confirm = e.events.last().unwrap().clone();
        assert_eq!(confirm["kind"], "inviteRequestConfirm");
        assert_eq!(confirm["id"], id);
        assert_eq!(confirm["approve"], approve);
        assert!(e.requests.is_empty());
        let mut command = target("inviteConfirmRequest", &id);
        command["ticket"] = confirm["ticket"].clone();
        command["approve"] = json!(approve);
        e.command(&command);
        access(&mut e, owner());
        assert_eq!(
            ty(e.requests.last().expect("recheck requests")),
            "getChatJoinRequests"
        );
        reply(&mut e, page);
        let req = e.requests.last().expect("process request");
        assert_eq!(ty(req), "processChatJoinRequest");
        assert_eq!(req["chat_id"], CHAT);
        assert_eq!(req["user_id"], 17);
        assert_eq!(req["approve"], approve);
        reply(&mut e, json!({"@type":"ok"}));
        assert_eq!(e.events.last().unwrap()["kind"], "inviteRequestDone");
    }
}

#[test]
fn pages_join_requests_with_a_verified_offset() {
    let mut e = group(true);
    e.command(&panel("open"));
    access(&mut e, owner());
    e.command(&panel("requests"));
    let requests: Vec<_> = (0..30)
        .map(|i| {
            json!({"@type":"chatJoinRequest",
        "user_id":100+i,"date":200+i,"bio":""})
        })
        .collect();
    reply(
        &mut e,
        json!({"@type":"chatJoinRequests","total_count":31,"requests":requests}),
    );
    let page = e.events.last().unwrap();
    assert_eq!(page["more"], true);
    e.command(&target("inviteRequestsNext", &page["items"][29]["id"]));
    access(&mut e, owner());
    let req = e.requests.last().expect("next requests");
    assert_eq!(ty(req), "getChatJoinRequests");
    assert_eq!(req["offset_request"]["user_id"], 129);
    reply(
        &mut e,
        json!({"@type":"chatJoinRequests","total_count":31,"requests":[
        {"@type":"chatJoinRequest","user_id":130,"date":230,"bio":""}]}),
    );
    assert_eq!(array(&e.events.last().unwrap()["items"]).len(), 31);
    assert_eq!(e.events.last().unwrap()["more"], false);
}

#[test]
fn refuses_ambiguous_links_and_keeps_paid_links_read_only() {
    let mut e = group(true);
    let mut ambiguous = link("https://t.me/+unknown", false);
    ambiguous.as_object_mut().unwrap().remove("is_primary");
    let mut paid = link("https://t.me/+paid", false);
    paid["subscription_pricing"] = json!({"@type":"starSubscriptionPricing","star_count":10});
    let page = open_links(&mut e, vec![ambiguous, paid]);
    let items = array(&page["items"]);
    assert_eq!(items.len(), 1);
    assert_eq!(items[0]["special"], true);
    assert_eq!(items[0]["editable"], false);
    assert_eq!(items[0]["revocable"], false);
    e.command(&target("inviteRevoke", &items[0]["id"]));
    access(&mut e, owner());
    assert!(e.requests.is_empty());
    assert_eq!(e.events.last().unwrap()["kind"], "error");
}

#[test]
fn accepts_tdlib_links_with_omitted_null_subscription_pricing() {
    let mut e = group(true);
    let mut primary = link("https://t.me/+primary", true);
    let mut ordinary = link("https://t.me/+ordinary", false);
    for item in [&mut primary, &mut ordinary] {
        item.as_object_mut().unwrap().remove("subscription_pricing");
    }
    let page = open_links(&mut e, vec![primary, ordinary]);
    let items = array(&page["items"]);
    assert_eq!(items.len(), 2);
    assert_eq!(items[0]["primary"], true);
    assert_eq!(items[1]["editable"], true);
    assert_eq!(items[1]["special"], false);
}

#[test]
fn allows_explicit_retry_after_a_failed_creation() {
    let mut e = group(false);
    let page = open_links(&mut e, vec![]);
    let mut create = panel("inviteCreate");
    create["page"] = page["page"].clone();
    create["name"] = json!("Клуб");
    create["seconds"] = json!(0);
    create["limit"] = json!(0);
    create["approval"] = json!(false);
    e.command(&create);
    access(&mut e, owner());
    reply(
        &mut e,
        json!({"@type":"error","code":400,"message":"NAME_INVALID"}),
    );
    assert_eq!(e.events.last().unwrap()["kind"], "error");
    e.command(&create);
    access(&mut e, owner());
    assert_eq!(
        ty(e.requests.last().expect("explicit retry")),
        "createChatInviteLink"
    );
}

#[test]
fn a_malformed_confirmation_consumes_the_revoke_ticket() {
    let mut e = group(false);
    let original = link("https://t.me/+ordinary", false);
    let page = open_links(&mut e, vec![original.clone()]);
    let id = &page["items"][0]["id"];
    e.command(&target("inviteRevoke", id));
    access(&mut e, owner());
    reply(&mut e, original);
    let ticket = e.events.last().unwrap()["ticket"].clone();
    e.command(&target("inviteConfirmRevoke", id));
    access(&mut e, owner());
    assert!(e.requests.is_empty());
    let mut retry = target("inviteConfirmRevoke", id);
    retry["ticket"] = ticket;
    e.command(&retry);
    access(&mut e, owner());
    assert!(e.requests.is_empty());
    assert_eq!(e.events.last().unwrap()["kind"], "error");
}

#[test]
fn a_malformed_confirmation_consumes_the_join_ticket() {
    let mut e = group(false);
    e.command(&panel("open"));
    access(&mut e, owner());
    e.command(&panel("requests"));
    reply(
        &mut e,
        json!({"@type":"chatJoinRequests","total_count":1,"requests":[
        {"@type":"chatJoinRequest","user_id":17,"date":100,"bio":""}]}),
    );
    let id = e.events.last().unwrap()["items"][0]["id"].clone();
    e.command(&target("inviteApprove", &id));
    access(&mut e, owner());
    let ticket = e.events.last().unwrap()["ticket"].clone();
    let mut confirm = target("inviteConfirmRequest", &id);
    confirm["approve"] = json!(true);
    e.command(&confirm);
    access(&mut e, owner());
    assert!(e.requests.is_empty());
    confirm["ticket"] = ticket;
    e.command(&confirm);
    access(&mut e, owner());
    assert!(e.requests.is_empty());
    assert_eq!(e.events.last().unwrap()["kind"], "error");
}
