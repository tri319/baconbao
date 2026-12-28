@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

set "PREVIEW_FLAG="
for /f "tokens=3" %%v in ('java -version 2^>^&1 ^| findstr /i "version"') do (
    set "JVER=%%~v"
)
if defined JVER (
    for /f "tokens=1 delims=." %%m in ("%JVER%") do (
        if "%%m"=="21" set "PREVIEW_FLAG=--enable-preview"
    )
)

if not exist "target\classes\com\dieukhientuxa\UngDungChinh.class" (
    call Chay_Ung_Dung.bat
    exit /b 0
)

if not exist "target\classes\didong" mkdir "target\classes\didong"
copy /y "src\main\resources\didong\giaodien_didong.html" "target\classes\didong\giaodien_didong.html" >nul

echo [DieuKhienTuXa] Dang mo 2 cua so doc lap (1 May chu cong 9500 + Mobile 8080, va 1 May dieu khien)...
start "" javaw %PREVIEW_FLAG% --enable-native-access=ALL-UNNAMED -Dfile.encoding=UTF-8 -Djava.net.preferIPv4Stack=true -cp "target\classes;lib\*" com.dieukhientuxa.UngDungChinh --autostart-host 9500
timeout /t 1 /nobreak >nul
start "" javaw %PREVIEW_FLAG% --enable-native-access=ALL-UNNAMED -Dfile.encoding=UTF-8 -Djava.net.preferIPv4Stack=true -cp "target\classes;lib\*" com.dieukhientuxa.UngDungChinh
exit /b 0
