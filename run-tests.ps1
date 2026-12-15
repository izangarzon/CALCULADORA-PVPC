$ErrorActionPreference = "Stop"
$root = $PSScriptRoot
$out = Join-Path $root "out-test"
$javac = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\javac.exe" } else { "javac" }
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\java.exe" } else { "java" }

if (Test-Path $out) {
    Remove-Item -Recurse -Force $out
}
New-Item -ItemType Directory -Force -Path $out | Out-Null

$fuentes = @(
    Get-ChildItem (Join-Path $root "src\main\java") -Recurse -Filter *.java
    Get-ChildItem (Join-Path $root "src\test\java") -Recurse -Filter *.java
) | ForEach-Object { $_.FullName }

& $javac -encoding UTF-8 -d $out $fuentes
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

& $java -cp $out pvpc.PruebasNucleo
exit $LASTEXITCODE
