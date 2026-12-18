<#
.SYNOPSIS
Downloads Arm/yolo11n-int8-litert-vivo-x300 (optimized .tflite) for Phase 1 benchmarking.
Weights are NOT committed to git.
#>
param(
    [string]$OutDir = "build/models/yolo11n",
    [string]$Revision = "main"
)

$ErrorActionPreference = "Stop"

if ($Revision -notmatch '^[0-9a-fA-F]{40}$' -and $Revision -notmatch '^[A-Za-z0-9._-]+$') {
    throw "Invalid -Revision value: '$Revision'"
}
if ($Revision -eq "main") {
    Write-Warning "Using mutable branch 'main'. Pass a 40-char commit SHA via -Revision for reproducible verification."
}

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$baseUrl = "https://huggingface.co/Arm/yolo11n-int8-litert-vivo-x300/resolve/$Revision"
$files = @(
    "yolo11n_android_litert_optimized.tflite",
    "config.yaml",
    "SHA256SUMS"
)

foreach ($f in $files) {
    $dest = Join-Path $OutDir $f
    Write-Host "Downloading $f -> $dest"
    Invoke-WebRequest -Uri "$baseUrl/$f" -OutFile $dest
}

Write-Host "Verifying SHA256SUMS entry for yolo11n_android_litert_optimized.tflite..."
$strictPattern = '^\s*([0-9a-fA-F]{64})\s+\*?yolo11n_android_litert_optimized\.tflite\s*$'
$expectedMatch = Get-Content (Join-Path $OutDir "SHA256SUMS") |
    Where-Object { $_ -match $strictPattern } |
    Select-Object -First 1
if (-not $expectedMatch) {
    throw "No strict SHA256 entry found for yolo11n_android_litert_optimized.tflite in SHA256SUMS!"
}
$null = $expectedMatch -match $strictPattern
$expectedHash = $matches[1].ToUpperInvariant()
$actualHash = (Get-FileHash -Algorithm SHA256 (Join-Path $OutDir "yolo11n_android_litert_optimized.tflite")).Hash.ToUpperInvariant()

if ($actualHash -ne $expectedHash) {
    throw "SHA256 mismatch! Expected $expectedHash, got $actualHash"
}
Write-Host "SHA256 OK: $actualHash"
