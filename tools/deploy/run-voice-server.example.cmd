@echo off
rem WatchAgent voice gateway on PCSERVER 10.13.24.1 (voice-only; control plane stays local).
rem .env holds VOICE_AGENT_API_KEY (never committed).
cd /d C:\Users\PCserver\watch-gateway
set PYTHONIOENCODING=utf-8
set PYTHONUNBUFFERED=1
for /f "usebackq tokens=1,* delims==" %%A in (".env") do set "%%A=%%B"
"C:\Users\PCserver\AppData\Local\Python\pythoncore-3.14-64\python.exe" -u "C:\Users\PCserver\watch-gateway\tools\mock-gateway\server.py" --host 0.0.0.0 --port 8766 --voice-mode tts --sherpa-asr-model "C:\Users\PCserver\watch-gateway\models\sensevoice" --tts-backend sherpa --sherpa-tts-model "C:\Users\PCserver\watch-gateway\models\xiao_ya" --voice-agent --tls-cert "C:\Users\PCserver\watch-gateway\agent-cert.pem" --tls-key "C:\Users\PCserver\watch-gateway\agent-key.pem" --auth-token-file "C:\Users\PCserver\watch-gateway\auth-token.txt" --hub-url wss://39.108.93.52:10021 --hub-channel voice >> "C:\Users\PCserver\watch-gateway\logs\voice.log" 2>&1
