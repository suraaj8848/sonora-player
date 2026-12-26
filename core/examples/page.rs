//! Prints the short form of a saved answer: cargo run --example page file.json
fn main() {
    let bytes = std::fs::read(std::env::args().nth(1).expect("file")).expect("readable");
    println!("{}", music_core::pages::read(&bytes).unwrap_or_default());
}
