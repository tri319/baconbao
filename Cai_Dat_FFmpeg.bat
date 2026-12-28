@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

echo [DieuKhienTuXa] Kiem tra va cai dat FFmpeg (khong day file lon len GitHub)...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0sidecar-webrtc\cai_dat_ffmpeg.ps1" %*
set "RC=%ERRORLEVEL%"
if not "%RC%"=="0" (
    echo [LOI] Khong the cai dat FFmpeg ^(ma loi %RC%^).
    echo Ban van co the dung binh thuong che do WebSocket JPEG 8x6 Dirty-Tile.
)
pause
exit /b %RC%
