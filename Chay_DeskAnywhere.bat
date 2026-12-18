@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

if not exist "target\classes\com\deskanywhere\DeskAnywhereApp.class" (
    echo [DeskAnywhere] Dang bien dich ma nguon Java SE + SQL 3NF + Mobile QR...
    if not exist "target\classes\mobile" mkdir "target\classes\mobile"
    copy /y "src\main\resources\mobile\index.html" "target\classes\mobile\index.html" >nul
    dir /s /b src\main\java\*.java > target\sources.txt
    javac -encoding UTF-8 --release 21 -cp "lib\*" -d target\classes @target\sources.txt
    if errorlevel 1 (
        echo [LOI] Bien dich that bai. Vui long kiem tra JDK 21+.
        pause
        exit /b 1
    )
)

if not exist "target\classes\mobile\index.html" (
    if not exist "target\classes\mobile" mkdir "target\classes\mobile"
    copy /y "src\main\resources\mobile\index.html" "target\classes\mobile\index.html" >nul
)

start "" javaw -Dfile.encoding=UTF-8 -cp "target\classes;lib\*" com.deskanywhere.DeskAnywhereApp
exit /b 0
