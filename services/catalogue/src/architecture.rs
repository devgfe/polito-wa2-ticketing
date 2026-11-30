/// (feature, layer, source)
const FILES: &[(&str, &str, &str)] = &[
    ("events", "domain", include_str!("events/domain.rs")),
    ("events", "service", include_str!("events/service.rs")),
    ("events", "handler", include_str!("events/handler.rs")),
    ("events", "store", include_str!("events/store.rs")),
    ("venues", "domain", include_str!("venues/domain.rs")),
    ("venues", "service", include_str!("venues/service.rs")),
    ("venues", "handler", include_str!("venues/handler.rs")),
    ("venues", "store", include_str!("venues/store.rs")),
    // Milestone 3 connectivity test
    (
        "connectivity",
        "service",
        include_str!("connectivity/service.rs"),
    ),
    (
        "connectivity",
        "handler",
        include_str!("connectivity/handler.rs"),
    ),
];

fn forbidden(layer: &str) -> &'static [&'static str] {
    match layer {
        "domain" => &[
            "axum",
            "sqlx",
            "service::",
            "store::",
            "handler::",
            "crate::error",
            "crate::auth",
        ],
        "service" => &["axum", "sqlx", "store::", "handler::"],
        "handler" => &["store::", "PgEventRepository", "PgVenueRepository"],
        "store" => &["axum", "handler::"],
        _ => &[],
    }
}

fn code_lines(source: &str) -> impl Iterator<Item = (usize, &str)> {
    source
        .lines()
        .take_while(|line| line.trim() != "#[cfg(test)]")
        .enumerate()
        .map(|(i, line)| (i + 1, line.trim()))
        .filter(|(_, line)| !line.starts_with("//"))
}

#[test]
fn every_layer_depends_only_on_what_adr_0007_allows() {
    let mut violations = Vec::new();

    for (feature, layer, source) in FILES {
        let other = if *feature == "events" {
            "venues"
        } else {
            "events"
        };
        for (n, line) in code_lines(source) {
            for word in forbidden(layer) {
                if line.contains(word) {
                    violations.push(format!("{feature}/{layer}.rs:{n} uses `{word}`"));
                }
            }
            if line.contains(&format!("{other}::")) && !line.contains(&format!("{other}::domain")) {
                violations.push(format!(
                    "{feature}/{layer}.rs:{n} uses {other} beyond its domain"
                ));
            }
        }
    }

    assert!(violations.is_empty(), "\n{}", violations.join("\n"));
}
