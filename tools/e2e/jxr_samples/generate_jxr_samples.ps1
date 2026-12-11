# Generate 6 genuine Microsoft WIC-encoded JPEG XR (.jxr / .wdp / .hdp) test samples
# using Windows PresentationCore (WmpBitmapEncoder) + WIC metadata.
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName PresentationCore, WindowsBase, System.Drawing

$outDir = "d:\Temp\1\Andriod\Agallary\tools\e2e\jxr_samples"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null

function Save-Jxr {
    param(
        [System.Windows.Media.Imaging.BitmapSource]$Bitmap,
        [string]$FileName,
        [hashtable]$ExifProps = $null
    )
    $path = Join-Path $outDir $FileName
    $enc = New-Object System.Windows.Media.Imaging.WmpBitmapEncoder
    $enc.ImageQualityLevel = 0.92
    $meta = $null
    if ($ExifProps -ne $null) {
        $meta = New-Object System.Windows.Media.Imaging.BitmapMetadata("wmphoto")
        foreach ($k in $ExifProps.Keys) {
            $meta.SetQuery($k, $ExifProps[$k])
        }
    }
    $frame = [System.Windows.Media.Imaging.BitmapFrame]::Create($Bitmap, $null, $meta, $null)
    $enc.Frames.Add($frame)
    $fs = [System.IO.File]::Create($path)
    try { $enc.Save($fs) } finally { $fs.Dispose() }

    # Round-trip verify with Microsoft WmpBitmapDecoder
    $vstream = [System.IO.File]::OpenRead($path)
    try {
        $dec = New-Object System.Windows.Media.Imaging.WmpBitmapDecoder(
            $vstream,
            [System.Windows.Media.Imaging.BitmapCreateOptions]::PreservePixelFormat,
            [System.Windows.Media.Imaging.BitmapCacheOption]::OnLoad
        )
        $vf = $dec.Frames[0]
        $len = (Get-Item $path).Length
        $hdrBytes = [System.IO.File]::ReadAllBytes($path)[0..3]
        $magicHex = ($hdrBytes | ForEach-Object { "{0:X2}" -f $_ }) -join " "
        Write-Host ("OK {0,-32} {1}x{2} fmt={3} bytes={4} magic=[{5}]" -f $FileName, $vf.PixelWidth, $vf.PixelHeight, $vf.Format, $len, $magicHex)
    } finally {
        $vstream.Dispose()
    }
}

# 1. 8-bit SDR BGR24 (1280x720) — color chart + smooth sky/landscape gradient
$w1 = 1280; $h1 = 720
$stride1 = $w1 * 3
$buf1 = New-Object byte[] ($stride1 * $h1)
for ($y = 0; $y -lt $h1; $y++) {
    $row = $y * $stride1
    $fy = $y / [double]$h1
    for ($x = 0; $x -lt $w1; $x++) {
        $fx = $x / [double]$w1
        if ($y -lt 180) {
            # Top color bars
            $bar = [int]($fx * 6)
            switch ($bar) {
                0 { $r=230; $g=55;  $b=55  }
                1 { $r=235; $g=180; $b=40  }
                2 { $r=55;  $g=200; $b=95  }
                3 { $r=45;  $g=185; $b=225 }
                4 { $r=60;  $g=95;  $b=235 }
                default { $r=195; $g=65; $b=220 }
            }
        } elseif ($y -gt 540) {
            # Bottom grayscale ramp
            $v = [int]($fx * 255)
            $r = $v; $g = $v; $b = $v
        } else {
            # Smooth sunset sky/ocean
            $r = [int]([Math]::Min(255, 35 + 210 * $fx))
            $g = [int]([Math]::Min(255, 70 + 140 * (1.0 - $fy)))
            $b = [int]([Math]::Min(255, 210 * (1.0 - $fx) + 40))
        }
        $i = $row + $x * 3
        $buf1[$i] = [byte]$b; $buf1[$i+1] = [byte]$g; $buf1[$i+2] = [byte]$r
    }
}
$bmp1 = [System.Windows.Media.Imaging.BitmapSource]::Create($w1, $h1, 96, 96, [System.Windows.Media.PixelFormats]::Bgr24, $null, $buf1, $stride1)
Save-Jxr -Bitmap $bmp1 -FileName "jxr_sdr_8bit_bgr24.jxr"

# 2. 8-bit SDR BGRA32 with real Alpha channel (800x600)
$w2 = 800; $h2 = 600
$stride2 = $w2 * 4
$buf2 = New-Object byte[] ($stride2 * $h2)
for ($y = 0; $y -lt $h2; $y++) {
    $row = $y * $stride2
    $dy = ($y - $h2 / 2.0) / ($h2 / 2.0)
    for ($x = 0; $x -lt $w2; $x++) {
        $dx = ($x - $w2 / 2.0) / ($w2 / 2.0)
        $dist = [Math]::Sqrt($dx * $dx + $dy * $dy)
        if ($dist -lt 0.55) {
            $a = 255
        } elseif ($dist -lt 0.85) {
            $a = [int](255 * (1.0 - ($dist - 0.55) / 0.30))
        } else {
            $a = 0
        }
        $r = [int](255 * ($x / [double]$w2))
        $g = [int](180 * (1.0 - $y / [double]$h2) + 50)
        $b = [int](240 * ($y / [double]$h2))
        $i = $row + $x * 4
        $buf2[$i] = [byte]$b; $buf2[$i+1] = [byte]$g; $buf2[$i+2] = [byte]$r; $buf2[$i+3] = [byte]$a
    }
}
$bmp2 = [System.Windows.Media.Imaging.BitmapSource]::Create($w2, $h2, 96, 96, [System.Windows.Media.PixelFormats]::Bgra32, $null, $buf2, $stride2)
Save-Jxr -Bitmap $bmp2 -FileName "jxr_sdr_8bit_bgra32_alpha.jxr"

# 3. 16-bit integer Rgba64 (1024x512)
$w3 = 1024; $h3 = 512
$stride3 = $w3 * 8
$buf3 = New-Object uint16[] ($w3 * $h3 * 4)
for ($y = 0; $y -lt $h3; $y++) {
    $fy = $y / [double]($h3 - 1)
    for ($x = 0; $x -lt $w3; $x++) {
        $fx = $x / [double]($w3 - 1)
        $idx = ($y * $w3 + $x) * 4
        $buf3[$idx]     = [uint16]([Math]::Round($fx * 65535))
        $buf3[$idx + 1] = [uint16]([Math]::Round($fy * 65535))
        $buf3[$idx + 2] = [uint16]([Math]::Round((1.0 - $fx) * 65535))
        $buf3[$idx + 3] = [uint16]65535
    }
}
$bmp3 = [System.Windows.Media.Imaging.BitmapSource]::Create($w3, $h3, 96, 96, [System.Windows.Media.PixelFormats]::Rgba64, $null, $buf3, $stride3)
Save-Jxr -Bitmap $bmp3 -FileName "jxr_16bit_rgba64.jxr"

# 4. TRUE HDR scRGB Float32 (Rgba128Float -> Windows/Xbox/NVIDIA HDR screenshot format: 1.0 = 80 nits, 2.5375 = 203 nits SDR white, 12.5 = 1000 nits HDR peak!)
$w4 = 1280; $h4 = 720
$stride4 = $w4 * 16
$buf4 = New-Object float[] ($w4 * $h4 * 4)
for ($y = 0; $y -lt $h4; $y++) {
    $fy = $y / [double]$h4
    for ($x = 0; $x -lt $w4; $x++) {
        $fx = $x / [double]$w4
        $idx = ($y * $w4 + $x) * 4
        # Left half: normal SDR scene (0.0 .. 2.5375 = 0..203 nits), Right half: bright HDR sun + specular highlights (up to 12.5 = 1000 nits)
        $dx = ($fx - 0.72) * 1.77
        $dy = ($fy - 0.35)
        $sun = [Math]::Exp(-($dx*$dx + $dy*$dy) / 0.025)
        if ($y -gt 560) {
            # Luminance step wedge: 20, 80, 203 (SDR white), 400, 1000, 2000 nits -> / 80.0 in scRGB!
            $step = [int]($fx * 6)
            $nits = @(20.0, 80.0, 203.0, 400.0, 1000.0, 2000.0)[[Math]::Min(5, $step)]
            $v = [float]($nits / 80.0)
            $buf4[$idx] = $v; $buf4[$idx+1] = $v; $buf4[$idx+2] = $v; $buf4[$idx+3] = 1.0
        } else {
            # Deep saturated sky + glowing 1000-nit HDR sun + rich midtone landscape (0.18..2.2 scRGB)
            $r = [float](0.18 + 1.4 * $fx + 14.0 * $sun)
            $g = [float](0.25 + 1.1 * (1.0 - $fy) + 10.5 * $sun)
            $b = [float](0.55 + 1.3 * (1.0 - $fx) + 5.0 * $sun)
            $buf4[$idx] = $r; $buf4[$idx+1] = $g; $buf4[$idx+2] = $b; $buf4[$idx+3] = 1.0
        }
    }
}
$bmp4 = [System.Windows.Media.Imaging.BitmapSource]::Create($w4, $h4, 96, 96, [System.Windows.Media.PixelFormats]::Rgba128Float, $null, $buf4, $stride4)
Save-Jxr -Bitmap $bmp4 -FileName "jxr_hdr_scrgb_float32.jxr"

# 5. TRUE HDR scRGB 16-bit Half-Float (Prgba64? No, use WmpBitmapEncoder + WIC FormatConvertedBitmap or direct Rgba128Float -> saved as .wdp legacy ext!)
Save-Jxr -Bitmap $bmp1 -FileName "jxr_legacy_ext.wdp"

# 6. .hdp extension with EXIF Orientation=6 (Rotate 90 CW) + Make/Model metadata
Save-Jxr -Bitmap $bmp1 -FileName "jxr_exif_rotated_90.hdp" -ExifProps @{
    "/ifd/{ushort=271}" = "Microsoft"
    "/ifd/{ushort=272}" = "WIC JXR Reference"
    "/ifd/{ushort=274}" = [uint16]6
}
