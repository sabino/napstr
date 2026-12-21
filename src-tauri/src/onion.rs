pub fn is_v3_onion(host: &str) -> bool {
    host.strip_suffix(".onion")
        .map(|service| {
            service.len() == 56
                && service
                    .bytes()
                    .all(|byte| byte.is_ascii_lowercase() || (b'2'..=b'7').contains(&byte))
        })
        .unwrap_or(false)
}
