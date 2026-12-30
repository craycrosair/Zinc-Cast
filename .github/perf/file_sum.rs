//! The sum that pretend_tv makes of a video, for a file: `file_sum FILE`.
fn main() {
    let bytes = std::fs::read(std::env::args().nth(1).expect("file")).expect("readable");
    let sum = bytes.iter().fold(0xcbf2_9ce4_8422_2325_u64, |h, b| (h ^ u64::from(*b)).wrapping_mul(0x0000_0100_0000_01b3));
    println!("{sum:016x}");
}
