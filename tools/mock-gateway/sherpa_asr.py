#!/usr/bin/env python3
"""Optional sherpa-onnx SenseVoice Chinese ASR wrapper for the voice gateway."""
from __future__ import annotations


class SenseVoiceAsr:
    def __init__(self, model_dir: str, num_threads: int = 2, language: str = "zh"):
        import os
        import threading
        import sherpa_onnx

        self._lock = threading.Lock()
        self.model_dir = model_dir
        self.language = language or "zh"
        model_candidates = [
            os.path.join(model_dir, "model.int8.onnx"),
            os.path.join(model_dir, "model.onnx"),
        ]
        model_path = next((p for p in model_candidates if os.path.exists(p)), None)
        if not model_path:
            raise FileNotFoundError("SenseVoice model not found in %s" % model_dir)
        tokens = os.path.join(model_dir, "tokens.txt")
        if not os.path.exists(tokens):
            raise FileNotFoundError("SenseVoice tokens.txt not found in %s" % model_dir)
        self.recognizer = sherpa_onnx.OfflineRecognizer.from_sense_voice(
            model=model_path,
            tokens=tokens,
            num_threads=max(1, int(num_threads)),
            use_itn=True,
            language=self.language,
            debug=False,
        )
        self.model_path = model_path

    def transcribe(self, pcm16k: bytes):
        """Return (text, engine). Input: 16 kHz mono PCM16 bytes."""
        import numpy as np

        samples = np.frombuffer(pcm16k, dtype=np.int16).astype(np.float32) / 32768.0
        with self._lock:
            stream = self.recognizer.create_stream()
            stream.accept_waveform(16000, samples)
            self.recognizer.decode_stream(stream)
            text = stream.result.text.strip()
        return text, "sensevoice"
