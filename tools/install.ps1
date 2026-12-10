param(
    [string]$TvHost = '192.168.100.145:5555',
    [switch]$SetAsHome
)
$ErrorActionPreference = 'Stop'
$Root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$Apk = Join-Path $Root 'app\build\outputs\apk\release\app-release.apk'
if (-not (Test-Path $Apk)) { throw "APK nao encontrado em $Apk. Rode tools\docker-build.ps1 primeiro." }

adb connect $TvHost | Out-Null
adb -s $TvHost shell "pm trim-caches 4G" | Out-Null
Write-Host "Instalando WiHub em $TvHost..."
adb -s $TvHost install -r $Apk
if ($LASTEXITCODE -ne 0) { throw 'Falha ao instalar WiHub.' }

if ($SetAsHome) {
    Write-Host "Definindo WiHub como tela inicial padrao..."
    adb -s $TvHost shell "cmd package set-home-activity --user 0 com.wihub.tv/.MainActivity"
}

Write-Host "Abrindo WiHub..."
adb -s $TvHost shell "am start -W -n com.wihub.tv/.MainActivity"
