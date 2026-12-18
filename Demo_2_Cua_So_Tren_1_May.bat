@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

if not exist "target\classes\com\dieukhientuxa\UngDungChinh.class" (
    call Chay_Ung_Dung.bat
    exit /b 0
)

if not exist "target\classes\didong" mkdir "target\classes\didong"
copy /y "src\main\resources\didong\giaodien_didong.html" "target\classes\didong\giaodien_didong.html" >nul

echo [DieuKhienTuXa] Dang mo 2 cua so doc lap (1 May chu cong 9500 + Mobile 8080, va 1 May dieu khien)...
start "" javaw --enable-native-access=ALL-UNNAMED -Dfile.encoding=UTF-8 -Djava.net.preferIPv4Stack=true -cp "target\classes;lib\*" com.dieukhientuxa.UngDungChinh --autostart-host 9500
timeout /t 1 /nobreak >nul
start "" javaw --enable-native-access=ALL-UNNAMED -Dfile.encoding=UTF-8 -Djava.net.preferIPv4Stack=true -cp "target\classes;lib\*" com.dieukhientuxa.UngDungChinh
exit /b 0
