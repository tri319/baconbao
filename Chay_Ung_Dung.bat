@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

if not exist "target\classes\com\dieukhientuxa\UngDungChinh.class" (
    echo [DieuKhienTuXa] Dang bien dich ma nguon Java SE + SQL 3NF + Mobile QR...
    if not exist "target\classes\didong" mkdir "target\classes\didong"
    copy /y "src\main\resources\didong\giaodien_didong.html" "target\classes\didong\giaodien_didong.html" >nul
    dir /s /b src\main\java\*.java > target\sources.txt
    javac -encoding UTF-8 --release 22 -cp "lib\*" -d target\classes @target\sources.txt
    if errorlevel 1 (
        echo [LOI] Bien dich that bai. Vui long kiem tra JDK 21+.
        pause
        exit /b 1
    )
)

if not exist "target\classes\didong" mkdir "target\classes\didong"
copy /y "src\main\resources\didong\giaodien_didong.html" "target\classes\didong\giaodien_didong.html" >nul

start "" javaw --enable-native-access=ALL-UNNAMED -Dfile.encoding=UTF-8 -Djava.net.preferIPv4Stack=true -cp "target\classes;lib\*" com.dieukhientuxa.UngDungChinh
exit /b 0
