# Use the optional deepal-amap checkout unless -no-amap or --no-amap is set.
# First run builds Pixel Journey's native dependencies into build/android-deps.
[CmdletBinding()]
param(
  [string]$Abi = "arm64-v8a",
  [string]$ApiLevel = "33",
  [Alias("-no-amap", "no-amap")]
  [switch]$NoAmap
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$Root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$BuildRoot = Join-Path $Root "build"
$DepsRoot = Join-Path $BuildRoot "android-deps"
$Downloads = Join-Path $DepsRoot "downloads"
$Sources = Join-Path $DepsRoot "src"
$DepsPrefix = Join-Path $DepsRoot "$Abi\install"
$AppBuildDir = Join-Path $BuildRoot "android-$Abi-api$ApiLevel"
$PkgDir = Join-Path $BuildRoot "android-package-$Abi"
$packagedSo = Join-Path $PkgDir "libdeepal_desktop.so"
$hostSo = Join-Path $PkgDir "libdeepal_host.so"
$adbLib = Join-Path $Root "android\third_party\adb\$Abi\libadb.so"
$OutDir = Join-Path $Root "output\android"
$KotlinVersion = "2.2.21"
$KotlinSha256 = "a623871f1cd9c938946948b70ef9170879f0758043885bbd30c32f024e511714"

function Write-Step([string]$Message) {
  Write-Host "[BUILD] $Message"
}

function Fail([string]$Message) {
  throw $Message
}

function Invoke-External([string]$FilePath, [string[]]$Arguments) {
  & $FilePath @Arguments
  if ($LASTEXITCODE -ne 0) {
    throw "Command failed (exit $LASTEXITCODE): $FilePath $($Arguments -join ' ')"
  }
}

function Find-AndroidSdk {
  $candidates = @()
  if (-not [string]::IsNullOrEmpty($env:ANDROID_HOME)) { $candidates += $env:ANDROID_HOME }
  if (-not [string]::IsNullOrEmpty($env:ANDROID_SDK_ROOT)) { $candidates += $env:ANDROID_SDK_ROOT }
  if (-not [string]::IsNullOrEmpty($env:LOCALAPPDATA)) { $candidates += (Join-Path $env:LOCALAPPDATA "Android\Sdk") }
  if (-not [string]::IsNullOrEmpty($env:USERPROFILE)) {
    $candidates += (Join-Path $env:USERPROFILE "Android\Sdk")
    $candidates += (Join-Path $env:USERPROFILE "scoop\apps\android-clt\current")
  }
  $candidates += "C:\Android\Sdk"
  foreach ($candidate in $candidates) {
    if ([string]::IsNullOrEmpty($candidate)) { continue }
    if ((Test-Path (Join-Path $candidate "platforms")) -and (Test-Path (Join-Path $candidate "build-tools"))) {
      return (Resolve-Path $candidate).Path
    }
  }
  return $null
}

function Find-AndroidNdk([string]$Sdk) {
  $candidates = @()
  if (-not [string]::IsNullOrEmpty($env:ANDROID_NDK_HOME)) { $candidates += $env:ANDROID_NDK_HOME }
  if (-not [string]::IsNullOrEmpty($env:ANDROID_NDK_ROOT)) { $candidates += $env:ANDROID_NDK_ROOT }
  if (-not [string]::IsNullOrEmpty($env:ANDROID_NDK)) { $candidates += $env:ANDROID_NDK }
  if (-not [string]::IsNullOrEmpty($Sdk)) {
    $ndkDir = Join-Path $Sdk "ndk"
    if (Test-Path $ndkDir) {
      $candidates += (Get-ChildItem $ndkDir -Directory | Sort-Object Name -Descending | ForEach-Object { $_.FullName })
    }
  }
  foreach ($candidate in $candidates) {
    if ([string]::IsNullOrEmpty($candidate)) { continue }
    if (Test-Path (Join-Path $candidate "build\cmake\android.toolchain.cmake")) {
      return (Resolve-Path $candidate).Path
    }
  }
  return $null
}

function Get-AndroidPlatformJar([string]$Sdk, [string]$Level) {
  $platforms = Get-ChildItem (Join-Path $Sdk "platforms") -Directory |
    Where-Object { $_.Name -match '^android-(\d+)$' -and [int]$Matches[1] -ge [int]$Level } |
    Sort-Object { [int]($_.Name -replace '^android-', '') } -Descending
  foreach ($platform in $platforms) {
    $jar = Join-Path $platform.FullName "android.jar"
    if (Test-Path $jar) { return $jar }
  }
  return $null
}

function Get-AndroidBuildTools([string]$Sdk) {
  $dirs = Get-ChildItem (Join-Path $Sdk "build-tools") -Directory |
    Where-Object { $_.Name -match '^\d+(\.\d+)+$' } |
    Sort-Object { [version]$_.Name } -Descending
  foreach ($dir in $dirs) {
    $required = @("aapt2.exe", "d8.bat", "zipalign.exe", "apksigner.bat")
    $ok = $true
    foreach ($name in $required) {
      if (-not (Test-Path (Join-Path $dir.FullName $name))) { $ok = $false }
    }
    if ($ok) { return $dir.FullName }
  }
  return $null
}

function Find-Jdk {
  $candidates = @()
  if (-not [string]::IsNullOrEmpty($env:JAVA_HOME)) { $candidates += $env:JAVA_HOME }
  foreach ($base in @(
    (Join-Path $env:ProgramFiles "Java"),
    (Join-Path $env:ProgramFiles "Eclipse Adoptium"),
    (Join-Path $env:USERPROFILE ".jdks")
  )) {
    if (Test-Path $base) {
      $candidates += (Get-ChildItem $base -Directory | ForEach-Object { $_.FullName })
    }
  }
  foreach ($candidate in $candidates) {
    if ([string]::IsNullOrEmpty($candidate)) { continue }
    if (Test-Path (Join-Path $candidate "bin\keytool.exe")) {
      return (Resolve-Path $candidate).Path
    }
  }
  $keytoolCmd = Get-Command keytool -ErrorAction SilentlyContinue
  if ($null -ne $keytoolCmd) {
    $bin = Split-Path $keytoolCmd.Source -Parent
    if (Test-Path (Join-Path $bin "java.exe")) { return (Split-Path $bin -Parent) }
  }
  return $null
}

function Invoke-Download([string]$Url, [string]$Output) {
  $part = "$Output.part"
  if ($null -ne $Curl) {
    # Resume across dropped/stalled connections. GitHub CDN supports byte ranges.
    for ($attempt = 1; $attempt -le 40; $attempt++) {
      $curlArgs = @(
        "-4", "-sS", "-fL", "--ssl-no-revoke",
        "--connect-timeout", "30", "--speed-limit", "512", "--speed-time", "20",
        "--max-time", "120"
      )
      if (Test-Path $part) { $curlArgs += @("-C", "-") }
      $curlArgs += @("-o", $part, $Url)
      & $Curl @curlArgs
      $code = $LASTEXITCODE
      if ($code -eq 0 -and (Test-Path $part) -and ((Get-Item $part).Length -gt 0)) {
        Move-Item -Force $part $Output
        return
      }
      if ($code -eq 33 -or $code -eq 36) {
        # Range not supported or incomplete resume: restart this file.
        if (Test-Path $part) { Remove-Item $part -Force }
      }
      Write-Step "Download attempt $attempt interrupted (curl exit $code); resuming ..."
      Start-Sleep -Seconds 2
    }
    if (Test-Path $part) { Remove-Item $part -Force }
    throw "Download failed after 40 attempts: $Url"
  }
  $reason = "unknown error"
  for ($attempt = 1; $attempt -le 5; $attempt++) {
    if (Test-Path $part) { Remove-Item $part -Force }
    try {
      $ProgressPreference = "SilentlyContinue"
      Invoke-WebRequest -UseBasicParsing -Uri $Url -OutFile $part -TimeoutSec 300
      if ((Test-Path $part) -and ((Get-Item $part).Length -gt 0)) {
        Move-Item -Force $part $Output
        return
      }
      $reason = "empty response"
    } catch {
      $reason = $_.Exception.Message
    }
    Write-Step "Download attempt $attempt failed ($reason); retrying ..."
    Start-Sleep -Seconds 2
  }
  if (Test-Path $part) { Remove-Item $part -Force }
  throw "Download failed after 5 attempts: $Url ($reason)"
}

function Get-Source([string]$Name, [string]$Url, [string]$ArchiveName) {
  $archive = Join-Path $Downloads $ArchiveName
  if (-not (Test-Path $archive)) {
    Write-Step "Downloading $Name ..."
    Invoke-Download $Url $archive
  }
  $dest = Join-Path $Sources $Name
  if (Test-Path $dest) { return $dest }
  $extract = Join-Path $Sources "$Name.extract"
  if (Test-Path $extract) { Remove-Item -Recurse -Force $extract }
  New-Item -ItemType Directory -Force -Path $extract | Out-Null
  Write-Step "Extracting $Name ..."
  Push-Location $extract
  try {
    Invoke-External $Cmake @("-E", "tar", "xzf", $archive)
  } finally {
    Pop-Location
  }
  $entries = @(Get-ChildItem -LiteralPath $extract)
  if ($entries.Count -eq 1 -and $entries[0].PSIsContainer) {
    Move-Item -LiteralPath $entries[0].FullName -Destination $dest
    Remove-Item -LiteralPath $extract -Force
  } else {
    Move-Item -LiteralPath $extract -Destination $dest
  }
  return $dest
}

function Build-CMakePackage([string]$Name, [string]$SourceDir, [string]$Prefix, [string[]]$Extra) {
  $buildDir = Join-Path $DepsRoot "build\$Name-$Abi"
  $cmakeArgs = @(
    "-S", $SourceDir,
    "-B", $buildDir,
    "-G", "Ninja",
    "-DCMAKE_TOOLCHAIN_FILE=$NdkToolchain",
    "-DANDROID_ABI=$Abi",
    "-DANDROID_PLATFORM=android-$ApiLevel",
    "-DCMAKE_BUILD_TYPE=Release",
    "-DCMAKE_INSTALL_PREFIX=$Prefix",
    "-DCMAKE_POSITION_INDEPENDENT_CODE=ON",
    "-DBUILD_SHARED_LIBS=OFF",
    "-DCMAKE_POLICY_VERSION_MINIMUM=3.5",
    "-DCMAKE_MAKE_PROGRAM=$Ninja"
  ) + $Extra
  Write-Step "Configuring $Name ..."
  Invoke-External $Cmake $cmakeArgs
  Write-Step "Building $Name ..."
  Invoke-External $Cmake @("--build", $buildDir, "--parallel")
  Write-Step "Installing $Name ..."
  Invoke-External $Cmake @("--install", $buildDir)
}

function Test-DepsReady {
  $required = @(
    (Join-Path $DepsPrefix "lib\libfreetype.a"),
    (Join-Path $DepsPrefix "lib\libjpeg.a"),
    (Join-Path $DepsPrefix "lib\libexpat.a"),
    (Join-Path $DepsPrefix "lib\libz.a"),
    (Join-Path $DepsPrefix "include\vulkan\vulkan.h")
  )
  foreach ($path in $required) {
    if (-not (Test-Path $path)) { return $false }
  }
  if (-not (Test-Path (Join-Path $DepsPrefix "lib\libpng.a")) -and
      -not (Test-Path (Join-Path $DepsPrefix "lib\libpng16.a"))) {
    return $false
  }
  if (-not (Test-Path (Join-Path $DepsPrefix "lib\cmake\expat-2.7.1\expat-config.cmake"))) {
    return $false
  }
  return $true
}

function Build-Deps {
  Write-Step "Building Android dependencies into $DepsPrefix ..."
  New-Item -ItemType Directory -Force -Path $Downloads | Out-Null
  New-Item -ItemType Directory -Force -Path $Sources | Out-Null
  New-Item -ItemType Directory -Force -Path $DepsPrefix | Out-Null

  $zlibSrc = Get-Source "zlib" "https://github.com/madler/zlib/releases/download/v1.3.1/zlib-1.3.1.tar.gz" "zlib-1.3.1.tar.gz"
  Build-CMakePackage "zlib" $zlibSrc $DepsPrefix @(
    "-DZLIB_BUILD_EXAMPLES=OFF",
    "-DZLIB_BUILD_TESTING=OFF"
  )

  $freetypeSrc = Get-Source "freetype" "https://github.com/freetype/freetype/archive/refs/tags/VER-2-13-3.tar.gz" "freetype-2.13.3.tar.gz"
  Build-CMakePackage "freetype" $freetypeSrc $DepsPrefix @(
    "-DFT_DISABLE_ZLIB=ON",
    "-DFT_DISABLE_BZIP2=ON",
    "-DFT_DISABLE_PNG=ON",
    "-DFT_DISABLE_HARFBUZZ=ON",
    "-DFT_DISABLE_BROTLI=ON"
  )

  $pngSrc = Get-Source "libpng" "https://github.com/pnggroup/libpng/archive/refs/tags/v1.6.47.tar.gz" "libpng-1.6.47.tar.gz"
  Build-CMakePackage "libpng" $pngSrc $DepsPrefix @(
    "-DPNG_SHARED=OFF",
    "-DPNG_STATIC=ON",
    "-DPNG_TESTS=OFF",
    "-DPNG_TOOLS=OFF",
    "-DPNG_FRAMEWORK=OFF",
    "-DZLIB_INCLUDE_DIR=$(Join-Path $DepsPrefix 'include')",
    "-DZLIB_LIBRARY=$(Join-Path $DepsPrefix 'lib\libz.a')"
  )

  $jpegSrc = Get-Source "libjpeg-turbo" "https://github.com/libjpeg-turbo/libjpeg-turbo/archive/refs/tags/3.1.0.tar.gz" "libjpeg-turbo-3.1.0.tar.gz"
  Build-CMakePackage "libjpeg-turbo" $jpegSrc $DepsPrefix @(
    "-DENABLE_SHARED=OFF",
    "-DENABLE_STATIC=ON",
    "-DWITH_SIMD=OFF",
    "-DWITH_TURBOJPEG=OFF",
    "-DWITH_TOOLS=OFF",
    "-DWITH_TESTS=OFF"
  )

  $expatSrc = Get-Source "expat" "https://github.com/libexpat/libexpat/archive/refs/tags/R_2_7_1.tar.gz" "expat-2.7.1.tar.gz"
  Build-CMakePackage "expat" (Join-Path $expatSrc "expat") $DepsPrefix @(
    "-DEXPAT_SHARED_LIBS=OFF",
    "-DEXPAT_BUILD_TOOLS=OFF",
    "-DEXPAT_BUILD_TESTS=OFF",
    "-DEXPAT_BUILD_EXAMPLES=OFF",
    "-DEXPAT_BUILD_DOCS=OFF",
    "-DEXPAT_BUILD_PKGCONFIG=OFF"
  )

  $vulkanSrc = Get-Source "vulkan-headers" "https://github.com/KhronosGroup/Vulkan-Headers/archive/refs/tags/v1.4.363.tar.gz" "vulkan-headers-1.4.363.tar.gz"
  $includeDir = Join-Path $DepsPrefix "include"
  New-Item -ItemType Directory -Force -Path $includeDir | Out-Null
  foreach ($dirName in @("vulkan", "vk_video")) {
    $from = Join-Path $vulkanSrc "include\$dirName"
    if (Test-Path $from) {
      $to = Join-Path $includeDir $dirName
      if (Test-Path $to) { Remove-Item -Recurse -Force $to }
      Copy-Item -Recurse -Force $from $to
    }
  }
  if (-not (Test-DepsReady)) {
    throw "Android dependencies are incomplete after build: $DepsPrefix"
  }
}

function Get-KotlinHome {
  if (-not [string]::IsNullOrEmpty($env:KOTLIN_HOME)) {
    $candidate = $env:KOTLIN_HOME
    if (Test-Path (Join-Path $candidate "lib\kotlin-compiler.jar")) { return (Resolve-Path $candidate).Path }
  }
  if (-not [string]::IsNullOrEmpty($env:KOTLINC) -and (Test-Path $env:KOTLINC)) {
    $candidate = (Resolve-Path $env:KOTLINC).Path
    if (Test-Path (Join-Path $candidate "lib\kotlin-compiler.jar")) { return $candidate }
    $binDir = Split-Path $candidate -Parent
    if ((Split-Path $binDir -Leaf) -ieq "bin") {
      $candidate = Split-Path $binDir -Parent
      if (Test-Path (Join-Path $candidate "lib\kotlin-compiler.jar")) { return $candidate }
    }
  }
  $cmd = Get-Command kotlinc -ErrorAction SilentlyContinue
  if ($null -ne $cmd) {
    $binDir = Split-Path $cmd.Source -Parent
    if ((Split-Path $binDir -Leaf) -ieq "bin") {
      $candidate = Split-Path $binDir -Parent
      if (Test-Path (Join-Path $candidate "lib\kotlin-compiler.jar")) { return $candidate }
    }
  }
  return $null
}

function Install-KotlinCompiler {
  $kotlinDir = Join-Path $BuildRoot "kotlin-$KotlinVersion"
  $kotlinHome = Join-Path $kotlinDir "kotlinc"
  if (Test-Path (Join-Path $kotlinHome "lib\kotlin-compiler.jar")) { return $kotlinHome }

  $archive = Join-Path $kotlinDir "kotlin-compiler-$KotlinVersion.zip"
  $url = "https://github.com/JetBrains/kotlin/releases/download/v$KotlinVersion/kotlin-compiler-$KotlinVersion.zip"
  New-Item -ItemType Directory -Force -Path $kotlinDir | Out-Null
  $validArchive = $false
  if (Test-Path $archive) {
    $hash = (Get-FileHash $archive -Algorithm SHA256).Hash.ToLowerInvariant()
    $validArchive = $hash -eq $KotlinSha256
  }
  if (-not $validArchive) {
    Write-Step "Downloading Kotlin compiler $KotlinVersion ..."
    Invoke-Download $url $archive
    $hash = (Get-FileHash $archive -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($hash -ne $KotlinSha256) {
      Remove-Item $archive -Force
      throw "Kotlin compiler checksum mismatch"
    }
  }
  Write-Step "Extracting Kotlin compiler ..."
  Expand-Archive -Path $archive -DestinationPath $kotlinDir -Force
  if (-not (Test-Path (Join-Path $kotlinHome "lib\kotlin-compiler.jar"))) {
    throw "kotlin compiler not found after extracting $archive"
  }
  return $kotlinHome
}

function Get-KotlinSources {
  $sourceDir = Join-Path $Root "android\kotlin"
  if (-not (Test-Path $sourceDir)) {
    Fail "Kotlin source directory not found: $sourceDir"
  }
  $files = @(Get-ChildItem -Path $sourceDir -Recurse -Filter *.kt | ForEach-Object { $_.FullName })
  if ($files.Count -eq 0) {
    Fail "No Kotlin sources found under $sourceDir"
  }
  return $files
}

function Invoke-KotlinCompile([string]$ActivityJar) {
  $carJar = Join-Path (Split-Path $PlatformJar) 'optional\android.car.jar'
  if (!(Test-Path $carJar)) { Fail "Android Automotive SDK stubs missing: $carJar" }
  $compilePath = "$PlatformJar;$carJar"
  $sources = Get-KotlinSources
  $kotlinHome = Get-KotlinHome
  if ($null -eq $kotlinHome) {
    # Respect an explicitly provided external kotlinc (including wrapper scripts).
    $external = $null
    if (-not [string]::IsNullOrEmpty($env:KOTLINC)) {
      if (Test-Path $env:KOTLINC) { $external = (Resolve-Path $env:KOTLINC).Path }
      else {
        $cmd = Get-Command $env:KOTLINC -ErrorAction SilentlyContinue
        if ($null -ne $cmd) { $external = $cmd.Source }
      }
    }
    if ($null -eq $external) {
      $cmd = Get-Command kotlinc -ErrorAction SilentlyContinue
      if ($null -ne $cmd) { $external = $cmd.Source }
    }
    if ($null -ne $external) {
      Write-Step "Compiling Kotlin sources ..."
      Invoke-External $external (@($sources) + @("-jvm-target", "17", "-cp", $compilePath, "-no-reflect", "-include-runtime", "-d", $ActivityJar))
      return
    }
    $kotlinHome = Install-KotlinCompiler
  }

  # Invoke the compiler directly instead of through kotlinc.bat: on newer JDKs the
  # bat/preloader path loads kotlin-stdlib as a named module and breaks default imports.
  # Also pass the stdlib explicitly so compilation does not depend on kotlin home probing.
  $libDir = Join-Path $kotlinHome "lib"
  $stdlib = Join-Path $libDir "kotlin-stdlib.jar"
  $compilerCp = @(
    (Join-Path $libDir "kotlin-compiler.jar"),
    $stdlib,
    (Join-Path $libDir "kotlin-reflect.jar"),
    (Join-Path $libDir "kotlinx-coroutines-core-jvm.jar"),
    (Join-Path $libDir "annotations-13.0.jar")
  ) -join ";"
  Write-Step "Compiling Kotlin sources ..."
  Invoke-External (Join-Path $Jdk "bin\java.exe") (@(
    "-cp", $compilerCp,
    "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
    "-kotlin-home", $kotlinHome,
    "-no-stdlib",
    "-no-reflect",
    "-jvm-target", "17",
    "-cp", "$compilePath;$stdlib",
    "-include-runtime",
    "-d", $ActivityJar
  ) + $sources)
}

function Build-App {
  Write-Step "Configuring deepal-desktop for Android ($Abi) ..."
  $toolchain = Join-Path $Root "cmake\android-toolchain.cmake"
  $cmakeArgs = @(
    "-S", $Root,
    "-B", $AppBuildDir,
    "-G", "Ninja",
    "-DCMAKE_TOOLCHAIN_FILE=$toolchain",
    "-DANDROID_ABI=$Abi",
    "-DANDROID_PLATFORM=android-$ApiLevel",
    "-DCMAKE_BUILD_TYPE=Release",
    "-DBUILD_TESTING=OFF"
  )
  Invoke-External $Cmake $cmakeArgs
  Write-Step "Building libdeepal_desktop.so ..."
  Invoke-External $Cmake @("--build", $AppBuildDir, "--target", "deepal-desktop", "--parallel")
}

function Add-DirectoryToZip([System.IO.Compression.ZipArchive]$Archive, [string]$SourceDir, [string]$ZipPrefix) {
  $base = (Resolve-Path $SourceDir).Path
  $files = Get-ChildItem -Path $base -Recurse -File
  foreach ($file in $files) {
    $relative = $file.FullName.Substring($base.Length).TrimStart('\', '/').Replace('\', '/')
    if ($relative -in @('map-light.png', 'map-dark.png', 'map-route-light.png', 'map-route-dark.png')) { continue }
    $entryName = "$ZipPrefix/$relative"
    [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
      $Archive, $file.FullName, $entryName, [System.IO.Compression.CompressionLevel]::Optimal
    )
  }
}

function Copy-NativeLibraries {
  Write-Step "Preparing native libraries ..."
  $so = Join-Path $AppBuildDir "libdeepal_desktop.so"
  if (-not (Test-Path $so)) {
    throw "Native library not found: $so"
  }
  New-Item -ItemType Directory -Force -Path $PkgDir | Out-Null
  Copy-Item -Force $so $packagedSo
  if (-not (Test-Path $adbLib)) { throw "Local ADB binary not found for $Abi : $adbLib" }
  $prebuiltDir = Get-ChildItem (Join-Path $Ndk "toolchains\llvm\prebuilt") -Directory | Select-Object -First 1
  $llvmStripCandidates = @(
    (Join-Path $prebuiltDir.FullName "bin\llvm-strip.exe"),
    (Join-Path $prebuiltDir.FullName "bin\llvm-objcopy.exe")
  )
  $llvmStrip = $llvmStripCandidates | Where-Object { Test-Path $_ } | Select-Object -First 1
  if ([string]::IsNullOrEmpty($llvmStrip)) {
    throw "LLVM strip tool not found; refusing to package native debug symbols."
  }
  Invoke-External $llvmStrip @("--strip-unneeded", $packagedSo)
  # 隐藏接口放行库：与主程序库同目录产出，一并去符号后打包。
  $hostSource = Join-Path (Split-Path $so) "libdeepal_host.so"
  if (-not (Test-Path $hostSource)) { throw "Host helper library not found: $hostSource" }
  Copy-Item -Force $hostSource $hostSo
  Invoke-External $llvmStrip @("--strip-unneeded", $hostSo)
}

function New-AmapApk([string]$Apk, [string]$Keystore) {
  $kotlinHome = Get-KotlinHome
  if ($null -eq $kotlinHome) { $kotlinHome = Install-KotlinCompiler }
  $env:KOTLIN_HOME = $kotlinHome
  Write-Step "Packaging desktop with AMap and CarLink ..."
  Invoke-External $Python @("-I", "-u", $MergeTool, "--keystore", $Keystore, "--output", $Apk)
}

function New-StandaloneApk([string]$Apk, [string]$Keystore) {
  Write-Step "Packaging standalone desktop ..."
  $activityJar = Join-Path $PkgDir "activity.jar"
  if (Test-Path $activityJar) { Remove-Item $activityJar -Force }
  Invoke-KotlinCompile $activityJar

  $dexDir = Join-Path $PkgDir "dex"
  if (Test-Path $dexDir) { Remove-Item -Recurse -Force $dexDir }
  New-Item -ItemType Directory -Force -Path $dexDir | Out-Null
  Write-Step "Converting bytecode to DEX ..."
  $previousErrorAction = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    $d8Output = & $D8 @("--min-api", $ApiLevel, "--lib", $PlatformJar, "--output", $dexDir, $activityJar) 2>&1
  } finally {
    $ErrorActionPreference = $previousErrorAction
  }
  if ($LASTEXITCODE -ne 0) {
    $d8Log = Join-Path $PkgDir "d8.log"
    $d8Output | Out-File -FilePath $d8Log -Encoding utf8
    $d8Output | Select-Object -Last 40 | ForEach-Object { Write-Host $_ }
    throw "d8 failed (exit $LASTEXITCODE); full log: $d8Log"
  }
  $classesDex = Join-Path $dexDir "classes.dex"
  if (-not (Test-Path $classesDex)) {
    throw "d8 did not produce classes.dex"
  }

  Write-Step "Compiling and linking Android resources ..."
  $resZip = Join-Path $PkgDir "res.zip"
  $baseApk = Join-Path $PkgDir "base.apk"
  if (Test-Path $resZip) { Remove-Item $resZip -Force }
  if (Test-Path $baseApk) { Remove-Item $baseApk -Force }
  Invoke-External $Aapt2 @("compile", "--dir", (Join-Path $PSScriptRoot "res"), "-o", $resZip)
  Invoke-External $Aapt2 @(
    "link",
    "-I", $PlatformJar,
    "--manifest", (Join-Path $PSScriptRoot "AndroidManifest.xml"),
    "--min-sdk-version", $ApiLevel,
    "--target-sdk-version", "34",
    "-o", $baseApk,
    $resZip
  )

  Write-Step "Adding classes.dex, native library and assets ..."
  $unaligned = Join-Path $PkgDir "unaligned.apk"
  Copy-Item -Force $baseApk $unaligned
  Add-Type -AssemblyName System.IO.Compression
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $archive = [System.IO.Compression.ZipFile]::Open($unaligned, [System.IO.Compression.ZipArchiveMode]::Update)
  try {
    [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
      $archive, $classesDex, "classes.dex", [System.IO.Compression.CompressionLevel]::Optimal
    )
    [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
      $archive, $packagedSo, "lib/$Abi/libdeepal_desktop.so", [System.IO.Compression.CompressionLevel]::NoCompression
    )
    [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
      $archive, $adbLib, "lib/$Abi/libadb.so", [System.IO.Compression.CompressionLevel]::NoCompression
    )
    [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
      $archive, $hostSo, "lib/$Abi/libdeepal_host.so", [System.IO.Compression.CompressionLevel]::NoCompression
    )
    if ($Abi -eq "arm64-v8a") {
      [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
        $archive, (Join-Path $PkgDir "libddsc.so"), "lib/$Abi/libddsc.so", [System.IO.Compression.CompressionLevel]::NoCompression
      )
    }
    $resourcesDir = Join-Path $Root "resources"
    if (Test-Path $resourcesDir) {
      Add-DirectoryToZip $archive $resourcesDir "assets/resources"
    }
  } finally {
    $archive.Dispose()
  }

  Write-Step "Aligning APK ..."
  $aligned = Join-Path $PkgDir "aligned.apk"
  if (Test-Path $aligned) { Remove-Item $aligned -Force }
  Invoke-External $Zipalign @("-p", "-f", "4", $unaligned, $aligned)

  $signed = Join-Path $PkgDir "signed.apk"
  Write-Step "Signing APK ..."
  Invoke-External $Apksigner @(
    "sign",
    "--ks", $Keystore,
    "--ks-key-alias", "androiddebugkey",
    "--ks-pass", "pass:android",
    "--key-pass", "pass:android",
    "--v4-signing-enabled", "false",
    "--out", $signed,
    $aligned
  )
  Invoke-External $Apksigner @("verify", "--verbose", $signed)
  Move-Item -LiteralPath $signed -Destination $Apk -Force
}

function Initialize-Keystore([string]$Keystore) {
  if (-not (Test-Path $Keystore)) {
    Write-Step "Generating Android debug keystore ..."
    New-Item -ItemType Directory -Force -Path (Split-Path $Keystore -Parent) | Out-Null
    Invoke-External $Keytool @(
      "-genkeypair",
      "-keystore", $Keystore,
      "-alias", "androiddebugkey",
      "-storepass", "android",
      "-keypass", "android",
      "-keyalg", "RSA",
      "-keysize", "2048",
      "-validity", "10000",
      "-dname", "CN=Android Debug,O=Android,C=US"
    )
  }
}

try {
  $MergeTool = Join-Path $Root "deepal-amap\merge.py"
  $UseAmap = -not $NoAmap -and (Test-Path -LiteralPath $MergeTool -PathType Leaf)
  if ($UseAmap) {
    if ($Abi -ne "arm64-v8a") { Fail "AMap + CarLink requires arm64-v8a. Use --no-amap for other ABIs." }
    $pythonCmd = Get-Command python.exe -ErrorAction SilentlyContinue
    if ($null -eq $pythonCmd) { Fail "Python 3.10+ is required for AMap + CarLink. Use --no-amap for a standalone build." }
    $Python = $pythonCmd.Source
    Write-Step "Checking AMap, CarLink and SR inputs ..."
    Invoke-External $Python @("-I", $MergeTool, "--check-inputs")
  } else {
    Write-Step "Building standalone desktop."
  }

  $cmakeCmd = Get-Command cmake -ErrorAction SilentlyContinue
  if ($null -eq $cmakeCmd) { Fail "CMake 4.0 or newer is required in PATH." }
  $Cmake = $cmakeCmd.Source

  $ninjaCmd = Get-Command ninja -ErrorAction SilentlyContinue
  if ($null -eq $ninjaCmd) { Fail "Ninja is required in PATH." }
  $Ninja = $ninjaCmd.Source

  $curlCmd = Get-Command curl.exe -ErrorAction SilentlyContinue
  $Curl = if ($null -ne $curlCmd) { $curlCmd.Source } else { $null }

  $Sdk = Find-AndroidSdk
  if ($null -eq $Sdk) {
    Fail "Android SDK not found. Set ANDROID_HOME or install Android SDK platforms/build-tools."
  }
  $Ndk = Find-AndroidNdk $Sdk
  if ($null -eq $Ndk) {
    Fail "Android NDK not found. Set ANDROID_NDK_HOME or install NDK r30+."
  }
  $PlatformJar = Get-AndroidPlatformJar $Sdk ([Math]::Max(34, [int]$ApiLevel))
  if ($null -eq $PlatformJar) {
    Fail "No Android platform >= android-$ApiLevel with android.jar was found in $Sdk\platforms."
  }
  $BuildTools = Get-AndroidBuildTools $Sdk
  if ($null -eq $BuildTools) {
    Fail "No usable Android build-tools (aapt2, d8, zipalign, apksigner) were found in $Sdk\build-tools."
  }
  $Aapt2 = Join-Path $BuildTools "aapt2.exe"
  $D8 = Join-Path $BuildTools "d8.bat"
  $Zipalign = Join-Path $BuildTools "zipalign.exe"
  $Apksigner = Join-Path $BuildTools "apksigner.bat"

  $Jdk = Find-Jdk
  if ($null -eq $Jdk) {
    Fail "JDK 17+ not found. Set JAVA_HOME to a JDK installation."
  }
  $env:JAVA_HOME = $Jdk
  $env:Path = (Join-Path $Jdk "bin") + ";" + $env:Path
  $Keytool = Join-Path $Jdk "bin\keytool.exe"

  $env:ANDROID_HOME = $Sdk
  $env:ANDROID_SDK_ROOT = $Sdk
  $env:ANDROID_NDK_HOME = $Ndk
  $NdkToolchain = Join-Path $Ndk "build\cmake\android.toolchain.cmake"

  Write-Step "Root: $Root"
  Write-Step "SDK: $Sdk"
  Write-Step "NDK: $Ndk"
  Write-Step "JDK: $Jdk"
  Write-Step "Platform JAR: $PlatformJar"
  Write-Step "Build tools: $BuildTools"

  if (-not (Test-DepsReady)) {
    Build-Deps
  } else {
    Write-Step "Android dependencies are already present: $DepsPrefix"
  }
  Build-App
  Copy-NativeLibraries
  $keystore = $env:KEYSTORE
  if ([string]::IsNullOrEmpty($keystore)) {
    $keystore = Join-Path $env:USERPROFILE ".android\debug.keystore"
  }
  Initialize-Keystore $keystore
  New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
  if ($UseAmap) {
    $apk = Join-Path $OutDir "deepal-desktop-amap.apk"
    New-AmapApk $apk $keystore
  } else {
    $apk = Join-Path $OutDir "deepal-desktop.apk"
    New-StandaloneApk $apk $keystore
  }
  Write-Host "[OK] Android build finished: $apk"
} catch {
  Write-Host "[ERROR] $($_.Exception.Message)" -ForegroundColor Red
  exit 1
}
