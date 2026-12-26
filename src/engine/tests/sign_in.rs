use super::*;

fn enter(e: &mut Engine, stage: V) -> V {
    e.update(&json!({"@type":"updateAuthorizationState","authorization_state":stage}));
    e.flush()
        .into_iter()
        .find(|row| row["event"] == "auth")
        .unwrap()
}

#[test]
fn qr_login_is_scoped_to_the_current_prompt_and_refreshes_without_exposing_the_link() {
    let mut e = Engine::new(&json!({}));
    let phone = enter(&mut e, json!({"@type":"authorizationStateWaitPhoneNumber"}));
    e.requests.clear();
    let qr = json!({"cmd":"qrLogin","revision":phone["revision"],"other":[12,12,0,-1,38]});
    e.command(&qr);
    e.command(&qr);
    assert_eq!(e.requests.len(), 1);
    let request = e.requests.pop().unwrap();
    assert_eq!(ty(&request), "requestQrCodeAuthentication");
    assert_eq!(request["other_user_ids"], json!([12, 38]));

    let next = |e: &mut Engine, token: &str| {
        enter(
            e,
            json!({
                "@type":"authorizationStateWaitOtherDeviceConfirmation",
                "link":format!("tg://login?token={token}")
            }),
        )
    };
    let old = next(&mut e, "one_2-old");
    let new = next(&mut e, "new_2-two");
    assert!(old["qr"].as_array().unwrap().len() >= 21);
    assert_ne!(old["qr"], new["qr"]);
    assert_ne!(old["revision"], new["revision"]);
    assert!(!new.to_string().contains("new_2-two"));
    e.update(&json!({"@type":"error","code":400,"message":"old","@extra":request["@extra"]}));
    e.command(&qr);
    assert!(e.requests.is_empty());
    assert!(e.flush().is_empty());
}

#[test]
fn registration_requires_current_terms_explicit_confirmation_and_a_valid_name() {
    let mut e = Engine::new(&json!({}));
    e.requests.clear();
    let sign_up = |text: &str| {
        json!({"@type":"authorizationStateWaitRegistration",
        "terms_of_service":{"text":{"text":text},"min_user_age":16,"show_popup":true}})
    };
    let first = enter(&mut e, sign_up("Первые условия"));
    let now = enter(&mut e, sign_up("Новые условия"));
    let mut form = json!({"cmd":"register","revision":first["revision"],"first":" Таня ","last":" Иванова ",
        "accepted":true,"ageConfirmed":true,"silent":true});
    e.command(&form);
    form["revision"] = now["revision"].clone();
    form["ageConfirmed"] = json!(false);
    e.command(&form);
    form["ageConfirmed"] = json!(true);
    form["accepted"] = json!(false);
    e.command(&form);
    form["accepted"] = json!(true);
    for bad_name in ["".to_owned(), "  ".to_owned(), "Я".repeat(65)] {
        form["first"] = json!(bad_name);
        e.command(&form);
    }
    assert!(e.requests.is_empty());
    form["first"] = json!(" Таня ");
    e.command(&form);
    e.command(&form);
    assert_eq!(e.requests.len(), 1);
    let request = e.requests.pop().unwrap();
    assert_eq!(ty(&request), "registerUser");
    assert_eq!(request["first_name"], "Таня");
    assert_eq!(request["last_name"], "Иванова");
    assert_eq!(request["disable_notification"], true);
    assert_eq!(now["terms"], "Новые условия");
    assert_eq!(now["minAge"], 16);
    e.flush();
    e.update(&json!({"@type":"error","code":400,"message":"private","@extra":request["@extra"]}));
    let errors = e.flush();
    assert_eq!(errors[0]["event"], "error");
    assert!(!json!(errors).to_string().contains("private"));
    e.command(&form);
    assert_eq!(e.requests.len(), 1);
}

#[test]
fn registration_without_a_server_terms_object_still_needs_explicit_consent() {
    let mut e = Engine::new(&json!({}));
    e.requests.clear();
    let event = enter(
        &mut e,
        json!({"@type":"authorizationStateWaitRegistration"}),
    );
    assert_eq!(event["webTerms"], true);
    let mut create =
        json!({"cmd":"register","revision":event["revision"],"first":"Ира","accepted":false});
    e.command(&create);
    assert!(e.requests.is_empty());
    create["accepted"] = json!(true);
    e.command(&create);
    assert_eq!(ty(&e.requests.pop().unwrap()), "registerUser");
}

#[test]
fn qr_cancellation_checks_the_current_tdlib_state_before_resetting_the_login() {
    let mut e = Engine::new(&json!({}));
    e.requests.clear();
    let bad = enter(
        &mut e,
        json!({"@type":"authorizationStateWaitOtherDeviceConfirmation",
        "link":"https://example.invalid/track"}),
    );
    assert!(bad["qr"].is_null());
    let cancel = json!({"cmd":"cancelLogin","revision":bad["revision"],"confirmed":true});
    e.command(&json!({"cmd":"cancelLogin","revision":bad["revision"]}));
    assert!(e.requests.is_empty());
    e.command(&cancel);
    let check = e.requests.pop().unwrap();
    assert_eq!(ty(&check), "getAuthorizationState");
    e.update(&json!({"@type":"authorizationStateReady","@extra":check["@extra"]}));
    assert!(e.requests.is_empty());
    let ready = enter(&mut e, json!({"@type":"authorizationStateReady"}));
    e.requests.clear();
    e.command(&cancel);
    e.command(&json!({"cmd":"cancelLogin","revision":ready["revision"],"confirmed":true}));
    assert!(e.requests.is_empty());
}

#[test]
fn confirmed_login_reset_requires_an_unchanged_unfinished_authorization() {
    for (stage, transition) in [
        ("WaitOtherDeviceConfirmation", "ready_before_check"),
        ("WaitOtherDeviceConfirmation", "ready_in_queue"),
        ("WaitRegistration", "background"),
        ("WaitOtherDeviceConfirmation", "error"),
        ("WaitRegistration", "cancel"),
        ("WaitOtherDeviceConfirmation", "cancel"),
    ] {
        let mut e = Engine::new(&json!({}));
        e.requests.clear();
        let kind = format!("authorizationState{stage}");
        let prompt = enter(&mut e, json!({"@type":kind,"link":"tg://login?token=code"}));
        e.command(&json!({"cmd":"cancelLogin","revision":prompt["revision"],"confirmed":true}));
        let check = e.requests.pop().unwrap();
        assert_eq!(ty(&check), "getAuthorizationState");
        if transition == "ready_before_check" {
            enter(&mut e, json!({"@type":"authorizationStateReady"}));
        }
        let state = if transition == "error" {
            "error"
        } else {
            &kind
        };
        e.update(&json!({"@type":state,"link":"tg://login?token=code","@extra":check["@extra"]}));
        assert!(!e.requests.iter().any(|r| ty(r) == "logOut"));
        if transition == "ready_in_queue" {
            enter(&mut e, json!({"@type":"authorizationStateReady"}));
        } else if transition == "background" {
            e.command(&json!({"cmd":"foreground","active":false}));
        }
        e.td_queue_drained();
        e.td_queue_drained();
        assert_eq!(
            e.requests.iter().filter(|r| ty(r) == "logOut").count(),
            usize::from(transition == "cancel"),
            "{transition}"
        );
    }
}

#[test]
fn pending_phone_and_qr_attempts_cannot_overwrite_each_other() {
    let mut e = Engine::new(&json!({}));
    e.requests.clear();
    let phone = enter(&mut e, json!({"@type":"authorizationStateWaitPhoneNumber"}));
    let qr = json!({"cmd":"qrLogin","revision":phone["revision"]});
    let number = json!({"cmd":"auth","value":"+12345678900","revision":phone["revision"]});
    e.command(&number);
    e.command(&qr);
    assert_eq!(e.requests.len(), 1);
    let attempt = e.requests.pop().unwrap();
    e.update(&json!({"@type":"error","code":400,"message":"PHONE_NUMBER_INVALID","@extra":attempt["@extra"]}));
    assert!(s(&e.flush()[0]["text"]).contains("номер"));
    e.command(&qr);
    e.command(&number);
    assert_eq!(e.requests.len(), 1);
    let request = e.requests.pop().unwrap();
    assert_eq!(ty(&request), "requestQrCodeAuthentication");
    e.update(&json!({"@type":"error","code":429,"message":"sensitive","@extra":request["@extra"]}));
    assert!(!json!(e.flush()).to_string().contains("sensitive"));
    e.command(&number);
    let retry = e.requests.pop().unwrap();
    enter(&mut e, json!({"@type":"authorizationStateWaitCode"}));
    e.update(&json!({"@type":"error","code":400,"message":"sensitive","@extra":retry["@extra"]}));
    assert!(e.flush().is_empty());
}
