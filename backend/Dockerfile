# Upstream OpenVoice requires PyAV 10, which builds against Debian 12 FFmpeg 5.
# This is a single-user CPU image; terminate HTTPS at a trusted reverse proxy.
FROM python:3.9-slim-bookworm

RUN apt-get update && apt-get install -y --no-install-recommends \
    git ca-certificates build-essential pkg-config ffmpeg libsndfile1 \
    libavformat-dev libavcodec-dev libavdevice-dev libavutil-dev \
    libavfilter-dev libswscale-dev libswresample-dev \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY requirements-api.txt /app/requirements-api.txt
RUN pip install --no-cache-dir --upgrade pip 'setuptools<81' wheel \
    && pip install --no-cache-dir 'Cython<3' 'typing-extensions>=4.8' \
    && pip install --no-cache-dir av==10.0.0 --no-build-isolation \
    && pip install --no-cache-dir torch==2.1.2 torchaudio==2.1.2 --index-url https://download.pytorch.org/whl/cpu \
    && pip install --no-cache-dir \
       'git+https://github.com/myshell-ai/OpenVoice.git@74a1d147b17a8c3092dd5430504bd83ef6c7eb23' \
       'git+https://github.com/myshell-ai/MeloTTS.git@209145371cff8fc3bd60d7be902ea69cbdb7965a' \
       -r /app/requirements-api.txt \
    && python -m unidic download \
    && python -m nltk.downloader -d /opt/nltk_data averaged_perceptron_tagger_eng punkt_tab cmudict \
    && pip check \
    && python -c 'import pkg_resources; from openvoice import se_extractor; from melo.api import TTS'
COPY app /app/app
RUN useradd -m -u 10001 studio && mkdir -p /data /models && chown studio:studio /data /models
ENV NLTK_DATA=/opt/nltk_data OPENVOICE_DATA=/data OPENVOICE_CHECKPOINTS=/models
USER studio
EXPOSE 8000
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000", "--workers", "1"]
