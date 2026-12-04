"""OpenVoice V2 inference, based on upstream demo_part3.ipynb.

Imports are deliberately lazy: the API can report a useful setup error if ML
packages/checkpoints are missing. One worker owns this engine and its models.
"""
import os
from pathlib import Path
import tempfile

LANGUAGES = {"EN": "English", "ES": "Spanish", "FR": "French", "ZH": "Chinese", "JP": "Japanese", "KR": "Korean"}

class OpenVoiceEngine:
    def __init__(self, checkpoints: Path):
        self.checkpoints = checkpoints
        self.converter = None
        self.models = {}
        self.device = None

    def available(self):
        return (self.checkpoints / 'converter/config.json').is_file() and (self.checkpoints / 'converter/checkpoint.pth').is_file() and (self.checkpoints / 'base_speakers/ses').is_dir()

    def load(self):
        if self.converter is not None:
            return
        if not self.available():
            raise RuntimeError('OpenVoice V2 checkpoints not found; see the model setup guide')
        import torch
        from openvoice.api import ToneColorConverter
        self.device = os.getenv('OPENVOICE_DEVICE', 'cuda:0' if torch.cuda.is_available() else 'cpu')
        converter = ToneColorConverter(str(self.checkpoints / 'converter/config.json'), device=self.device)
        converter.load_ckpt(str(self.checkpoints / 'converter/checkpoint.pth'))
        self.converter = converter

    def generate(self, text, language, speed, reference, output):
        import torch
        from openvoice import se_extractor
        from melo.api import TTS
        self.load()
        if language not in self.models:
            self.models[language] = TTS(language=language, device=self.device)
        model = self.models[language]
        speakers = model.hps.data.spk2id
        # Match the source embedding shipped with the official V2 checkpoints.
        key = 'EN-US' if language == 'EN' and 'EN-US' in speakers else next(iter(speakers.keys()))
        embedding = self.checkpoints / 'base_speakers/ses' / (key.lower().replace('_', '-') + '.pth')
        if not embedding.is_file():
            raise RuntimeError('Missing source speaker embedding: ' + embedding.name)
        with tempfile.TemporaryDirectory(prefix='openvoice-', dir=Path(output).parent) as tmp:
            target_se, _ = se_extractor.get_se(str(reference), self.converter, target_dir=tmp, vad=True)
            source_se = torch.load(str(embedding), map_location=self.device)
            base = str(Path(tmp) / 'base.wav')
            model.tts_to_file(text, speakers[key], base, speed=speed, quiet=True)
            self.converter.convert(audio_src_path=base, src_se=source_se, tgt_se=target_se, output_path=str(output), message='@MyShell')
