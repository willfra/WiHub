param(
    [string[]]$Tasks = @('testReleaseUnitTest', 'assembleRelease')
)
$ErrorActionPreference = 'Stop'
$Root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$Image = if ($env:IMAGE) { $env:IMAGE } else { 'ghcr.io/cirruslabs/android-sdk:34' }
$Volume = if ($env:GRADLE_VOLUME) { $env:GRADLE_VOLUME } else { 'cleanyourtv-gradle' }
$KeyDir = if ($env:KEY_DIR) { $env:KEY_DIR } else { '/gradle/.android' }

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    throw 'Docker nao encontrado no PATH.'
}

$TaskArgs = (($Tasks | ForEach-Object { $_ -split ',' } | Where-Object { $_ -ne '' }) -join ' ')
$BuildCmd = @"
set -e
export GRADLE_USER_HOME=/gradle
mkdir -p /gradle/wihub-work/app
cp -a /repo/build.gradle.kts /repo/settings.gradle.kts /repo/gradle.properties /repo/gradlew /repo/gradle /gradle/wihub-work/
rm -rf /gradle/wihub-work/app/src
cp -a /repo/app/build.gradle.kts /repo/app/proguard-rules.pro /repo/app/src /gradle/wihub-work/app/
cd /gradle/wihub-work
sh ./gradlew --no-daemon --offline --max-workers=1 --console=plain '-Dorg.gradle.jvmargs=-Xmx2048m -XX:MaxMetaspaceSize=512m' $TaskArgs
mkdir -p /repo/app/build/outputs/apk
cp -a /gradle/wihub-work/app/build/outputs/apk/. /repo/app/build/outputs/apk/
"@

$BuildCmdUnix = $BuildCmd -replace "`r`n", "`n"

docker run --rm --platform linux/amd64 `
    -v "${Root}:/repo" `
    -v "${Volume}:/gradle" `
    -w "/tmp" `
    -e "ANDROID_USER_HOME=$KeyDir" `
    -e "GRADLE_USER_HOME=/gradle" `
    $Image sh -c $BuildCmdUnix

if ($LASTEXITCODE -ne 0) { throw 'Gradle build failed' }

Get-ChildItem -LiteralPath (Join-Path $Root "app\build\outputs\apk") -Recurse -Filter *.apk -ErrorAction SilentlyContinue |
    ForEach-Object { Write-Host "APK: $($_.FullName.Substring($Root.Length + 1)) ($([math]::Round($_.Length / 1MB, 2)) MB / $($_.Length) B)" }
