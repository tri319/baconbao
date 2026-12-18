@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

if not exist "target\classes\com\deskanywhere\DeskAnywhereApp.class" (
    echo [DeskAnywhere] Dang bien dich ma nguon Java SE...
    if not exist "target\classes" mkdir "target\classes"
    dir /s /b src\main\java\*.java > target\sources.txt
    javac -encoding UTF-8 --release 21 -d target\classes @target\sources.txt
    if errorlevel 1 (
        echo [LOI] Bien dich that bai. Vui long kiem tra JDK 21+.
        pause
        exit /b 1
    )
)

echo [DeskAnywhere] Dang mo 2 cua so doc lap (1 May chu cong 9500 + 1 May dieu khien) de Demo...
start "" javaw -Dfile.encoding=UTF-8 -cp "target\classes" com.deskanywhere.DeskAnywhereApp --autostart-host 9500
timeout /t 1 /nobreak >nul
start "" javaw -Dfile.encoding=UTF-8 -cp "target\classes" com.deskanywhere.DeskAnywhereApp
exit /b 0
