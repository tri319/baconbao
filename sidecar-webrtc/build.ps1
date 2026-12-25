$ErrorActionPreference = "Stop"
Push-Location $PSScriptRoot
$goCmd = Get-Command go -ErrorAction SilentlyContinue
$goExe = if ($goCmd) { $goCmd.Source } elseif (Test-Path "C:\Program Files\Go\bin\go.exe") { "C:\Program Files\Go\bin\go.exe" } else { throw "Không tìm thấy Go (cài bằng: winget install GoLang.Go)" }

$env:CGO_ENABLED = "0"
$env:GOOS = "windows"
$env:GOARCH = "amd64"

Write-Host "=== Resolving Go modules (pion/webrtc v4) ==="
& $goExe mod tidy
if ($LASTEXITCODE -ne 0) { Pop-Location; throw "go mod tidy thất bại" }

Write-Host "=== Building dieukhientuxa-webrtc.exe ==="
& $goExe build -trimpath -ldflags "-s -w" -o "dieukhientuxa-webrtc.exe" .
if ($LASTEXITCODE -ne 0) { Pop-Location; throw "go build thất bại" }

$size = (Get-Item "dieukhientuxa-webrtc.exe").Length
Write-Host "SIDECAR_BUILD_OK: dieukhientuxa-webrtc.exe ($size bytes)"
Pop-Location
