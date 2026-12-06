//! JNI entry point for the offline English proof of concept.
use crate::{engine::{Engine, EngineConfig, Params}, voice, dsp};
use jni::{JNIEnv, objects::{JClass, JString}, sys::{jstring, jfloat}};
use std::{path::PathBuf, sync::{Mutex, OnceLock}};
use anyhow::{Context, Result};

static ENGINE: OnceLock<Mutex<Option<Engine>>> = OnceLock::new();

// Drop the cached OpenVoice sessions before loading a large alternative model.
#[no_mangle]
pub extern "system" fn Java_com_openvoice_offline_NativeEngine_unload(_env: JNIEnv, _class: JClass) {
    if let Some(lock) = ENGINE.get() {
        if let Ok(mut engine) = lock.lock() { *engine = None; }
    }
}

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

// Resampling raises or lowers pitch and also changes duration. This is a
// deliberately labelled audio effect, not model-level emotion control.
fn pitch_resample(samples: &[f32], factor: f32) -> Vec<f32> {
    if samples.is_empty() || (factor - 1.0).abs() < 0.0001 { return samples.to_vec(); }
    let count = ((samples.len() as f64 / factor as f64).ceil() as usize).max(1);
    (0..count).map(|i| {
        let at = i as f64 * factor as f64;
        let left = (at as usize).min(samples.len() - 1);
        let right = (left + 1).min(samples.len() - 1);
        let fraction = (at - left as f64) as f32;
        samples[left] * (1.0 - fraction) + samples[right] * fraction
    }).collect()
}

fn generate(models: String, data: String, ort: String, reference: String, output: String, before: String, selected: String, after: String, speed: f32, pitch: f32) -> Result<()> {
    validate_text(&format!("{before}{selected}{after}"))?;
    anyhow::ensure!(pitch.is_finite() && (0.75..=1.5).contains(&pitch), "Invalid pitch setting");
    anyhow::ensure!((pitch - 1.0).abs() < 0.0001 || !selected.trim().is_empty(), "Select words for the pitch effect");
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
    for (text, factor) in [(&before, 1.0), (&selected, pitch), (&after, 1.0)] {
        for chunk in mobile_chunks(text) {
            let samples = engine.synthesize(&chunk, &embedding, &params).context("Generating speech")?;
            speech.extend(pitch_resample(&samples, factor));
        }
    }
    anyhow::ensure!(!speech.is_empty() && speech.iter().all(|v| v.is_finite()), "Model returned invalid audio");
    std::fs::write(output, voice::encode_wav(&speech, dsp::CONVERTER_RATE)).context("Saving generated audio")?;
    Ok(())
}

#[no_mangle]
pub extern "system" fn Java_com_openvoice_offline_NativeEngine_generate(
    mut env: JNIEnv, _class: JClass, models: JString, data: JString, ort: JString,
    reference: JString, output: JString, before: JString, selected: JString, after: JString, speed: jfloat, pitch: jfloat,
) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| -> Result<()> {
        let mut s = |v: &JString| -> Result<String> { Ok(env.get_string(v)?.into()) };
        generate(s(&models)?, s(&data)?, s(&ort)?, s(&reference)?, s(&output)?, s(&before)?, s(&selected)?, s(&after)?, speed, pitch)
    }));
    let message = match result { Ok(Ok(())) => String::new(), Ok(Err(e)) => format!("{e:#}"), Err(_) => "Native inference failed; restart the app".into() };
    env.new_string(message).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

fn convert_hindi(models: String, data: String, ort: String, reference: String, work: String, output: String, factors: String) -> Result<()> {
    let work = PathBuf::from(work);
    let bytes = std::fs::read(reference).context("Reading reference WAV")?;
    anyhow::ensure!(bytes.len() <= 20 * 1024 * 1024, "Reference exceeds 20 MB");
    let (target_audio, target_rate) = voice::decode_wav(&bytes).context("Reading reference WAV")?;
    anyhow::ensure!(target_audio.len() >= target_rate as usize * 6 && target_audio.len() <= target_rate as usize * 60, "Reference must be 6–60 seconds");
    anyhow::ensure!(target_audio.iter().map(|v| v * v).sum::<f32>() / target_audio.len() as f32 > 0.00001, "Reference is too quiet");
    let (anchor, anchor_rate) = voice::decode_wav(&std::fs::read(work.join("anchor.wav"))?)?;
    let list: Vec<f32> = factors.split(',').map(str::parse::<f32>).collect::<Result<_, _>>()?;
    anyhow::ensure!(!list.is_empty() && list.len() <= 1000 && list.iter().all(|f| f.is_finite() && (0.75..=1.5).contains(f)), "Invalid Hindi segments");
    let mut holder = ENGINE.get_or_init(|| Mutex::new(None)).lock().map_err(|_| anyhow::anyhow!("Inference engine failed; restart the app"))?;
    if holder.is_none() {
        *holder = Some(Engine::load(&EngineConfig { models_dir: PathBuf::from(models), data_dir: PathBuf::from(data), ort_dll: PathBuf::from(ort), use_cuda: false }).context("Loading offline models")?);
    }
    let engine = holder.as_mut().unwrap();
    let target_se = engine.embed_voice(&target_audio, target_rate).context("Analyzing reference voice")?;
    let source_se = engine.embed_voice(&anchor, anchor_rate).context("Analyzing Hindi base voice")?;
    let mut speech = Vec::new();
    for (i, factor) in list.iter().enumerate() {
        let (base, rate) = voice::decode_wav(&std::fs::read(work.join(format!("part-{i}.wav")))?)?;
        let converted = engine.convert_external(&base, rate, &source_se, &target_se).context("Converting Hindi speech")?;
        speech.extend(pitch_resample(&converted, *factor));
        speech.extend(std::iter::repeat(0.0f32).take((dsp::CONVERTER_RATE as f32 * 0.05) as usize));
    }
    anyhow::ensure!(!speech.is_empty() && speech.iter().all(|v| v.is_finite()), "Hindi model returned invalid audio");
    std::fs::write(output, voice::encode_wav(&speech, dsp::CONVERTER_RATE)).context("Saving generated audio")?;
    Ok(())
}

#[no_mangle]
pub extern "system" fn Java_com_openvoice_offline_NativeEngine_convertHindi(
    mut env: JNIEnv, _class: JClass, models: JString, data: JString, ort: JString, reference: JString, work: JString, output: JString, factors: JString,
) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| -> Result<()> {
        let mut s = |v: &JString| -> Result<String> { Ok(env.get_string(v)?.into()) };
        convert_hindi(s(&models)?, s(&data)?, s(&ort)?, s(&reference)?, s(&work)?, s(&output)?, s(&factors)?)
    }));
    let message = match result { Ok(Ok(())) => String::new(), Ok(Err(e)) => format!("{e:#}"), Err(_) => "Native Hindi inference failed; restart the app".into() };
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
    fn pitch_effect_changes_frequency_and_duration() {
        let rate = 22050.0f32;
        let wave: Vec<f32> = (0..22050).map(|i| (2.0 * std::f32::consts::PI * 440.0 * i as f32 / rate).sin()).collect();
        let raised = pitch_resample(&wave, 1.25);
        assert_eq!(raised.len(), 17640);
        let crossings = raised.windows(2).filter(|x| x[0] <= 0.0 && x[1] > 0.0).count();
        let frequency = crossings as f32 * rate / raised.len() as f32;
        assert!((frequency - 550.0).abs() < 3.0, "frequency={frequency}");
        assert_eq!(pitch_resample(&wave, 1.0), wave);
        assert!(pitch_resample(&[], 1.25).is_empty());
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
