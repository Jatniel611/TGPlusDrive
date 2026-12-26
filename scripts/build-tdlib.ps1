# Compila TDLib (interfaz tdjson) para Android y deja los .so en
# android/app/src/main/jniLibs/<abi>/, que es de donde los toma Gradle.
#
# Hacen falta dos pasos: TDLib genera código con herramientas que corren en el
# PC (no en el teléfono), así que primero se compilan esas herramientas con un
# compilador de Windows y después se compila la librería con el NDK.
#
# Requisitos (una vez):
#   - NDK r27c              https://developer.android.com/ndk/downloads
#   - CMake >= 3.10 y Ninja (https://cmake.org, https://ninja-build.org)
#   - TDLib                 git clone --depth 1 https://github.com/tdlib/td.git
#   - OpenSSL para Android  git clone --depth 1 https://github.com/KDAB/android_openssl.git
#   - Compilador de host    llvm-mingw (https://github.com/mstorsjo/llvm-mingw/releases)
#   - gperf                 paquete MSYS2 (msys/gperf + msys/gcc-libs); se pasa con -Gperf
#
# Ejemplo (PowerShell, desde la raíz del repo):
#   $b = 'C:\Users\Yo\tdlib-build'
#   # 1) Generar las fuentes de TDLib (una vez por copia del repo td)
#   .\scripts\build-tdlib.ps1 -GenerateOnly `
#     -Ndk "$b\android-ndk-r27c" -TdSource "$b\td" `
#     -HostCc "$b\llvm-mingw\bin\x86_64-w64-mingw32-clang.exe" `
#     -HostCxx "$b\llvm-mingw\bin\x86_64-w64-mingw32-clang++.exe" `
#     -Gperf "$b\gperf\usr\bin\gperf.exe" `
#     -CMake "$b\cmake\bin\cmake.exe" -Ninja "$b\ninja\ninja.exe" -BuildDir $b
#   # 2) Compilar por ABI
#   .\scripts\build-tdlib.ps1 -Abi arm64-v8a -Ndk "$b\android-ndk-r27c" `
#     -TdSource "$b\td" -OpenSsl "$b\android_openssl\ssl_3" `
#     -CMake "$b\cmake\bin\cmake.exe" -Ninja "$b\ninja\ninja.exe" -BuildDir $b
#
# Los .so NO se versionan: pesan ~10 MB por ABI. El puente JNI propio
# (app/src/main/cpp/tdjson_jni.cpp) se compila aquí mismo con el NDK.

param(
    [ValidateSet('arm64-v8a', 'x86_64', 'armeabi-v7a')]
    [string]$Abi,
    [string]$Ndk,
    [string]$TdSource,
    [string]$OpenSsl,
    [string]$CMake,
    [string]$Ninja,
    [string]$BuildDir,
    [string]$HostCc,
    [string]$HostCxx,
    [string]$Gperf,
    [switch]$GenerateOnly,
    [string]$ApiLevel = '26',
    [int]$Jobs = 8
)

$ErrorActionPreference = 'Stop'
if (-not $TdSource -or -not $CMake -or -not $Ninja -or -not $BuildDir) {
    throw 'Faltan -TdSource, -CMake, -Ninja o -BuildDir'
}
$repo = Split-Path -Parent $PSScriptRoot

# ---------------------------------------------------------------------------
# Paso 1: herramientas de generación en el PC (solo si aún no hay fuentes)
# ---------------------------------------------------------------------------
if ($GenerateOnly) {
    if (-not $HostCc -or -not $HostCxx) { throw 'Faltan -HostCc y -HostCxx' }
    if (-not $Gperf) { throw 'Falta -Gperf (gperf.exe, ver README)' }

    # TDLib añade -Wl,--exclude-libs,ALL para Windows, opción que el enlazador de
    # llvm-mingw (lld) no acepta. Se quita SOLO en la copia local de las fuentes.
    $compiler = Join-Path $TdSource 'CMake\TdSetUpCompiler.cmake'
    if (Test-Path $compiler) {
        $text = Get-Content $compiler -Raw
        if ($text -notmatch 'GD_PATCH_LLD') {
            $patched = $text.Replace(
                'set(TD_LINKER_FLAGS "-Wl,--gc-sections -Wl,--exclude-libs,ALL")',
                'set(TD_LINKER_FLAGS "-Wl,--gc-sections") # GD_PATCH_LLD: lld-mingw no acepta --exclude-libs'
            )
            if ($patched -ne $text) {
                Set-Content -Path $compiler -Value $patched -Encoding utf8
                Write-Host 'parche local aplicado a TdSetUpCompiler.cmake' -ForegroundColor DarkYellow
            }
        }
    }

    # gperf suele venir de MSYS2 y necesita sus DLL al lado (o en el PATH).
    # Los .exe de llvm-mingw enlazan libc++.dll/libunwind.dll de su propio bin.
    $env:PATH = (Split-Path -Parent $Gperf) + ';' + (Split-Path -Parent $HostCxx) + ';' + $env:PATH
    $hostBuild = Join-Path $BuildDir 'build-host'
    Write-Host '== Generando las fuentes de TDLib (herramientas del PC)' -ForegroundColor Cyan
    & $CMake -S $TdSource -B $hostBuild -G Ninja `
        "-DCMAKE_MAKE_PROGRAM=$Ninja" `
        "-DCMAKE_C_COMPILER=$HostCc" `
        "-DCMAKE_CXX_COMPILER=$HostCxx" `
        "-DGPERF_EXECUTABLE=$Gperf" `
        '-DATOMICS_FOUND=ON' `
        '-DCMAKE_BUILD_TYPE=Release' `
        '-DTD_GENERATE_SOURCE_FILES=ON' `
        '-DTD_ENABLE_JNI=OFF' `
        '-DTD_ENABLE_LTO=OFF'
    if ($LASTEXITCODE -ne 0) { throw 'cmake configure (host) falló' }

    & $CMake --build $hostBuild --target prepare_cross_compiling -j $Jobs
    if ($LASTEXITCODE -ne 0) { throw 'la generación de fuentes falló' }

    $generated = Get-ChildItem (Join-Path $TdSource 'td\generate\auto') -Recurse -File
    Write-Host ("Fuentes generadas: " + $generated.Count + " archivos") -ForegroundColor Green
    return
}

if (-not $Abi) { throw 'Falta -Abi (o usa -GenerateOnly)' }
if (-not $Ndk -or -not $OpenSsl) { throw 'Faltan -Ndk o -OpenSsl' }

# ---------------------------------------------------------------------------
# Paso 2: compilar tdjson + puente JNI con el NDK
# ---------------------------------------------------------------------------
$jniLibs = Join-Path $repo "android\app\src\main\jniLibs\$Abi"
$out = Join-Path $BuildDir "build-$Abi"
New-Item -ItemType Directory -Force -Path $jniLibs | Out-Null

$toolchain = Join-Path $Ndk 'build\cmake\android.toolchain.cmake'
$opensslAbi = Join-Path $OpenSsl $Abi
$env:ANDROID_NDK_HOME = $Ndk

Write-Host "== TDLib para $Abi (API $ApiLevel)" -ForegroundColor Cyan
& $CMake -S $TdSource -B $out -G Ninja `
    "-DCMAKE_MAKE_PROGRAM=$Ninja" `
    "-DCMAKE_TOOLCHAIN_FILE=$toolchain" `
    "-DANDROID_ABI=$Abi" `
    "-DANDROID_PLATFORM=android-$ApiLevel" `
    "-DCMAKE_BUILD_TYPE=Release" `
    "-DOPENSSL_ROOT_DIR=$opensslAbi" `
    "-DOPENSSL_INCLUDE_DIR=$(Join-Path $opensslAbi 'include')" `
    "-DOPENSSL_CRYPTO_LIBRARY=$(Join-Path $opensslAbi 'libcrypto.a')" `
    "-DOPENSSL_SSL_LIBRARY=$(Join-Path $opensslAbi 'libssl.a')" `
    '-DTD_ENABLE_JNI=OFF' `
    '-DTD_ENABLE_LTO=OFF'
if ($LASTEXITCODE -ne 0) { throw 'cmake configure (Android) falló' }

& $CMake --build $out --target tdjson -j $Jobs
if ($LASTEXITCODE -ne 0) { throw 'la compilación de tdjson falló' }

# CMake deja la biblioteca en la raíz del build (no en tdjson/).
$lib = (Get-ChildItem $out -Recurse -Filter 'libtdjson.so' | Select-Object -First 1).FullName
if (-not $lib) { throw 'no se generó libtdjson.so' }

# El NDK compila con -g; sin quitar los símbolos el .so pasa de 500 MB a ~10 MB.
$strip = Join-Path $Ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-strip.exe'
if (Test-Path $strip) {
    & $strip '--strip-unneeded' $lib
    if ($LASTEXITCODE -ne 0) { throw 'no se pudo quitar los símbolos de libtdjson.so' }
}
Copy-Item $lib (Join-Path $jniLibs 'libtdjson.so') -Force
$sizeMb = [math]::Round((Get-Item (Join-Path $jniLibs 'libtdjson.so')).Length / 1MB, 1)
Write-Host "TDLib -> $(Join-Path $jniLibs 'libtdjson.so') ($sizeMb MB)" -ForegroundColor Green

# Puente JNI propio, con el mismo NDK (sin Gradle de por medio).
$clang = Join-Path $Ndk "toolchains\llvm\prebuilt\windows-x86_64\bin\clang++.exe"
$target = if ($Abi -eq 'arm64-v8a') { 'aarch64-linux-android' }
          elseif ($Abi -eq 'x86_64') { 'x86_64-linux-android' }
          else { 'armv7a-linux-androideabi' }

& $clang "--target=$target$ApiLevel" -shared -fPIC -O2 -std=c++17 '-static-libstdc++' `
    '-Wl,-z,max-page-size=16384' `
    '-o' (Join-Path $jniLibs 'libtdjsonjni.so') `
    (Join-Path $repo 'android\app\src\main\cpp\tdjson_jni.cpp') `
    '-I' $TdSource `
    '-I' $out `
    '-L' $out '-ltdjson' `
    '-llog' '-landroid'
if ($LASTEXITCODE -ne 0) { throw 'la compilación del puente JNI falló' }

Write-Host "Puente JNI -> $(Join-Path $jniLibs 'libtdjsonjni.so')" -ForegroundColor Green
