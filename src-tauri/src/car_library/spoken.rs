//! "Play … on Psysonic" with the app closed: the ranking of `mobileShell/car/siriPlay.ts`.

use psysonic_library::identity::norm_part;

/// Lower case, no accents or punctuation, words apart by one space.
pub fn normalize(text: &str) -> String {
    text.split(|c: char| !c.is_alphanumeric())
        .filter_map(norm_part)
        .collect::<Vec<_>>()
        .join(" ")
}

pub fn same(a: &str, b: &str) -> bool {
    let a = normalize(a);
    !a.is_empty() && a == normalize(b)
}

const APP_NAMES: [&str; 4] = ["psysonic", "psysonik", "psychonic", "psychic"];
const APP_NAME_LINKS: [&str; 12] = [
    "mit", "in", "im", "auf", "bei", "via", "über", "und", "on", "with", "using", "and",
];

/// The request without a trailing "on Psysonic", which assistants sometimes leave in.
pub fn strip_app_name(text: &str) -> String {
    let words: Vec<&str> = text.split_whitespace().collect();
    let lower: Vec<String> = words.iter().map(|word| word.to_lowercase()).collect();
    let app_words = match lower.as_slice() {
        [.., name] if APP_NAMES.contains(&name.as_str()) => 1,
        [.., psy, sonic] if psy == "psy" && sonic == "sonic" => 2,
        _ => return words.join(" "),
    };
    let rest = words.len() - app_words;
    if rest >= 2 && APP_NAME_LINKS.contains(&lower[rest - 1].as_str()) {
        words[..rest - 1].join(" ")
    } else {
        words.join(" ")
    }
}

/// 2 = equal, 1 = the same first four letters or more, 0 = unrelated.
fn closeness(heard: &str, actual: &str) -> u32 {
    let a: Vec<char> = normalize(heard).chars().filter(|c| *c != ' ').collect();
    let b: Vec<char> = normalize(actual).chars().filter(|c| *c != ' ').collect();
    if a.is_empty() || b.is_empty() {
        return 0;
    }
    if a == b {
        return 2;
    }
    let common = a.iter().zip(&b).take_while(|(x, y)| x == y).count();
    u32::from(common >= 4)
}

/// How well a song or album fits what was said; 0 when its title was not said at all.
pub fn score(query: &str, title: &str, artist: &str, artist_hint: &str) -> u32 {
    let said = format!(" {} ", normalize(query));
    let title = normalize(title);
    if title.is_empty() || !said.contains(&format!(" {title} ")) {
        return 0;
    }
    let rest = said.replacen(&format!(" {title} "), " ", 1);
    let heard_artist = if artist_hint.is_empty() {
        rest.trim()
    } else {
        artist_hint
    };
    let exact = said.trim() == title;
    (if exact { 30 } else { 20 }) + closeness(heard_artist, artist) * 5
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn leaves_the_app_name_out_of_the_request() {
        assert_eq!(strip_app_name("Album A on Psysonic"), "Album A");
        assert_eq!(strip_app_name("Band A mit psy sonic"), "Band A");
        assert_eq!(strip_app_name("Psychic"), "Psychic");
        assert_eq!(strip_app_name("In the Dark"), "In the Dark");
    }

    #[test]
    fn a_title_counts_more_than_an_artist_and_whole_words_only() {
        assert_eq!(score("Song", "Song", "Band", ""), 30);
        assert_eq!(score("Bänd Song", "Song", "Band", ""), 30);
        assert_eq!(score("Songs of Joy", "Song", "Band", ""), 0);
        assert!(
            score("Song by Band", "Song", "Other", "Band") < score("Song", "Song", "Band", "Band")
        );
    }
}
