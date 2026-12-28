param(
    [switch]$CheckOnly,
    [switch]$ForceDownload
)

$ErrorActionPreference = "Stop"
$SidecarDir = $PSScriptRoot
$LocalFfmpeg = Join-Path $SidecarDir "ffmpeg.exe"
$OfficialUrl = "https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.zip"

function Find-ExistingFfmpeg {
    if ($env:DKTX_FFMPEG_PATH -and (Test-Path -LiteralPath $env:DKTX_FFMPEG_PATH -PathType Leaf)) {
        return $env:DKTX_FFMPEG_PATH
    }
    if (Test-Path -LiteralPath $LocalFfmpeg -PathType Leaf) {
        return $LocalFfmpeg
    }
    $cmd = Get-Command ffmpeg -ErrorAction SilentlyContinue
    if ($cmd -and $cmd.Source) {
        return $cmd.Source
    }
    $localApp = $env:LOCALAPPDATA
    $candidates = @(
        (Join-Path $localApp "Microsoft\WinGet\Links\ffmpeg.exe"),
        "C:\ffmpeg\bin\ffmpeg.exe"
    )
    foreach ($c in $candidates) {
        if ($c -and (Test-Path -LiteralPath $c -PathType Leaf)) {
            return $c
        }
    }
    $wingetPkgDir = Join-Path $localApp "Microsoft\WinGet\Packages"
    if (Test-Path -LiteralPath $wingetPkgDir) {
        $matches = Get-ChildItem -LiteralPath $wingetPkgDir -Directory -Filter "Gyan.FFmpeg*" -ErrorAction SilentlyContinue |
            ForEach-Object { Get-ChildItem -LiteralPath $_.FullName -Recurse -Filter "ffmpeg.exe" -File -ErrorAction SilentlyContinue } |
            Select-Object -First 1
        if ($matches) {
            return $matches.FullName
        }
    }
    return $null
}

if (-not $ForceDownload) {
    $found = Find-ExistingFfmpeg
    if ($found) {
        $verLine = (& $found -version 2>&1 | Select-Object -First 1)
        $sizeMb = [math]::Round((Get-Item -LiteralPath $found).Length / 1MB, 2)
        Write-Host "[OK] Da tim thay FFmpeg: $found ($sizeMb MB)"
        if ($verLine) {
            Write-Host "     $verLine"
        }
        exit 0
    }
}

if ($CheckOnly) {
    Write-Host "[THIEU] Chua tim thay FFmpeg. Chay Cai_Dat_FFmpeg.bat de cai dat tu dong."
    exit 2
}

Write-Host "=== DieuKhienTuXa: Cai dat FFmpeg cho WebRTC H.264 ==="

# 1. Uu tien WinGet (khong luu file 220 MB trong thu muc Git, main.go tu nhan dien)
$winget = Get-Command winget -ErrorAction SilentlyContinue
if ($winget -and (-not $ForceDownload)) {
    Write-Host "[1/2] Dang thu cai dat qua WinGet (Gyan.FFmpeg)..."
    & $winget.Source install --id Gyan.FFmpeg --exact --accept-source-agreements --accept-package-agreements
    $foundAfter = Find-ExistingFfmpeg
    if ($foundAfter) {
        $verLine = (& $foundAfter -version 2>&1 | Select-Object -First 1)
        Write-Host "[OK] Da cai dat FFmpeg thanh cong qua WinGet: $foundAfter"
        if ($verLine) {
            Write-Host "     $verLine"
        }
        exit 0
    }
    Write-Host "[CANH BAO] WinGet khong hoan tat, chuyen sang tai truc tiep tu gyan.dev..."
}

# 2. Du phong: tai ban Essentials chinh thuc tu gyan.dev va chi giai nen ffmpeg.exe vao sidecar-webrtc\
$tmpRoot = Join-Path ([System.IO.Path]::GetTempPath()) ("dktx_ffmpeg_" + [Guid]::NewGuid().ToString("N"))
$zipPath = Join-Path $tmpRoot "ffmpeg-essentials.zip"
$extractDir = Join-Path $tmpRoot "extracted"

try {
    New-Item -ItemType Directory -Force -Path $extractDir | Out-Null
    Write-Host "[2/2] Dang tai FFmpeg Essentials tu $OfficialUrl ..."
    $curl = Get-Command curl.exe -ErrorAction SilentlyContinue
    if ($curl) {
        & $curl.Source -fL --progress-bar -o $zipPath $OfficialUrl
        if ($LASTEXITCODE -ne 0) {
            throw "curl.exe tai that bai (ma loi $LASTEXITCODE)"
        }
    } else {
        Invoke-WebRequest -Uri $OfficialUrl -OutFile $zipPath -UseBasicParsing
    }

    Write-Host "      Dang giai nen bin\ffmpeg.exe vao sidecar-webrtc\ ..."
    Expand-Archive -LiteralPath $zipPath -DestinationPath $extractDir -Force
    $extractedExe = Get-ChildItem -LiteralPath $extractDir -Recurse -Filter "ffmpeg.exe" -File | Select-Object -First 1
    if (-not $extractedExe) {
        throw "Khong tim thay ffmpeg.exe trong goi zip da tai."
    }

    Copy-Item -LiteralPath $extractedExe.FullName -Destination $LocalFfmpeg -Force
    $verLine = (& $LocalFfmpeg -version 2>&1 | Select-Object -First 1)
    $sizeMb = [math]::Round((Get-Item -LiteralPath $LocalFfmpeg).Length / 1MB, 2)
    Write-Host "[OK] Da cai dat FFmpeg tai: $LocalFfmpeg ($sizeMb MB)"
    if ($verLine) {
        Write-Host "     $verLine"
    }
    Write-Host "     (Luu y: sidecar-webrtc/ffmpeg.exe nam trong .gitignore, khong bi day len GitHub.)"
} finally {
    if (Test-Path -LiteralPath $tmpRoot) {
        Remove-Item -LiteralPath $tmpRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}
