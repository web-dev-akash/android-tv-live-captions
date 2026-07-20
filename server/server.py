import base64
import os
import tempfile

import uvicorn
from fastapi import FastAPI, HTTPException
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel

app = FastAPI(title="Local STT Server")
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["*"],
    allow_headers=["*"],
)

_model = None


def get_model():
    global _model
    if _model is None:
        print("Loading Whisper model (first request only)…")
        from faster_whisper import WhisperModel
        # 'base' is fast and good enough for testing; swap for 'small' or 'medium' for better accuracy
        _model = WhisperModel("base", device="cpu", compute_type="int8")
        print("Model loaded.")
    return _model


class TranscribeRequest(BaseModel):
    audio: str      # base64-encoded FLAC bytes
    language: str = "hi"


class TranscribeResponse(BaseModel):
    transcript: str


@app.get("/health")
def health():
    return {"status": "ok"}


@app.post("/transcribe", response_model=TranscribeResponse)
def transcribe(req: TranscribeRequest):
    try:
        audio_bytes = base64.b64decode(req.audio)
    except Exception:
        raise HTTPException(status_code=400, detail="Invalid base64 audio")

    with tempfile.NamedTemporaryFile(suffix=".flac", delete=False) as f:
        f.write(audio_bytes)
        tmp_path = f.name

    try:
        model = get_model()
        # Pass language only if not English (None = auto-detect, which is fine for English)
        lang = req.language if req.language else None
        segments, info = model.transcribe(tmp_path, language=lang, beam_size=5)
        transcript = " ".join(seg.text.strip() for seg in segments).strip()
        print(f"[{info.language}] {transcript!r}")
        return TranscribeResponse(transcript=transcript)
    except Exception as e:
        raise HTTPException(status_code=500, detail=str(e))
    finally:
        os.unlink(tmp_path)


if __name__ == "__main__":
    uvicorn.run(app, host="0.0.0.0", port=8000, reload=False)
