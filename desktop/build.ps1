param(
    [string]$Python = "python"
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root
$libs = Join-Path $root "libs"

if (-not (Test-Path (Join-Path $libs "PyInstaller"))) {
    & $Python -m pip install --disable-pip-version-check --no-warn-script-location --no-cache-dir --target $libs -r (Join-Path $root "requirements.txt")
    if ($LASTEXITCODE -ne 0) { throw "依赖安装失败" }
}

$env:PYTHONPATH = $libs
$pyiArgs = @(
    "--noconfirm",
    "--clean",
    "--onefile",
    "--windowed",
    "--name", "NetEaseDynamicAvatar",
    "--icon", (Join-Path $root "icon.ico"),
    "--version-file", (Join-Path $root "version_info.txt"),
    "--paths", $libs,
    "--add-data", ((Join-Path $root "ui.html") + ";."),
    "--hidden-import", "webview.platforms.winforms",
    "--hidden-import", "webview.platforms.edgechromium",
    "--hidden-import", "clr",
    "--hidden-import", "clr_loader",
    "--hidden-import", "qrcode.image.pil",
    "--hidden-import", "PIL._webp",
    (Join-Path $root "app.py")
)
& $Python -m PyInstaller @pyiArgs
if ($LASTEXITCODE -ne 0) { throw "打包失败" }
Write-Host "Build finished: $(Join-Path $root 'dist\NetEaseDynamicAvatar.exe')"
