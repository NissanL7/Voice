"""Contract test for adapter wiring with stand-in modules; no ML inference."""
import sys
from types import ModuleType, SimpleNamespace
from pathlib import Path
from app.engine import OpenVoiceEngine

def test_official_v2_call_sequence(tmp_path, monkeypatch):
    calls = []
    checkpoints = tmp_path / 'checkpoints_v2'
    ses = checkpoints / 'base_speakers' / 'ses'
    ses.mkdir(parents=True)
    (ses / 'en-us.pth').write_bytes(b'placeholder')
    torch = ModuleType('torch')
    torch.load = lambda path, map_location: (calls.append(('source', Path(path).name, map_location)) or 'source-embedding')
    openvoice = ModuleType('openvoice')
    def get_se(reference, converter, target_dir, vad):
        calls.append(('target', Path(reference).name, vad)); return 'target-embedding', 'name'
    openvoice.se_extractor = SimpleNamespace(get_se=get_se)
    melo = ModuleType('melo'); api = ModuleType('melo.api')
    class FakeTTS:
        def __init__(self, language, device):
            calls.append(('init', language, device)); self.hps = SimpleNamespace(data=SimpleNamespace(spk2id={'EN-US': 4}))
        def tts_to_file(self, text, speaker, output, speed, quiet):
            calls.append(('tts', text, speaker, speed, quiet)); Path(output).write_bytes(b'base')
    api.TTS = FakeTTS
    for name, module in [('torch', torch), ('openvoice', openvoice), ('melo', melo), ('melo.api', api)]: monkeypatch.setitem(sys.modules, name, module)
    class Converter:
        def convert(self, **kwargs):
            calls.append(('convert', kwargs['src_se'], kwargs['tgt_se'], kwargs['message']))
            assert Path(kwargs['audio_src_path']).read_bytes() == b'base'
            Path(kwargs['output_path']).write_bytes(b'converted')
    engine = OpenVoiceEngine(checkpoints); engine.converter = Converter(); engine.device = 'cpu'
    ref = tmp_path / 'reference.wav'; ref.write_bytes(b'reference')
    for i in range(2):
        output = tmp_path / f'out{i}.wav'; engine.generate('hello', 'EN', 1.2, ref, output)
        assert output.read_bytes() == b'converted'
    assert calls.count(('init', 'EN', 'cpu')) == 1
    assert ('target', 'reference.wav', True) in calls
    assert ('source', 'en-us.pth', 'cpu') in calls
    assert ('tts', 'hello', 4, 1.2, True) in calls
    assert ('convert', 'source-embedding', 'target-embedding', '@MyShell') in calls
    assert not list(tmp_path.glob('openvoice-*'))
