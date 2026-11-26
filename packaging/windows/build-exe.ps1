# Builds a zero-dependency Windows .exe installer and standalone .jar under target\dist\.
param(
    [switch]$SkipAssets
)

$ErrorActionPreference = "Stop"
$Root = Resolve-Path (Join-Path $PSScriptRoot "..\..")
Set-Location $Root

$Version = (& .\mvnw.cmd -q -DforceStdout help:evaluate "-Dexpression=project.version" 2>$null)
if (-not $Version) { $Version = "0.1.0" }
$ExtraArgs = @()
if ($SkipAssets) { $ExtraArgs += "-Dskip.assets=true" }

Write-Host "==> Building standalone jar (with bundled voices)..."
& .\mvnw.cmd -B -ntp package -DskipTests @ExtraArgs
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

New-Item -ItemType Directory -Force -Path "target\dist" | Out-Null
Copy-Item "target\botdealer-$Version.jar" "target\dist\BotDealer-$Version.jar" -Force

Write-Host "==> Building Windows .exe installer via jpackage..."
& .\mvnw.cmd -B -ntp -Ppackage "-Djpackage.type=exe" "-Djpackage.dest=target\dist\exe" package -DskipTests @ExtraArgs
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Get-ChildItem "target\dist\exe\*.exe" | Copy-Item -Destination "target\dist\" -Force
Write-Host "==> Done:"
Get-ChildItem "target\dist\*.exe", "target\dist\*.jar" | Format-Table Name, Length
