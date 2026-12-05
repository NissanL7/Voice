//! JNI entry point for the offline English proof of concept.
use crate::{engine::{Engine, EngineConfig, Params}, voice, dsp};
use jni::{JNIEnv, objects::{JClass, JString}, sys::{jstring, jfloat}};
use std::{path::PathBuf, sync::{Mutex, OnceLock}};
use anyhow::{Context, Result};

static ENGINE: OnceLock<Mutex<Option<Engine>>> = OnceLock::new();

fn generate(models: String, data: String, ort: String, reference: String, output: String, text: String, speed: f32) -> Result<()> {
    anyhow::ensure!(!text.trim().is_empty() && text.chars().count() <= 300, "Enter 1–300 characters of English text");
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
    let speech = engine.synthesize(&text, &embedding, &params).context("Generating speech")?;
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
