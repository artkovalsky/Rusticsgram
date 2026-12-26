use super::*;

#[test]
fn diagnostics_lists_proxies_before_login_without_exposing_credentials() {
    let mut engine = Engine::new(&json!({}));
    engine.command(&json!({"cmd":"connectionDiagnostics","token":7}));
    let request = engine.requests.last().expect("proxy list request").clone();
    assert_eq!(ty(&request), "getProxies");
    engine.update(
        &json!({"@type":"addedProxies","@extra":request["@extra"],"proxies":[{
        "@type":"addedProxy","id":1,"is_enabled":true,"comment":"private-comment",
        "proxy":{"@type":"proxy","server":"private.invalid","port":443,
            "type":{"@type":"proxyTypeMtproto","secret":"private-secret"}}}]}),
    );
    let output = serde_json::to_string(&engine.events).unwrap();
    assert!(engine
        .events
        .iter()
        .any(|e| e["event"] == "connectionDiagnostics" && e["token"] == 7 && e["proxy"] == true));
    for secret in ["private.invalid", "private-secret", "private-comment"] {
        assert!(!output.contains(secret));
    }
}

#[test]
fn diagnostics_measures_direct_connection_and_explains_tdlib_state_after_login() {
    let mut engine = Engine::new(&json!({}));
    engine.update(&json!({"@type":"updateAuthorizationState",
        "authorization_state":{"@type":"authorizationStateReady"}}));
    engine.update(&json!({"@type":"updateConnectionState",
        "state":{"@type":"connectionStateConnecting"}}));
    engine.events.clear();
    engine.command(&json!({"cmd":"connectionDiagnostics","token":8}));
    let list = engine.requests.last().unwrap().clone();
    engine.update(&json!({"@type":"addedProxies","@extra":list["@extra"],"proxies":[]}));
    let ping = engine.requests.last().unwrap().clone();
    assert_eq!(ty(&ping), "pingProxy");
    assert!(ping["proxy"].is_null());
    engine.update(&json!({"@type":"seconds","@extra":ping["@extra"],"seconds":0.1234}));
    let result = engine.events.last().unwrap();
    assert_eq!(result["state"], "connectionStateConnecting");
    assert_eq!(result["phase"], "done");
    assert_eq!(result["proxy"], false);
    assert_eq!(result["latencyMs"], 123);
}

#[test]
fn diagnostics_drops_old_results_after_refresh_auth_and_background() {
    let mut engine = Engine::new(&json!({}));
    engine.command(&json!({"cmd":"connectionDiagnostics","token":1}));
    let old = engine.requests.last().unwrap().clone();
    engine.command(&json!({"cmd":"connectionDiagnostics","token":2}));
    let current = engine.requests.last().unwrap().clone();
    engine.events.clear();
    let count = engine.requests.len();
    engine.update(&json!({"@type":"addedProxies","@extra":old["@extra"],"proxies":[]}));
    assert!(engine.events.is_empty());
    assert_eq!(engine.requests.len(), count);
    engine.update(&json!({"@type":"updateAuthorizationState",
        "authorization_state":{"@type":"authorizationStateWaitPhoneNumber"}}));
    engine.events.clear();
    engine.update(&json!({"@type":"addedProxies","@extra":current["@extra"],"proxies":[]}));
    assert!(engine.events.is_empty());
    engine.command(&json!({"cmd":"connectionDiagnostics","token":3}));
    let background = engine.requests.last().unwrap().clone();
    engine.command(&json!({"cmd":"foreground","active":false}));
    engine.events.clear();
    engine.update(&json!({"@type":"addedProxies","@extra":background["@extra"],"proxies":[]}));
    assert!(engine.events.is_empty());
}

#[test]
fn diagnostics_and_legacy_proxy_errors_never_expose_tdlib_messages() {
    let mut engine = Engine::new(&json!({}));
    engine.command(&json!({"cmd":"connectionDiagnostics","token":4}));
    let list = engine.requests.last().unwrap().clone();
    engine.update(&json!({"@type":"error","@extra":list["@extra"],"code":408,
        "message":"TIMEOUT for private.invalid private-secret"}));
    assert_eq!(engine.events.last().unwrap()["reason"], "timeout");
    engine.command(
        &json!({"cmd":"proxy","host":"private.invalid","port":443,"secret":"private-secret"}),
    );
    let add = engine.requests.last().unwrap().clone();
    engine.update(&json!({"@type":"error","@extra":add["@extra"],"code":400,
        "message":"invalid proxy private.invalid private-secret"}));
    assert_eq!(engine.events.last().unwrap()["event"], "proxyError");
    let output = serde_json::to_string(&engine.events).unwrap();
    assert!(!output.contains("private.invalid"));
    assert!(!output.contains("private-secret"));
    assert!(!output.contains("TIMEOUT for"));
}

#[test]
fn diagnostics_does_not_ping_directly_when_proxy_list_is_malformed() {
    let mut engine = Engine::new(&json!({}));
    engine.command(&json!({"cmd":"connectionDiagnostics","token":9}));
    let list = engine.requests.last().unwrap().clone();
    let requests = engine.requests.len();
    engine.update(
        &json!({"@type":"addedProxies","@extra":list["@extra"],"proxies":[{
        "@type":"addedProxy","proxy":{"@type":"proxy","server":"private.invalid","port":443,
            "type":{"@type":"proxyTypeMtproto","secret":"private-secret"}}}]}),
    );
    assert_eq!(engine.requests.len(), requests);
    assert_eq!(engine.events.last().unwrap()["phase"], "error");
}

#[test]
fn diagnostics_reports_web_proxy_without_opening_an_unsupported_carrier() {
    let mut engine = Engine::new(&json!({}));
    engine.command(&json!({"cmd":"connectionDiagnostics","token":10}));
    let list = engine.requests.last().unwrap().clone();
    let requests = engine.requests.len();
    engine.update(&json!({"@type":"addedProxies","@extra":list["@extra"],"proxies":[{
        "@type":"addedProxy","is_enabled":true,"proxy":{"@type":"proxy","server":"private.invalid",
            "port":443,"type":{"@type":"proxyTypeWeb","path":"/private","secret":"private-secret"}}}]}));
    assert_eq!(engine.requests.len(), requests);
    let result = engine.events.last().unwrap();
    assert_eq!(result["proxyType"], "web");
    assert_eq!(result["reason"], "unsupported");
}

#[test]
fn diagnostics_accepts_one_result_per_step_and_never_replays_a_probe() {
    let mut e = Engine::new(&json!({}));
    e.command(&json!({"cmd":"connectionDiagnostics","token":42}));
    let list = e.requests.pop().unwrap();
    let response = json!({"@type":"addedProxies","@extra":list["@extra"],"proxies":[{
        "@type":"addedProxy","id":9,"is_enabled":true,"proxy":{"@type":"proxy",
            "server":"proxy.invalid","port":443,"type":{"@type":"proxyTypeMtproto","secret":"private"}}}]});
    e.update(&response);
    let ping = e.requests.pop().unwrap();
    assert_eq!(ty(&ping), "pingProxy");
    assert_eq!(ping["proxy"], response["proxies"][0]["proxy"]);
    e.requests.clear();
    e.update(&json!({"@type":"seconds","@extra":ping["@extra"],"seconds":0.042}));
    let event = e.events.pop().unwrap();
    assert_eq!(event["latencyMs"], 42);
    e.events.clear();
    e.update(&json!({"@type":"error","message":"private","@extra":ping["@extra"]}));
    e.update(&json!({"@type":"addedProxies","@extra":list["@extra"],"proxies":[]}));
    assert!(e.requests.is_empty());
    assert!(e.events.is_empty());
}

#[test]
fn testing_an_entered_proxy_never_changes_the_active_route_or_exposes_the_draft() {
    let mut e = Engine::new(&json!({}));
    e.requests.clear();
    let mut cmd = json!({"cmd":"connectionDiagnostics","token":12,"candidate":true,
        "host":"draft.invalid","port":"443","secret":"draft-secret"});
    e.command(&cmd);
    assert_eq!(e.requests.len(), 1);
    let ping = e.requests.pop().unwrap();
    assert_eq!(ty(&ping), "pingProxy");
    assert_eq!(
        ping["proxy"],
        json!({"@type":"proxy","server":"draft.invalid","port":443,
        "type":{"@type":"proxyTypeMtproto","secret":"draft-secret"}})
    );
    assert!(!ping["@extra"].to_string().contains("draft"));
    e.update(
        &json!({"@type":"error","code":400,"message":"Bad secret draft-secret for draft.invalid",
        "@extra":ping["@extra"]}),
    );
    assert_eq!(e.events.last().unwrap()["reason"], "proxy");
    assert!(!json!(e.events).to_string().contains("draft"));
    cmd["port"] = json!("0");
    e.command(&cmd);
    assert!(e.requests.is_empty());
    assert_eq!(e.events.last().unwrap()["phase"], "error");
    cmd["cmd"] = json!("proxy");
    cmd["port"] = json!("443");
    e.command(&cmd);
    let enable = e.requests.pop().unwrap();
    assert_eq!(ty(&enable), "addProxy");
    assert_eq!(enable["proxy"], ping["proxy"]);
    assert_eq!(enable["enable"], true);
}
