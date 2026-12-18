@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

:: Kiểm tra quyền Administrator, nếu chưa có thì tự động bật hộp thoại xin quyền UAC
net session >nul 2>&1
if %errorlevel% neq 0 (
    echo [DieuKhienTuXa] Dang xin quyen Administrator de mo cong Windows Firewall...
    powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
    exit /b 0
)

echo =====================================================================
echo   DIEU KHIEN TU XA - MO CONG KET NOI TREN WINDOWS DEFENDER FIREWALL
echo =====================================================================

:: Xóa rule cũ (nếu có) để cập nhật sạch sẽ
netsh advfirewall firewall delete rule name="DieuKhienTuXa TCP Control 9500" >nul 2>&1
netsh advfirewall firewall delete rule name="DieuKhienTuXa UDP Discovery 9502" >nul 2>&1
netsh advfirewall firewall delete rule name="DieuKhienTuXa Mobile Web 8080" >nul 2>&1
netsh advfirewall firewall delete rule name="DieuKhienTuXa Java EXE" >nul 2>&1
netsh advfirewall firewall delete rule name="DieuKhienTuXa Javaw EXE" >nul 2>&1

:: 1. Mở cổng TCP 9500 (Điều khiển chuột, phím, chat, truyền tệp)
netsh advfirewall firewall add rule name="DieuKhienTuXa TCP Control 9500" dir=in action=allow protocol=TCP localport=9500 profile=any >nul
echo [OK] Da mo cong TCP 9500  (Dieu khien may tinh va Truyen tep)

:: 2. Mở cổng UDP 9502 (Tìm máy tính quanh đây trong mạng LAN/Wi-Fi)
netsh advfirewall firewall add rule name="DieuKhienTuXa UDP Discovery 9502" dir=in action=allow protocol=UDP localport=9502 profile=any >nul
echo [OK] Da mo cong UDP 9502  (Quet may tinh quanh day)

:: 3. Mở cổng TCP 8080 (Quét mã QR điều khiển từ Điện thoại)
netsh advfirewall firewall add rule name="DieuKhienTuXa Mobile Web 8080" dir=in action=allow protocol=TCP localport=8080 profile=any >nul
echo [OK] Da mo cong TCP 8080  (Dieu khien tu Dien thoai Web/WebSocket)

:: 4. Tìm đúng thư mục cài đặt JDK thật (java.home) và cấp quyền nhận luồng hình ảnh UDP
for /f "usebackq delims=" %%h in (`powershell -NoProfile -Command "$m = (java -XshowSettings:properties -version 2>&1 | Select-String 'java\.home\s*=\s*(.+)'); if ($m) { $m.Matches[0].Groups[1].Value.Trim() }"`) do (
    if exist "%%h\bin\java.exe" (
        netsh advfirewall firewall add rule name="DieuKhienTuXa Java EXE" dir=in action=allow program="%%h\bin\java.exe" profile=any >nul
    )
    if exist "%%h\bin\javaw.exe" (
        netsh advfirewall firewall add rule name="DieuKhienTuXa Javaw EXE" dir=in action=allow program="%%h\bin\javaw.exe" profile=any >nul
    )
    echo [OK] Da cap quyen mang cho JDK tai: %%h\bin
)

echo =====================================================================
echo   HOAN TAT! May tinh nay da mo san cong 9500, 9502, 8080.
echo =====================================================================
pause
