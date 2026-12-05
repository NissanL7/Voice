//! JNI entry point for the offline English proof of concept.
use crate::{engine::{Engine, EngineConfig, Params}, voice, dsp};
use jni::{JNIEnv, objects::{JClass, JString}, sys::{jstring, jfloat}};
use std::{path::PathBuf, sync::{Mutex, OnceLock}};
use anyhow::{Context, Result};

static ENGINE: OnceLock<Mutex<Option<Engine>>> = OnceLock::new();

const MAX_WORDS: usize = 1000;
// Limit exceptionally long pasted text as well as the number of words.
const MAX_CHARS: usize = 12_000;
// Keep each inference small enough to reduce peak temporary model memory.
const MAX_PIECE_CHARS: usize = 160;

fn validate_text(text: &str) -> Result<()> {
    let words = text.split_whitespace().count();
    anyhow::ensure!(words > 0 && words <= MAX_WORDS, "Enter 1–1000 words of English text");
    anyhow::ensure!(text.chars().count() <= MAX_CHARS, "Text must not exceed 12,000 characters");
    Ok(())
}

fn mobile_chunks(text: &str) -> Vec<String> {
    let chars: Vec<char> = text.chars().collect();
    let mut chunks = Vec::new();
    let mut start = 0;
    while start < chars.len() {
        let mut end = (start + MAX_PIECE_CHARS).min(chars.len());
        if end < chars.len() {
            // Prefer a whitespace boundary; hard-split an unusually long word.
            if let Some(i) = (start + 1..end).rev().find(|&i| chars[i].is_whitespace()) {
                end = i;
            }
        }
        let chunk: String = chars[start..end].iter().collect();
        if !chunk.trim().is_empty() { chunks.push(chunk.trim().to_owned()); }
        start = end;
        while start < chars.len() && chars[start].is_whitespace() { start += 1; }
    }
    chunks
}

fn generate(models: String, data: String, ort: String, reference: String, output: String, text: String, speed: f32) -> Result<()> {
    validate_text(&text)?;
    anyhow::ensure!((0.5..=2.0).contains(&speed), "Speed must be between 0.5 and 2");
    let bytes = std::fs::read(reference).context("Reading reference WAV")?;
    anyhow::ensure!(bytes.len() <= 20 * 1024 * 1024, "Reference exceeds 20 MB");
    let (audio, rate) = voice::decode_wav(&bytes).context("Reading reference: use an uncompressed PCM WAV")?;
    anyhow::ensure!(audio.len() >= rate as usize * 6 && audio.len() <= rate as usize * 60, "Reference must be 6–60 seconds");
    anyhow::ensure!(audio.iter().map(|v| v * v).sum::<f32>() / audio.len() as f32 > 0.00001, "Reference is too quiet");
    let mut engine = ENGINE.get_or_init(|| Mutex::new(None)).lock().map_err(|_| anyhow::anyhow!("Inference engine failed; restart the app"))?;
    if engine.is_none() {
        *engine = Some(Engine::load(&EngineConfig { models_dir: PathBuf::from(models), data_dir: PathBuf::from(data), ort_dll: PathBuf::from(ort), use_cuda: false }).context("Loading the offline models")?);
    }
    let engine = engine.as_mut().unwrap();
    let embedding = engine.embed_voice(&audio, rate).context("Analyzing reference voice")?;
    let mut params = Params::default();
    params.speed = speed;
    let mut speech = Vec::new();
    for chunk in mobile_chunks(&text) {
        speech.extend(engine.synthesize(&chunk, &embedding, &params).context("Generating speech")?);
    }
    anyhow::ensure!(!speech.is_empty() && speech.iter().all(|v| v.is_finite()), "Model returned invalid audio");
    std::fs::write(output, voice::encode_wav(&speech, dsp::CONVERTER_RATE)).context("Saving generated audio")?;
    Ok(())
}

#[no_mangle]
pub extern "system" fn Java_com_openvoice_offline_NativeEngine_generate(
    mut env: JNIEnv, _class: JClass, models: JString, data: JString, ort: JString,
    reference: JString, output: JString, text: JString, speed: jfloat,
) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| -> Result<()> {
        let mut s = |v: &JString| -> Result<String> { Ok(env.get_string(v)?.into()) };
        generate(s(&models)?, s(&data)?, s(&ort)?, s(&reference)?, s(&output)?, s(&text)?, speed)
    }));
    let message = match result { Ok(Ok(())) => String::new(), Ok(Err(e)) => format!("{e:#}"), Err(_) => "Native inference failed; restart the app".into() };
    env.new_string(message).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn word_and_character_boundaries() {
        assert!(validate_text("").is_err());
        assert!(validate_text(&vec!["hello"; 1000].join(" ")).is_ok());
        assert!(validate_text(&vec!["hello"; 1001].join(" ")).is_err());
        assert!(validate_text(&"a".repeat(12_000)).is_ok());
        assert!(validate_text(&"a".repeat(12_001)).is_err());
        assert!(validate_text(" one\n two ").is_ok());
    }

    #[test]
    fn chunks_are_bounded_and_preserve_words_and_unicode() {
        let text = vec!["hello"; 1000].join(" ");
        let chunks = mobile_chunks(&text);
        assert!(chunks.len() > 1);
        assert!(chunks.iter().all(|c| c.chars().count() <= MAX_PIECE_CHARS));
        assert_eq!(chunks.join(" "), text);
        let long = "é".repeat(400);
        assert_eq!(mobile_chunks(&long).concat(), long);
        assert!(mobile_chunks(" \n  ").is_empty());
    }
}
