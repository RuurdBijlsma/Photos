<#
.SYNOPSIS
    Installs a MapLibre screenshot (or any map image) as the static map preview drawable
    used by the Collections -> Places "View map" tile and the Explore map card.

.DESCRIPTION
    Resizes the image (unless -NoResize is passed) so it stays crisp and lightweight,
    saves it to android/app/src/main/res/drawable-nodpi/map_preview.png, and removes the
    placeholder vector drawable (res/drawable/map_preview.xml) to avoid duplicate resources.

.EXAMPLE
    ./android/scripts/set_map_preview.ps1 -SourcePath "$HOME\Downloads\map_screenshot.png"
.EXAMPLE
    ./android/scripts/set_map_preview.ps1 -SourcePath "C:\path\to\map.jpg" -MaxWidth 960
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$SourcePath,

    [int]$MaxWidth = 1080,

    [switch]$NoResize
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if (-not (Test-Path -LiteralPath $SourcePath -PathType Leaf)) {
    throw "Source image not found: $SourcePath"
}

$resolvedSource = (Resolve-Path -LiteralPath $SourcePath).Path
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$androidRoot = Split-Path -Parent $scriptDir
$resDir = Join-Path $androidRoot 'app\src\main\res'
$targetDir = Join-Path $resDir 'drawable-nodpi'
$targetPath = Join-Path $targetDir 'map_preview.png'
$placeholderXml = Join-Path $resDir 'drawable\map_preview.xml'

New-Item -ItemType Directory -Path $targetDir -Force | Out-Null

$extension = [System.IO.Path]::GetExtension($resolvedSource).ToLowerInvariant()
$saved = $false

if (-not $NoResize) {
    try {
        Add-Type -AssemblyName System.Drawing
        $srcImg = [System.Drawing.Image]::FromFile($resolvedSource)
        try {
            if ($srcImg.Width -gt $MaxWidth) {
                $newWidth = $MaxWidth
                $newHeight = [int][Math]::Round($srcImg.Height * ($MaxWidth / [double]$srcImg.Width))
            } else {
                $newWidth = $srcImg.Width
                $newHeight = $srcImg.Height
            }

            $destBmp = New-Object System.Drawing.Bitmap($newWidth, $newHeight)
            try {
                $gfx = [System.Drawing.Graphics]::FromImage($destBmp)
                try {
                    $gfx.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
                    $gfx.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::HighQuality
                    $gfx.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
                    $gfx.CompositingQuality = [System.Drawing.Drawing2D.CompositingQuality]::HighQuality
                    $gfx.DrawImage($srcImg, 0, 0, $newWidth, $newHeight)
                } finally {
                    $gfx.Dispose()
                }
                $destBmp.Save($targetPath, [System.Drawing.Imaging.ImageFormat]::Png)
                $saved = $true
                Write-Host "Saved resized PNG (${newWidth}x${newHeight}) to $targetPath"
            } finally {
                $destBmp.Dispose()
            }
        } finally {
            $srcImg.Dispose()
        }
    } catch {
        Write-Warning "System.Drawing resize failed ($($_.Exception.Message)). Trying fallback..."
    }
}

if (-not $saved) {
    if ($extension -eq '.png') {
        Copy-Item -LiteralPath $resolvedSource -Destination $targetPath -Force
        Write-Host "Copied PNG to $targetPath"
    } elseif (Get-Command ffmpeg -ErrorAction SilentlyContinue) {
        $scaleArg = if ($NoResize) { @() } else { @('-vf', "scale='min($MaxWidth,iw)':-2") }
        & ffmpeg -y -i $resolvedSource @scaleArg $targetPath | Out-Null
        if ($LASTEXITCODE -ne 0) {
            throw "ffmpeg failed to convert $resolvedSource to PNG."
        }
        Write-Host "Converted image with ffmpeg to $targetPath"
    } elseif (Get-Command magick -ErrorAction SilentlyContinue) {
        $resizeArg = if ($NoResize) { @() } else { @('-resize', "${MaxWidth}x>") }
        & magick $resolvedSource @resizeArg $targetPath
        if ($LASTEXITCODE -ne 0) {
            throw "ImageMagick failed to convert $resolvedSource to PNG."
        }
        Write-Host "Converted image with ImageMagick to $targetPath"
    } else {
        throw "Source is '$extension' (not PNG). Install ffmpeg/ImageMagick or save the screenshot as PNG first."
    }
}

if (Test-Path -LiteralPath $placeholderXml -PathType Leaf) {
    Remove-Item -LiteralPath $placeholderXml -Force
    Write-Host "Removed placeholder vector drawable: $placeholderXml"
}

Write-Host "Done! Rebuild the Android app to see the new map preview."
