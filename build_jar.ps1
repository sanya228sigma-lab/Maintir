# Собирает dist\Maintir-0.7-alpha\Maintir.jar из target\classes + LWJGL/JOML.
# Использование: powershell -ExecutionPolicy Bypass -File build_jar.ps1
$ErrorActionPreference = "Stop"

$root  = Split-Path -Parent $MyInvocation.MyCommand.Path
$stage = Join-Path $root "build\jarstage"
$m2    = Join-Path $env:USERPROFILE ".m2\repository"
$ver   = "3.4.3"

$jdk = Join-Path $env:USERPROFILE ".jdks\temurin-21"
$env:JAVA_HOME = $jdk
$env:Path = "$jdk\bin;$env:Path"
$jar = Join-Path $jdk "bin\jar.exe"

if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
New-Item -ItemType Directory -Path $stage | Out-Null

# 1. Классы и ресурсы игры
Copy-Item (Join-Path $root "target\classes\*") $stage -Recurse -Force

# 2. Библиотеки (без module-info и без их манифестов)
$libs = @(
    "$m2\org\lwjgl\lwjgl\$ver\lwjgl-$ver.jar",
    "$m2\org\lwjgl\lwjgl-glfw\$ver\lwjgl-glfw-$ver.jar",
    "$m2\org\lwjgl\lwjgl-opengl\$ver\lwjgl-opengl-$ver.jar",
    "$m2\org\lwjgl\lwjgl-stb\$ver\lwjgl-stb-$ver.jar",
    "$m2\org\joml\joml\1.10.7\joml-1.10.7.jar",
    "$m2\org\lwjgl\lwjgl\$ver\lwjgl-$ver-natives-windows.jar",
    "$m2\org\lwjgl\lwjgl-glfw\$ver\lwjgl-glfw-$ver-natives-windows.jar",
    "$m2\org\lwjgl\lwjgl-opengl\$ver\lwjgl-opengl-$ver-natives-windows.jar",
    "$m2\org\lwjgl\lwjgl-stb\$ver\lwjgl-stb-$ver-natives-windows.jar"
)
Push-Location $stage
try {
    foreach ($l in $libs) {
        if (-not (Test-Path $l)) { throw "Не найдена библиотека: $l" }
        & $jar -xf $l
        if ($LASTEXITCODE -ne 0) { throw "Ошибка распаковки $l" }
    }
} finally { Pop-Location }

# 3. Чистим служебные записи (в jar только наш манифест)
Get-ChildItem $stage -Recurse -Filter "module-info.class" | Remove-Item -Force
Remove-Item (Join-Path $stage "META-INF") -Recurse -Force -ErrorAction SilentlyContinue

# 4. JAR
$out = Join-Path $root "build\Maintir-new.jar"
$mf  = Join-Path $root "build\manifest.txt"
if (Test-Path $out) { Remove-Item $out -Force }
& $jar --create --file $out --manifest=$mf -C $stage .
if ($LASTEXITCODE -ne 0) { throw "Ошибка сборки JAR" }

# 5. Копия в дистрибутив
$distDir = Join-Path $root "dist\Maintir-0.7-alpha"
if (!(Test-Path $distDir)) { New-Item -ItemType Directory -Path $distDir | Out-Null }
$dist = Join-Path $distDir "Maintir.jar"
Copy-Item $out $dist -Force

Write-Output ("OK: {0} ({1} байт)" -f $dist, (Get-Item $dist).Length)
