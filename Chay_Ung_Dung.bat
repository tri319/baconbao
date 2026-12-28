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
    echo [DieuKhienTuXa] Dang bien dich ma nguon Java SE ^(tuong thich JDK 21 va JDK 22+^)...
    if not exist "target\classes\didong" mkdir "target\classes\didong"
    copy /y "src\main\resources\didong\giaodien_didong.html" "target\classes\didong\giaodien_didong.html" >nul
    powershell -NoProfile -Command "$files = Get-ChildItem -LiteralPath 'src\main\java' -Recurse -Filter '*.java' | ForEach-Object { '\"' + ($_.FullName -replace '\\', '/') + '\"' }; [System.IO.File]::WriteAllLines((Join-Path (Get-Location).ProviderPath 'target\sources.txt'), $files, [System.Text.UTF8Encoding]::new($false))"
    if errorlevel 1 (
        echo [LOI] Khong the tao danh sach ma nguon target\sources.txt.
        pause
        exit /b 1
    )
    javac -encoding UTF-8 --release 21 -cp "lib\*" -d target\classes "@target\sources.txt"
    if errorlevel 1 (
        echo [LOI] Bien dich that bai. Vui long kiem tra JDK 21 hoac JDK 22+.
        pause
        exit /b 1
    )
)

if not exist "target\classes\didong" mkdir "target\classes\didong"
copy /y "src\main\resources\didong\giaodien_didong.html" "target\classes\didong\giaodien_didong.html" >nul

start "" javaw %PREVIEW_FLAG% --enable-native-access=ALL-UNNAMED -Dfile.encoding=UTF-8 -Djava.net.preferIPv4Stack=true -cp "target\classes;lib\*" com.dieukhientuxa.UngDungChinh
exit /b 0
