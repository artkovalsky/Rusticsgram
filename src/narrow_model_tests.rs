use super::*;

#[test]
fn reply_quotes_fit_tdlibs_default_1024_character_limit() {
    let text = format!("{}конец", "я".repeat(1019));
    for quote in [
        json!({"text":{"text":text}}),
        json!({"rich_texts":[{"@type":"richTextPlain","text":text}]}),
    ] {
        let input = json!({"id":1,"content":{"@type":"messageText","text":{"text":"Ответ"}},
            "reply_to":{"@type":"messageReplyToMessage","message_id":77,"quote":quote}});
        let row = message(&input, "");
        let rendered = s(&row["reply"]["quote"]["text"]);
        assert_eq!(rendered.chars().count(), 1024);
        assert!(rendered.ends_with("конец"));
    }
}

#[test]
fn clipped_links_do_not_become_a_different_clickable_address() {
    let link = "https://example.org/account";
    let text = format!("{}{}", " ".repeat(8172), link);
    let row = message(
        &json!({"id":1,"content":{"@type":"messageText","text":{"text":text,
        "entities":[{"offset":8172,"length":link.len(),"type":{"@type":"textEntityTypeUrl"}}]}}}),
        "",
    );
    assert!(s(&row["text"]).ends_with('…'));
    assert!(array(&row["entities"]).is_empty());
}

#[test]
fn clipped_message_keeps_spoiler_covered() {
    let text = format!("{}🔒{}", "a".repeat(8191), "secret".repeat(10));
    let input = json!({
        "id": 1,
        "content": {
            "@type": "messageText",
            "text": {
                "@type": "formattedText", "text": text,
                "entities": [{
                    "@type": "textEntity", "offset": 8191, "length": 62,
                    "type": {"@type": "textEntityTypeSpoiler"}
                }]
            }
        }
    });
    let row = message(&input, "Sender");
    let entities = array(&row["entities"]);
    assert_eq!(entities.len(), 1);
    assert_eq!(n(&entities[0]["offset"]), 8191);
    // The clipping ellipsis is outside the hidden text.
    assert_eq!(n(&entities[0]["length"]), 2);
}

#[test]
fn reply_quote_retains_formatted_text_and_spoilers() {
    let input = json!({
        "id": 2,
        "content": {"@type": "messageText", "text": {"text": "Ответ"}},
        "reply_to": {
            "@type": "messageReplyToMessage", "message_id": 42,
            "quote": {
                "@type": "textQuote", "is_manual": true, "position": 3,
                "text": {
                    "@type": "formattedText", "text": "😀 тайна",
                    "entities": [{"@type": "textEntity", "offset": 3, "length": 5,
                        "type": {"@type": "textEntityTypeSpoiler"}}]
                }
            }
        }
    });
    let row = message(&input, "Sender");
    let reply = &row["reply"];
    assert_eq!(n(&reply["id"]), 42);
    assert_eq!(reply["quote"]["manual"], true);
    assert_eq!(s(&reply["quote"]["text"]), "😀 тайна");
    let entities = array(&reply["quote"]["entities"]);
    assert_eq!(entities.len(), 1);
    assert_eq!(ty(&entities[0]["type"]), "textEntityTypeSpoiler");
    assert_eq!(n(&entities[0]["offset"]), 3);
}

#[test]
fn rich_reply_quote_keeps_nested_spoilers() {
    let input = json!({
        "id": 3,
        "content": {"@type": "messageText", "text": {"text": "Ответ"}},
        "reply_to": {
            "@type": "messageReplyToMessage", "message_id": 42,
            "quote": {
                "@type": "textQuote", "text": {"text": "", "entities": []},
                "rich_texts": [{"@type":"richTexts","texts":[
                    {"@type": "richTextPlain", "text": "😀 "},
                    {"@type": "richTextSpoiler", "text":
                        {"@type": "richTextBold", "text":
                            {"@type": "richTextPlain", "text": "тайна"}}}
                ]}]
            }
        }
    });
    let quote = message(&input, "Sender")["reply"]["quote"].clone();
    assert_eq!(s(&quote["text"]), "😀 тайна");
    let entities = array(&quote["entities"]);
    assert!(entities
        .iter()
        .any(|e| ty(&e["type"]) == "textEntityTypeSpoiler"
            && n(&e["offset"]) == 3
            && n(&e["length"]) == 5));
    assert!(entities
        .iter()
        .any(|e| ty(&e["type"]) == "textEntityTypeBold"
            && n(&e["offset"]) == 3
            && n(&e["length"]) == 5));
}

#[test]
fn rich_quote_blocks_keep_line_breaks_and_utf16_spoiler_positions() {
    let m = json!({"id":8,"content":{"@type":"messageText","text":{"text":"Ответ"}},
        "reply_to":{"@type":"messageReplyToMessage","message_id":4,"quote":{
        "rich_texts":[{"@type":"richTextPlain","text":"😀"},
            {"@type":"richTexts","texts":[{"@type":"richTextPlain","text":"А"},
             {"@type":"richTextSpoiler","text":{"@type":"richTextPlain","text":"Б"}}]}]}}});
    let row = message(&m, "");
    let quote = &row["reply"]["quote"];
    assert_eq!(quote["text"], "😀\nАБ");
    assert_eq!(quote["entities"][0]["offset"], 4);
    assert_eq!(quote["entities"][0]["length"], 1);
}

#[test]
fn photo_preview_keeps_thumbnail_dimensions_without_exposing_spoilers() {
    let mut input = json!({
        "id": 4,
        "content": {
            "@type": "messagePhoto",
            "photo": {"minithumbnail": {
                "@type": "minithumbnail", "width": 40, "height": 100, "data": "YWJj"
            }, "sizes": []},
            "caption": {"text": "Подпись", "entities": []}
        }
    });
    let row = message(&input, "Sender");
    assert_eq!(n(&row["thumbWidth"]), 40);
    assert_eq!(n(&row["thumbHeight"]), 100);
    input["content"]["has_spoiler"] = json!(true);
    let hidden = message(&input, "Sender");
    assert_eq!(s(&hidden["thumb"]), "");
    assert_eq!(n(&hidden["thumbWidth"]), 0);
    assert_eq!(n(&hidden["thumbHeight"]), 0);
}

#[test]
fn redacted_messages_do_not_include_reply_quotes() {
    let input = json!({
        "id": 5,
        "content": {"@type": "messagePhoto", "is_secret": true},
        "reply_to": {
            "@type": "messageReplyToMessage", "message_id": 42,
            "quote": {"@type": "textQuote", "text": {"text": "скрыто"}}
        }
    });
    let row = message(&input, "Sender");
    assert!(row["reply"].is_null());
}

#[test]
fn redaction_update_also_drops_the_old_quote_and_preview_dimensions() {
    let mut row = message(
        &json!({"id":7, "content":{"@type":"messagePhoto",
        "photo":{"minithumbnail":{"width":80,"height":120,"data":"YWJj"}}},
        "reply_to":{"@type":"messageReplyToMessage","message_id":4,"quote":{"text":{"text":"старое"}}}}),
        "",
    );
    assert_eq!(row["reply"]["quote"]["text"], "старое");
    assert_eq!(row["thumbWidth"], 80);
    content(&mut row, &json!({"@type":"messagePhoto","is_secret":true}));
    assert!(row["reply"].is_null());
    assert!(row["thumbWidth"].is_null() && row["thumbHeight"].is_null());
}
