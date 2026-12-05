# Build kwifi Android Release APK (ultra-low-memory native Android build).
#
# Usage:
#   powershell -ExecutionPolicy Bypass -File android\build.ps1
#   ... -SkipTests          skip unit tests
#   ... -NoArchive          skip builds\<timestamp>-<version>\ archive
#   ... -UseGradleProxy     use ~/.gradle/gradle.properties proxy instead of bypassing it

param(
  [switch]$SkipTests,
  [switch]$NoArchive,
  [switch]$UseGradleProxy,
  [string]$ArchiveRoot = ''
)

$ErrorActionPreference = 'Stop'
$androidDir = $PSScriptRoot
$root = Split-Path $androidDir -Parent

$vf = Join-Path $root 'VERSION'
$displayVersion = if (Test-Path $vf) { (Get-Content $vf -Raw).Trim() } else { '1.1.0' }

if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
  if (Test-Path 'D:\toolchains\jdk17\bin\java.exe') {
    $env:JAVA_HOME = 'D:\toolchains\jdk17'
  }
}
if (-not $env:ANDROID_HOME -or -not (Test-Path $env:ANDROID_HOME)) {
  if (Test-Path 'D:\toolchains\android-sdk') {
    $env:ANDROID_HOME = 'D:\toolchains\android-sdk'
  }
}
if (-not $env:ANDROID_HOME -or -not (Test-Path $env:ANDROID_HOME)) {
  throw 'ANDROID_HOME not found. Set ANDROID_HOME or install SDK at D:\toolchains\android-sdk'
}

$localProps = Join-Path $androidDir 'local.properties'
if (-not (Test-Path $localProps)) {
  $escapedSdk = $env:ANDROID_HOME.Replace('\', '\\').Replace(':', '\:')
  "sdk.dir=$escapedSdk" | Set-Content $localProps -Encoding ASCII
}

$gradlew = Join-Path $androidDir 'gradlew.bat'
if (-not (Test-Path $gradlew)) {
  throw "gradlew.bat not found at $gradlew"
}

$gradleArgs = @()
if (-not $UseGradleProxy) {
  $gradleArgs += @('-Dhttp.proxyHost=', '-Dhttps.proxyHost=', '-Dhttp.proxyPort=', '-Dhttps.proxyPort=')
}
if (-not $SkipTests) {
  $gradleArgs += 'testReleaseUnitTest'
}
$gradleArgs += 'assembleRelease'

Write-Host "==> Building kwifi Android ($displayVersion)"
Write-Host "    JAVA_HOME    : $($env:JAVA_HOME)"
Write-Host "    ANDROID_HOME : $($env:ANDROID_HOME)"

Push-Location $androidDir
try {
  & $gradlew @gradleArgs
  if ($LASTEXITCODE -ne 0) {
    throw "Gradle build failed (exit $LASTEXITCODE)"
  }
} finally {
  Pop-Location
}

$apkOut = Join-Path $androidDir 'app\build\outputs\apk\release\app-release.apk'
if (-not (Test-Path $apkOut)) {
  $apkUnsigned = Join-Path $androidDir 'app\build\outputs\apk\release\app-release-unsigned.apk'
  if (Test-Path $apkUnsigned) {
    $apkOut = $apkUnsigned
  } else {
    throw "Release APK was not produced under $androidDir\app\build\outputs\apk\release\"
  }
}

$namedApk = Join-Path $androidDir "kwifi-$displayVersion.apk"
Copy-Item $apkOut $namedApk -Force

$hash = (Get-FileHash $namedApk -Algorithm SHA256).Hash.ToLower()
$size = (Get-Item $namedApk).Length

if (-not $NoArchive) {
  if (-not $ArchiveRoot) { $ArchiveRoot = Join-Path $root 'builds' }
  $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
  $dir = Join-Path $ArchiveRoot "$stamp-$displayVersion-android"
  New-Item -ItemType Directory -Force -Path $dir | Out-Null
  $archived = Join-Path $dir "kwifi-$displayVersion.apk"
  Copy-Item $namedApk $archived -Force

  $commit = ''
  try { $commit = (& git -C $root rev-parse --short HEAD 2>$null) } catch {}
  if (-not $commit) { $commit = '(no git)' }

  @(
    "version : $displayVersion",
    "target  : android",
    "built   : $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')",
    "commit  : $commit",
    "size    : $size bytes",
    "sha256  : $hash"
  ) | Set-Content (Join-Path $dir 'build.txt') -Encoding UTF8
  Write-Host "==> Archived APK: $archived"
}

Write-Host "==> APK ready: $namedApk ($([math]::Round($size / 1KB)) KB, sha256=$hash)"
