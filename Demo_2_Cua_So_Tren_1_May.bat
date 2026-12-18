@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

if not exist "target\classes\com\deskanywhere\DeskAnywhereApp.class" (
    call Chay_DeskAnywhere.bat
    exit /b 0
)

if not exist "target\classes\mobile\index.html" (
    if not exist "target\classes\mobile" mkdir "target\classes\mobile"
    copy /y "src\main\resources\mobile\index.html" "target\classes\mobile\index.html" >nul
)

echo [DeskAnywhere] Dang mo 2 cua so doc lap (1 May chu cong 9500 + Mobile 8080, va 1 May dieu khien)...
start "" javaw -Dfile.encoding=UTF-8 -cp "target\classes;lib\*" com.deskanywhere.DeskAnywhereApp --autostart-host 9500
timeout /t 1 /nobreak >nul
start "" javaw -Dfile.encoding=UTF-8 -cp "target\classes;lib\*" com.deskanywhere.DeskAnywhereApp
exit /b 0
