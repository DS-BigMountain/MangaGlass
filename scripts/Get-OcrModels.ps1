[CmdletBinding()]
param([string]$ProjectRoot = (Split-Path -Parent $PSScriptRoot))
$ErrorActionPreference = 'Stop'
$modelsDir = Join-Path $ProjectRoot 'app/src/main/assets/models'
New-Item -ItemType Directory -Force -Path $modelsDir | Out-Null

function Get-Verified([string]$Url, [string]$Path, [string]$Hash, [string]$FallbackUrl = '') {
    if (!(Test-Path -LiteralPath $Path) -or (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash -ne $Hash) {
        $urls = @($Url)
        if ($FallbackUrl) { $urls += $FallbackUrl }
        $downloaded = $false
        $lastError = $null
        foreach ($candidate in $urls) {
            try {
                Invoke-WebRequest -Uri $candidate -OutFile "$Path.download" -UseBasicParsing
                $downloaded = $true
                break
            } catch {
                $lastError = $_
                Remove-Item -LiteralPath "$Path.download" -Force -ErrorAction SilentlyContinue
            }
        }
        if (!$downloaded) { throw $lastError }
        if ((Get-FileHash -LiteralPath "$Path.download" -Algorithm SHA256).Hash -ne $Hash) {
            Remove-Item -LiteralPath "$Path.download" -Force -ErrorAction SilentlyContinue
            throw "OCR model integrity failure: $Path"
        }
        Move-Item -LiteralPath "$Path.download" -Destination $Path -Force
    }
}

$rapid = 'https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv5'
Get-Verified "$rapid/det/ch_PP-OCRv5_det_mobile.onnx" "$modelsDir/det.onnx" '4D97C44A20D30A81AAD087D6A396B08F786C4635742AFC391F6621F5C6AE78AE'
Get-Verified "$rapid/rec/ch_PP-OCRv5_rec_mobile.onnx" "$modelsDir/rec-ja.onnx" '5825FC7EBF84AE7A412BE049820B4D86D77620F204A041697B0494669B1742C5'
Get-Verified "$rapid/rec/en_PP-OCRv5_rec_mobile.onnx" "$modelsDir/rec-en.onnx" 'C3461ADD59BB4323ECBA96A492AB75E06DDA42467C9E3D0C18DB5D1D21924BE8'
Get-Verified "$rapid/rec/korean_PP-OCRv5_rec_mobile.onnx" "$modelsDir/rec-ko.onnx" 'CD6E2EA50F6943CA7271EB8C56A877A5A90720B7047FE9C41A2E541A25773C9B'
Get-Verified "$rapid/cls/ch_PP-LCNet_x1_0_textline_ori_cls_server.onnx" "$modelsDir/cls.onnx" '7D3C02EF6C7DA8AE08B4347CC7695B2081AAE68C325D64375724ECF39C99E743'

$mangaRev = 'd65838996a00ef6b1c73ca3a700d7a8c5fbbef8a'
$mangaBase = "https://huggingface.co/Kellenok/PP-OCRv6_manga/resolve/$mangaRev"
$mangaMirror = "https://hf-mirror.com/Kellenok/PP-OCRv6_manga/resolve/$mangaRev"
Get-Verified "$mangaBase/det/manga_det.onnx" "$modelsDir/manga_det.onnx" '97C434AE8DEAAD83513FB132B605D5085A3AF8FFAC2CB15E2AA096815C206172' "$mangaMirror/det/manga_det.onnx"
Get-Verified "$mangaBase/rec/manga_rec.onnx" "$modelsDir/manga_rec.onnx" '5288BD221A9A047C6B7D1FF56BB98DE8C875FB613DF98EBE8754946448BDA540' "$mangaMirror/rec/manga_rec.onnx"
Get-Verified "$mangaBase/ppocrv6_dict.txt" "$modelsDir/ppocrv6_dict.txt" '4F0F8971ECB95E3A4D278985D6EAAC154413E81FDA0B4C941DB17389580E9E9B' "$mangaMirror/ppocrv6_dict.txt"
Write-Host 'OCR models verified.'
