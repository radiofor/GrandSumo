<#
.SYNOPSIS
    Optimize data/images/* into data/release/images/* using built-in Windows .NET System.Drawing
    (zero external dependencies) and package data/release/images_pack.zip.
    - Re-encodes JPEGs (strips Photoshop EXIF/ICC bloat, quality 80; caps portrait width at 420px;
      keeps kimarite photos & tegata handprints at original dimensions, quality 82).
    - Keeps original bytes if re-encoded size is ever >= original.
    - Copies animated GIFs verbatim untouched.
    - Preserves 100% identical relative paths so zero DB path changes are needed!
#>
param(
    [string]$SrcDir = "data\images",
    [string]$DstDir = "data\release\images",
    [string]$ZipPath = "data\release\images_pack.zip"
)

$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Drawing
Add-Type -AssemblyName System.IO.Compression.FileSystem

$srcRoot = (Resolve-Path $SrcDir).Path
New-Item -ItemType Directory -Force -Path $DstDir | Out-Null
$dstRoot = (Resolve-Path $DstDir).Path

$jpegEncoder = [System.Drawing.Imaging.ImageCodecInfo]::GetImageEncoders() | Where-Object { $_.MimeType -eq "image/jpeg" }

function Save-JpegOptimized {
    param(
        [string]$InPath,
        [string]$OutPath,
        [int]$MaxWidth,
        [long]$Quality
    )
    $origBytes = [System.IO.File]::ReadAllBytes($InPath)
    $img = $null
    $bmp = $null
    $g = $null
    $ms = $null
    try {
        $inStream = New-Object System.IO.MemoryStream(,$origBytes)
        $img = [System.Drawing.Image]::FromStream($inStream)
        $w = $img.Width
        $h = $img.Height
        if ($MaxWidth -gt 0 -and $w -gt $MaxWidth) {
            $newW = $MaxWidth
            $newH = [int][Math]::Round($h * ($MaxWidth / [double]$w))
        } else {
            $newW = $w
            $newH = $h
        }
        $bmp = New-Object System.Drawing.Bitmap($newW, $newH)
        $g = [System.Drawing.Graphics]::FromImage($bmp)
        $g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
        $g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::HighQuality
        $g.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
        $g.DrawImage($img, 0, 0, $newW, $newH)

        $ep = New-Object System.Drawing.Imaging.EncoderParameters(1)
        $ep.Param[0] = New-Object System.Drawing.Imaging.EncoderParameter([System.Drawing.Imaging.Encoder]::Quality, $Quality)
        $ms = New-Object System.IO.MemoryStream
        $bmp.Save($ms, $jpegEncoder, $ep)
        $outBytes = $ms.ToArray()

        if ($outBytes.Length -gt 0 -and $outBytes.Length -lt $origBytes.Length) {
            [System.IO.File]::WriteAllBytes($OutPath, $outBytes)
            return $outBytes.Length
        } else {
            [System.IO.File]::WriteAllBytes($OutPath, $origBytes)
            return $origBytes.Length
        }
    } catch {
        [System.IO.File]::WriteAllBytes($OutPath, $origBytes)
        return $origBytes.Length
    } finally {
        if ($ms) { $ms.Dispose() }
        if ($g) { $g.Dispose() }
        if ($bmp) { $bmp.Dispose() }
        if ($img) { $img.Dispose() }
    }
}

$files = Get-ChildItem -Path $srcRoot -Recurse -File
$total = $files.Count
$origSum = 0L
$newSum = 0L
$done = 0
$sw = [System.Diagnostics.Stopwatch]::StartNew()

Write-Host "[Images] Optimizing $total files from $srcRoot -> $dstRoot ..."

foreach ($f in $files) {
    $rel = $f.FullName.Substring($srcRoot.Length).TrimStart('\', '/')
    $outPath = Join-Path $dstRoot $rel
    $outParent = Split-Path -Parent $outPath
    if (-not (Test-Path $outParent)) {
        New-Item -ItemType Directory -Force -Path $outParent | Out-Null
    }
    $origSum += $f.Length
    $ext = $f.Extension.ToLowerInvariant()
    if ($ext -eq ".jpg" -or $ext -eq ".jpeg") {
        $relNorm = $rel.Replace('\', '/').ToLowerInvariant()
        if ($relNorm.StartsWith("img/kimarite/") -or $relNorm.StartsWith("sumodb/tegata/")) {
            $newLen = Save-JpegOptimized -InPath $f.FullName -OutPath $outPath -MaxWidth 0 -Quality 82L
        } else {
            $newLen = Save-JpegOptimized -InPath $f.FullName -OutPath $outPath -MaxWidth 420 -Quality 80L
        }
        $newSum += $newLen
    } else {
        Copy-Item -LiteralPath $f.FullName -Destination $outPath -Force
        $newSum += $f.Length
    }
    $done++
    if ($done % 500 -eq 0 -or $done -eq $total) {
        Write-Host ("  progress: {0}/{1} | {2:N2} MB -> {3:N2} MB ({4:N1}%)" -f $done, $total, ($origSum/1MB), ($newSum/1MB), (100.0*$newSum/[Math]::Max(1,$origSum)))
    }
}

Write-Host "[Images] Packaging $ZipPath ..."
if (Test-Path $ZipPath) { Remove-Item -LiteralPath $ZipPath -Force }
[System.IO.Compression.ZipFile]::CreateFromDirectory($dstRoot, (Join-Path (Get-Location).Path $ZipPath), [System.IO.Compression.CompressionLevel]::Fastest, $false)
$zipMb = (Get-Item $ZipPath).Length / 1MB
$sw.Stop()
Write-Host ("[Images] ALL DONE in {0:N1}s | {1} files | {2:N2} MB -> {3:N2} MB | zip={4:N2} MB" -f $sw.Elapsed.TotalSeconds, $total, ($origSum/1MB), ($newSum/1MB), $zipMb)
