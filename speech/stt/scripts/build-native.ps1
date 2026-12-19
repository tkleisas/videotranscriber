# Builds transcribe.cpp (if needed) and the Cohere/VAD JNI wrapper for Windows x64.
#   powershell -ExecutionPolicy Bypass -File scripts\build-native.ps1
# Requires: CMake, Visual Studio 2022 Build Tools (MSVC), a JDK (JAVA_HOME or javac on PATH).
# transcribe.cpp source: TRANSCRIBE_CPP_DIR env, a cached checkout, or cloned at the pinned commit.
param(
    [string]$Mode = "desktop"
)

$ErrorActionPreference = "Stop"

if ($Mode -ne "desktop") {
    throw "build-native.ps1 supports only the desktop mode on Windows (use build-native.sh on Linux for Android)."
}

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ModuleDir = Split-Path -Parent $ScriptDir
$RepoRoot = Split-Path -Parent (Split-Path -Parent $ModuleDir)
$CacheDir = Join-Path $RepoRoot ".cache"
$TranscribeCommit = "fcdf11ce393741db1bf7a84c9d3b6d74c6684866"

$TranscribeSrc = $null
if ($env:TRANSCRIBE_CPP_DIR -and (Test-Path $env:TRANSCRIBE_CPP_DIR)) {
    $TranscribeSrc = (Resolve-Path $env:TRANSCRIBE_CPP_DIR).Path
} elseif (Test-Path (Join-Path $CacheDir "transcribe.cpp")) {
    $TranscribeSrc = (Join-Path $CacheDir "transcribe.cpp")
} elseif (Test-Path (Join-Path (Split-Path -Parent $RepoRoot) "LocalSpeechRecognition\engines\transcribe.cpp")) {
    $TranscribeSrc = (Join-Path (Split-Path -Parent $RepoRoot) "LocalSpeechRecognition\engines\transcribe.cpp")
} else {
    New-Item -ItemType Directory -Force -Path $CacheDir | Out-Null
    git clone --filter=blob:none --no-checkout https://github.com/handy-computer/transcribe.cpp.git (Join-Path $CacheDir "transcribe.cpp")
    if ($LASTEXITCODE -ne 0) { throw "git clone failed" }
    git -C (Join-Path $CacheDir "transcribe.cpp") checkout $TranscribeCommit
    if ($LASTEXITCODE -ne 0) { throw "git checkout failed" }
    $TranscribeSrc = (Join-Path $CacheDir "transcribe.cpp")
}
$TranscribeInclude = Join-Path $TranscribeSrc "include"

$JavaHome = $env:JAVA_HOME
if (-not $JavaHome -or -not (Test-Path (Join-Path $JavaHome "include"))) {
    $javac = Get-Command javac -ErrorAction SilentlyContinue
    if (-not $javac) { throw "JDK headers not found: set JAVA_HOME to a JDK." }
    $JavaHome = Split-Path -Parent (Split-Path -Parent $javac.Source)
}

Write-Host "Building transcribe.cpp static library (Release, x64)..."
$TranscribeBuild = Join-Path $CacheDir "windows-transcribe"
$hasArchive = (Test-Path (Join-Path $TranscribeBuild "src\Release\transcribe.lib")) -or (Test-Path (Join-Path $TranscribeBuild "src\transcribe.lib"))
if (-not $hasArchive) {
    cmake -S $TranscribeSrc -B $TranscribeBuild -G "Visual Studio 17 2022" -A x64 `
        -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON `
        -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_OPENMP_FETCH=OFF `
        -DTRANSCRIBE_BUILD_SHARED=OFF -DTRANSCRIBE_BUILD_EXAMPLES=OFF `
        -DTRANSCRIBE_BUILD_TOOLS=OFF -DTRANSCRIBE_BUILD_TESTS=OFF `
        -DTRANSCRIBE_BUILD_REAL_MODEL_TESTS=OFF `
        -DTRANSCRIBE_ENABLE_VALIDATION_HOOKS=OFF
    if ($LASTEXITCODE -ne 0) { throw "transcribe.cpp configure failed" }
    cmake --build $TranscribeBuild --config Release --target transcribe --parallel
    if ($LASTEXITCODE -ne 0) { throw "transcribe.cpp build failed" }
}

Write-Host "Building libcohere_jni wrapper..."
$JniBuild = Join-Path $CacheDir "wrapper-windows"
cmake -S (Join-Path $ModuleDir "native") -B $JniBuild -G "Visual Studio 17 2022" -A x64 `
    -DCMAKE_BUILD_TYPE=Release `
    -DTRANSCRIBE_LIB_DIR=$TranscribeBuild `
    -DTRANSCRIBE_INCLUDE_DIR=$TranscribeInclude `
    -DJAVA_INCLUDE_PATH=(Join-Path $JavaHome "include") `
    -DJAVA_INCLUDE_PATH2=(Join-Path $JavaHome "include\win32")
if ($LASTEXITCODE -ne 0) { throw "JNI wrapper configure failed" }
cmake --build $JniBuild --config Release --parallel
if ($LASTEXITCODE -ne 0) { throw "JNI wrapper build failed" }

$OutDir = Join-Path $ModuleDir "build\native-windows"
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$dll = Get-ChildItem -Path $JniBuild -Recurse -Filter "cohere_jni.dll" | Select-Object -First 1
if (-not $dll) { throw "cohere_jni.dll was not produced" }
Copy-Item $dll.FullName (Join-Path $OutDir "cohere_jni.dll") -Force
Write-Host "Built $(Join-Path $OutDir 'cohere_jni.dll')"
