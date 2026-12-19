# Builds transcribe.cpp (if needed) and the Cohere/VAD JNI wrapper for Windows x64.
#   powershell -ExecutionPolicy Bypass -File scripts\build-native.ps1
# Requires: CMake, a Visual Studio installation with the C++ toolset (any recent
# version; located via vswhere), and a full JDK (JAVA_HOME or javac on PATH).
# The build uses Ninja or NMake inside the Visual Studio developer environment, so it
# does not depend on a version-specific CMake "Visual Studio xx yyyy" generator.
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

function Invoke-Checked {
    param([string]$Label, [string]$Command, [string[]]$Arguments)
    Write-Host $Label
    & $Command @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Label failed (exit code $LASTEXITCODE)" }
}

# --- Visual Studio / MSVC environment -------------------------------------
function Import-VisualStudioEnv {
    # Already in a developer shell (cl.exe on PATH)? Nothing to do.
    if (Get-Command cl.exe -ErrorAction SilentlyContinue) { return }

    $vsPath = $null
    $vswhere = Join-Path ${env:ProgramFiles(x86)} "Microsoft Visual Studio\Installer\vswhere.exe"
    if (Test-Path $vswhere) {
        $vsPath = & $vswhere -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath 2>$null | Select-Object -First 1
        if (-not $vsPath) {
            $vsPath = & $vswhere -latest -products * -property installationPath 2>$null | Select-Object -First 1
        }
    }
    if (-not $vsPath) {
        throw "No Visual Studio installation with the C++ toolset was found. Install Visual Studio Build Tools (Desktop development with C++) or run from a Developer PowerShell."
    }
    $vsPath = "$vsPath".Trim()

    # Put Ninja / CMake shipped with Visual Studio on PATH when not already there.
    foreach ($candidate in @(
        (Join-Path $vsPath "Common7\IDE\CommonExtensions\Microsoft\CMake\Ninja"),
        (Join-Path $vsPath "Common7\IDE\CommonExtensions\Microsoft\CMake\CMake\bin")
    )) {
        if ((Test-Path $candidate) -and (($env:PATH -split ';') -notcontains $candidate)) {
            $env:PATH = "$candidate;$env:PATH"
        }
    }

    $vcvars = Join-Path $vsPath "VC\Auxiliary\Build\vcvars64.bat"
    $devCmd = Join-Path $vsPath "Common7\Tools\VsDevCmd.bat"
    if (Test-Path $vcvars) {
        $call = "call `"$vcvars`" >nul 2>&1"
    } elseif (Test-Path $devCmd) {
        $call = "call `"$devCmd`" -arch=x64 -host_arch=x64 -no_logo >nul 2>&1"
    } else {
        throw "Visual Studio found at $vsPath but vcvars64.bat / VsDevCmd.bat is missing."
    }

    Write-Host "Initializing MSVC environment from $vsPath"
    # Run the batch file via a temporary .cmd wrapper to avoid cmd/PowerShell quoting pitfalls.
    $tempDir = [System.IO.Path]::GetTempPath()
    $tempBat = Join-Path $tempDir "vt-vsdev-$PID.cmd"
    $envFile = Join-Path $tempDir "vt-vsenv-$PID.txt"
    Remove-Item $envFile -ErrorAction SilentlyContinue
    Set-Content -Path $tempBat -Encoding ASCII -Value @(
        "@echo off",
        $call,
        "if errorlevel 1 exit /b 1",
        "set > `"$envFile`""
    )
    & cmd.exe /d /c "`"$tempBat`""
    $exitCode = $LASTEXITCODE
    Remove-Item $tempBat -ErrorAction SilentlyContinue
    if ($exitCode -ne 0 -or -not (Test-Path $envFile)) {
        throw "Failed to initialize the Visual Studio environment from $vcvars."
    }
    foreach ($line in (Get-Content -Path $envFile)) {
        $idx = $line.IndexOf('=')
        if ($idx -gt 0) {
            $name = $line.Substring(0, $idx)
            $value = $line.Substring($idx + 1)
            Set-Item -Path "Env:$name" -Value $value
        }
    }
    Remove-Item $envFile -ErrorAction SilentlyContinue
    if (-not (Get-Command cl.exe -ErrorAction SilentlyContinue)) {
        throw "MSVC cl.exe was not found after initializing the Visual Studio environment."
    }
}

function Get-CMakeToolchain {
    $singleConfigArgs = @("-DCMAKE_BUILD_TYPE=Release")
    if (Get-Command ninja -ErrorAction SilentlyContinue) {
        return @{ Generator = "Ninja"; Args = (@("-G", "Ninja") + $singleConfigArgs); Config = @() }
    }
    if (Get-Command nmake -ErrorAction SilentlyContinue) {
        return @{ Generator = "NMake Makefiles"; Args = (@("-G", "NMake Makefiles") + $singleConfigArgs); Config = @() }
    }
    # Last resort: let CMake choose its default generator (e.g. a Visual Studio generator).
    return @{ Generator = ""; Args = @(); Config = @("--config", "Release") }
}

function Reset-BuildDirIfGeneratorChanged {
    param([string]$Dir, [string]$Generator)
    $cache = Join-Path $Dir "CMakeCache.txt"
    if (-not (Test-Path $cache)) { return }
    $match = Select-String -Path $cache -Pattern '^CMAKE_GENERATOR:INTERNAL=(.*)$' | Select-Object -First 1
    if ($match -and $Generator) {
        $cached = $match.Matches[0].Groups[1].Value
        if ($cached -ne $Generator) {
            Write-Host "CMake generator changed ($cached -> $Generator); resetting $Dir"
            Remove-Item -Recurse -Force $Dir
        }
    }
}

Import-VisualStudioEnv
$toolchain = Get-CMakeToolchain
if ($toolchain.Generator) {
    Write-Host "CMake generator: $($toolchain.Generator)"
} else {
    Write-Host "CMake generator: default (Visual Studio)"
}

# --- transcribe.cpp checkout ----------------------------------------------
$TranscribeSrc = $null
if ($env:TRANSCRIBE_CPP_DIR -and (Test-Path $env:TRANSCRIBE_CPP_DIR)) {
    $TranscribeSrc = (Resolve-Path $env:TRANSCRIBE_CPP_DIR).Path
} elseif (Test-Path (Join-Path $CacheDir "transcribe.cpp")) {
    $TranscribeSrc = (Join-Path $CacheDir "transcribe.cpp")
} elseif (Test-Path (Join-Path (Split-Path -Parent $RepoRoot) "LocalSpeechRecognition\engines\transcribe.cpp")) {
    $TranscribeSrc = (Join-Path (Split-Path -Parent $RepoRoot) "LocalSpeechRecognition\engines\transcribe.cpp")
} else {
    New-Item -ItemType Directory -Force -Path $CacheDir | Out-Null
    Invoke-Checked "Cloning transcribe.cpp" "git" @(
        "clone", "--filter=blob:none", "--no-checkout",
        "https://github.com/handy-computer/transcribe.cpp.git", (Join-Path $CacheDir "transcribe.cpp")
    )
    Invoke-Checked "Checking out pinned transcribe.cpp commit" "git" @(
        "-C", (Join-Path $CacheDir "transcribe.cpp"), "checkout", $TranscribeCommit
    )
    $TranscribeSrc = (Join-Path $CacheDir "transcribe.cpp")
}
$TranscribeInclude = Join-Path $TranscribeSrc "include"

# --- JDK -------------------------------------------------------------------
$JavaHome = $env:JAVA_HOME
if (-not $JavaHome -or -not (Test-Path (Join-Path $JavaHome "include\jni.h"))) {
    $javac = Get-Command javac -ErrorAction SilentlyContinue
    if (-not $javac) { throw "JDK headers not found: set JAVA_HOME to a full JDK (not a JRE)." }
    $JavaHome = Split-Path -Parent (Split-Path -Parent $javac.Source)
}
if (-not (Test-Path (Join-Path $JavaHome "include\jni.h"))) {
    throw "JNI headers not found under $JavaHome\include."
}

# --- transcribe.cpp static libraries ---------------------------------------
$TranscribeBuild = Join-Path $CacheDir "windows-transcribe"
$existingArchive = Get-ChildItem -Path $TranscribeBuild -Recurse -Filter "transcribe.lib" -ErrorAction SilentlyContinue | Select-Object -First 1
if (-not $existingArchive) {
    Reset-BuildDirIfGeneratorChanged -Dir $TranscribeBuild -Generator $toolchain.Generator
    $cmakeArgs = @("-S", $TranscribeSrc, "-B", $TranscribeBuild) + $toolchain.Args + @(
        "-DCMAKE_POSITION_INDEPENDENT_CODE=ON",
        "-DGGML_NATIVE=OFF",
        "-DGGML_OPENMP=OFF",
        "-DGGML_OPENMP_FETCH=OFF",
        "-DTRANSCRIBE_BUILD_SHARED=OFF",
        "-DTRANSCRIBE_BUILD_EXAMPLES=OFF",
        "-DTRANSCRIBE_BUILD_TOOLS=OFF",
        "-DTRANSCRIBE_BUILD_TESTS=OFF",
        "-DTRANSCRIBE_BUILD_REAL_MODEL_TESTS=OFF",
        "-DTRANSCRIBE_ENABLE_VALIDATION_HOOKS=OFF"
    )
    Invoke-Checked "Configuring transcribe.cpp..." "cmake" $cmakeArgs
    $buildArgs = @("--build", $TranscribeBuild) + $toolchain.Config + @("--target", "transcribe", "--parallel")
    Invoke-Checked "Building transcribe.cpp static library..." "cmake" $buildArgs
}

# --- JNI wrapper -----------------------------------------------------------
$JniBuild = Join-Path $CacheDir "wrapper-windows"
Reset-BuildDirIfGeneratorChanged -Dir $JniBuild -Generator $toolchain.Generator
$jniArgs = @("-S", (Join-Path $ModuleDir "native"), "-B", $JniBuild) + $toolchain.Args + @(
    "-DTRANSCRIBE_LIB_DIR=$TranscribeBuild",
    "-DTRANSCRIBE_INCLUDE_DIR=$TranscribeInclude",
    "-DJAVA_INCLUDE_PATH=$(Join-Path $JavaHome 'include')",
    "-DJAVA_INCLUDE_PATH2=$(Join-Path $JavaHome 'include\win32')"
)
Invoke-Checked "Configuring JNI wrapper..." "cmake" $jniArgs
$jniBuildArgs = @("--build", $JniBuild) + $toolchain.Config + @("--parallel")
Invoke-Checked "Building JNI wrapper..." "cmake" $jniBuildArgs

$OutDir = Join-Path $ModuleDir "build\native-windows"
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$dll = Get-ChildItem -Path $JniBuild -Recurse -Filter "*cohere_jni.dll" | Select-Object -First 1
if (-not $dll) { throw "cohere_jni.dll was not produced" }
Copy-Item $dll.FullName (Join-Path $OutDir "cohere_jni.dll") -Force
Write-Host "Built $(Join-Path $OutDir 'cohere_jni.dll')"
