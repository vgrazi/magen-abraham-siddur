# Builds the Android debug APK locally and (optionally) installs + launches it on a USB-connected phone.
# Usage:  .\build-android.ps1              # full build, install, launch
#         .\build-android.ps1 -SkipMaven   # reuse the generated Gradle project (Java code unchanged)
#         .\build-android.ps1 -NoInstall   # build only
param(
    [switch]$SkipMaven,
    [switch]$NoInstall
)
$ErrorActionPreference = 'Stop'

$root       = $PSScriptRoot
$gradleDir  = Join-Path $root 'android\target\magen-abraham-siddur-android-1.0-SNAPSHOT-android-source'
$jdk21      = 'C:\Program Files\Java\jdk-21'
$sdk        = 'C:\Users\vgraz\AppData\Local\Android\Sdk'
$adb        = Join-Path $sdk 'platform-tools\adb.exe'
$appId      = 'org.siddur.smart'
# Java's own truststore rejects HTTPS on this machine; the Windows store works.
$trust      = '-Djavax.net.ssl.trustStoreType=Windows-ROOT'

# 1. Generate the Android Gradle project from the Codename One sources.
if (-not $SkipMaven) {
    Push-Location $root
    try {
        mvn package "-Dcodename1.platform=android" "-Dcodename1.buildTarget=android-source" "-Dopen=false"
        if ($LASTEXITCODE -ne 0) { throw "Maven build failed ($LASTEXITCODE)" }
    } finally { Pop-Location }
}

# 2. Build the APK with Gradle on JDK 21 (generated gradle.properties pins a JDK Gradle 8.13 can't run on).
$env:ANDROID_HOME = $sdk
$env:JAVA_HOME    = $jdk21
$env:GRADLE_OPTS  = $trust
Push-Location $gradleDir
try {
    .\gradlew.bat assembleDebug "-Dorg.gradle.java.home=$jdk21" "-Dorg.gradle.jvmargs=-Xmx4096m -Dfile.encoding=UTF-8 $trust"
    if ($LASTEXITCODE -ne 0) { throw "Gradle build failed ($LASTEXITCODE)" }
} finally { Pop-Location }

$apk = Join-Path $gradleDir 'app\build\outputs\apk\debug\app-debug.apk'
Write-Host "APK: $apk" -ForegroundColor Green
if ($NoInstall) { return }

# 3. Install and launch on the connected phone.
$devices = & $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\sdevice$' }
if (-not $devices) {
    throw "No authorized device found. Plug in the phone, enable USB debugging, and accept the 'Allow USB debugging' prompt. (adb devices shows 'unauthorized' until you do.)"
}
& $adb install -r $apk
if ($LASTEXITCODE -ne 0) { throw "adb install failed ($LASTEXITCODE)" }
& $adb shell monkey -p $appId -c android.intent.category.LAUNCHER 1 | Out-Null
Write-Host "Launched $appId" -ForegroundColor Green
