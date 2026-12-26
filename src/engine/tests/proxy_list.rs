use super::*;

fn entry(id: i64, enabled: bool) -> V {
    json!({"@type":"addedProxy","id":id,"comment":"sensitive","is_enabled":enabled,
        "proxy":{"@type":"proxy","server":"example.invalid","port":443,
            "type":{"@type":"proxyTypeMtproto","secret":"private"}}})
}
fn results() -> V {
    json!({"@type":"addedProxies","proxies":[entry(3,true),entry(4,false)]})
}
fn reply(e: &mut Engine, kind: &str, mut result: V) {
    let request = e.requests.pop().unwrap();
    assert_eq!(ty(&request), kind);
    result["@extra"] = request["@extra"].clone();
    e.update(&result);
}
fn menu(e: &mut Engine) -> V {
    e.requests.clear();
    e.command(&json!({"cmd":"savedProxies","action":"list","token":10}));
    reply(e, "getProxies", results());
    e.flush()
        .into_iter()
        .find(|row| row["event"] == "savedProxies")
        .unwrap()
}
fn action(row: &V, verb: &str, id: i64) -> V {
    json!({"cmd":"savedProxies","action":verb,"token":row["token"],"revision":row["revision"],"id":id})
}

#[test]
fn saved_proxies_are_safe_before_login_and_ping_preserves_the_active_route() {
    let mut e = Engine::new(&json!({}));
    state(&mut e, "WaitPhoneNumber");
    let list = menu(&mut e);
    assert_eq!(list["items"][0]["active"], true);
    assert_eq!(list["items"][1]["server"], "example.invalid");
    assert!(!list.to_string().contains("private"));
    assert!(!list.to_string().contains("sensitive"));
    e.command(&action(&list, "ping", 4));
    reply(&mut e, "getProxies", results());
    assert_eq!(e.requests.len(), 1);
    assert_eq!(e.requests[0]["proxy"], entry(4, false)["proxy"]);
    reply(
        &mut e,
        "pingProxy",
        json!({"@type":"seconds","seconds":0.142}),
    );
    let done = e.flush().pop().unwrap();
    assert_eq!(done["ms"], 142);
    assert_eq!(done["id"], 4);
    assert!(e.requests.is_empty());
    assert!(!done.to_string().contains("private"));
}

#[test]
fn saved_proxies_failed_refresh_cannot_disable_the_new_route_using_the_previous_row() {
    for failed in [
        json!({"@type":"error","code":500}),
        json!({"@type":"addedProxies"}),
    ] {
        let mut e = Engine::new(&json!({}));
        state(&mut e, "WaitPhoneNumber");
        let list = menu(&mut e);
        e.command(&action(&list, "enable", 4));
        reply(&mut e, "enableProxy", json!({"@type":"ok"}));
        reply(&mut e, "getProxies", failed);
        let result = e
            .flush()
            .into_iter()
            .find(|r| r["event"] == "savedProxies")
            .unwrap();
        assert_ne!(result["reason"], "");
        e.command(&action(&result, "disable", 3));
        assert!(e.requests.is_empty());
        assert_eq!(result["items"], json!([]));
        e.command(&json!({"cmd":"savedProxies","action":"list","token":11}));
        reply(
            &mut e,
            "getProxies",
            json!({"@type":"addedProxies","proxies":[entry(3,false),entry(4,true)]}),
        );
        let current = e
            .flush()
            .into_iter()
            .find(|r| r["event"] == "savedProxies")
            .unwrap();
        e.command(&action(&current, "disable", 4));
        reply(
            &mut e,
            "getProxies",
            json!({"@type":"addedProxies","proxies":[entry(3,false),entry(4,true)]}),
        );
        assert_eq!(ty(e.requests.last().unwrap()), "disableProxy");
    }
}

#[test]
fn saved_proxies_validate_actions_and_confirm_removal_before_changing_a_route() {
    let mut e = active();
    let list = menu(&mut e);
    e.command(&action(&list, "remove", 4));
    e.command(&action(&list, "disable", 4));
    e.command(&action(&list, "enable", 100));
    assert!(e.requests.is_empty());
    e.command(&action(&list, "enable", 4));
    e.command(&action(&list, "enable", 4));
    assert_eq!(e.requests.len(), 1);
    assert_eq!(e.requests[0]["proxy_id"], 4);
    reply(&mut e, "enableProxy", json!({"@type":"ok"}));
    reply(
        &mut e,
        "getProxies",
        json!({"@type":"addedProxies","proxies":[entry(3,false),entry(4,true)]}),
    );
    let current = e.flush().pop().unwrap();
    e.command(&action(&list, "enable", 4));
    assert!(e.requests.is_empty());
    e.command(&action(&current, "disable", 4));
    reply(
        &mut e,
        "getProxies",
        json!({"@type":"addedProxies","proxies":[entry(3,false),entry(4,true)]}),
    );
    reply(&mut e, "disableProxy", json!({"@type":"ok"}));
    reply(
        &mut e,
        "getProxies",
        json!({"@type":"addedProxies","proxies":[entry(4,false)]}),
    );
    let mut remove = action(&e.flush().pop().unwrap(), "remove", 4);
    remove["confirmed"] = json!(true);
    e.command(&remove);
    assert_eq!(e.requests[0]["proxy_id"], 4);
    reply(&mut e, "removeProxy", json!({"@type":"ok"}));
    reply(
        &mut e,
        "getProxies",
        json!({"@type":"addedProxies","proxies":[]}),
    );
    assert_eq!(e.flush().pop().unwrap()["items"], json!([]));
}

#[test]
fn proxy_save_does_not_activate_and_late_errors_never_expose_the_secret() {
    let mut e = active();
    e.command(&json!({"cmd":"savedProxies","action":"save","token":42,"host":"test.invalid","port":"443","secret":"private"}));
    assert_eq!(e.requests.len(), 1);
    assert_eq!(e.requests[0]["enable"], false);
    reply(&mut e, "addProxy", entry(4, false));
    reply(&mut e, "getProxies", results());
    let list = e.flush().pop().unwrap();
    e.command(&action(&list, "ping", 4));
    reply(&mut e, "getProxies", results());
    reply(
        &mut e,
        "pingProxy",
        json!({"@type":"error","code":408,"message":"private"}),
    );
    let result = e.flush().pop().unwrap();
    assert_eq!(result["reason"], "timeout");
    assert!(!result.to_string().contains("private"));
    e.command(&action(&result, "ping", 4));
    reply(&mut e, "getProxies", results());
    e.command(&json!({"cmd":"savedProxies","action":"close","token":42}));
    reply(
        &mut e,
        "pingProxy",
        json!({"@type":"error","code":400,"message":"private"}),
    );
    assert!(e.flush().is_empty());
}

#[test]
fn saved_proxy_ping_ignores_changed_rows_and_a_late_answer_after_sign_in() {
    let mut e = Engine::new(&json!({}));
    let list = menu(&mut e);
    e.command(&action(&list, "ping", 4));
    let mut other = results();
    other["proxies"][1]["proxy"]["server"] = json!("changed.invalid");
    reply(&mut e, "getProxies", other);
    assert!(e.requests.is_empty());
    let list = e.flush().pop().unwrap();
    e.command(&action(&list, "ping", 4));
    state(&mut e, "WaitCode");
    e.flush();
    reply(&mut e, "getProxies", results());
    assert!(e.flush().is_empty() && e.requests.is_empty());
}

#[test]
fn saved_proxies_failed_ping_lookup_invalidates_the_actionable_list() {
    for failed in [
        json!({"@type":"error","code":503}),
        json!({"@type":"addedProxies"}),
        json!({"@type":"ok"}),
    ] {
        let mut e = active();
        let list = menu(&mut e);
        e.command(&action(&list, "ping", 3));
        reply(&mut e, "getProxies", failed);
        let result = e.flush().pop().unwrap();
        assert_eq!(result["items"], json!([]));
        e.command(&action(&result, "disable", 3));
        assert!(e.requests.is_empty());
    }
}

#[test]
fn saved_proxies_never_disable_a_different_route_after_a_delayed_change() {
    for update in [
        json!({"@type":"addedProxies","proxies":[entry(3,false),entry(4,true)]}),
        json!({"@type":"error","code":500}),
        json!({"@type":"addedProxies","proxies":[entry(3,true),entry(4,true)]}),
    ] {
        let mut e = active();
        let list = menu(&mut e);
        e.command(&action(&list, "disable", 3));
        reply(&mut e, "getProxies", update);
        assert!(e.requests.is_empty());
        assert_eq!(e.flush().pop().unwrap()["reason"], "unavailable");
    }
}

#[test]
fn saved_proxies_pending_lookup_is_revoked_when_the_manual_route_changes() {
    for command in [
        json!({"cmd":"proxy","host":"test.invalid","secret":"xyz","port":"443"}),
        json!({"cmd":"noProxy"}),
    ] {
        let mut e = active();
        let list = menu(&mut e);
        e.command(&action(&list, "ping", 3));
        let check = e.requests.pop().unwrap();
        e.command(&command);
        assert!(matches!(
            ty(&e.requests.pop().unwrap()),
            "addProxy" | "disableProxy"
        ));
        let mut old = results();
        old["@extra"] = check["@extra"].clone();
        e.update(&old);
        assert!(e.requests.is_empty());
        e.command(&action(&list, "disable", 3));
        assert!(e.requests.is_empty());
    }
}
