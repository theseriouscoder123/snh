param([string]$Deck, [string]$OutDir, [switch]$Final)
# Opens the deck in PowerPoint, exports every slide as PNG (and, with -Final, a PDF and a copy with fonts embedded).
$ErrorActionPreference = 'Stop'
New-Item -ItemType Directory -Force $OutDir | Out-Null
Get-ChildItem $OutDir -Filter 'slide*.png' | Remove-Item -Force
$app = New-Object -ComObject PowerPoint.Application
try {
  $p = $app.Presentations.Open($Deck, $true, $false, $false)  # read-only, no window
  $i = 0
  foreach ($s in $p.Slides) { $i++; $s.Export((Join-Path $OutDir ("slide{0:D2}.png" -f $i)), 'PNG', 1600, 900) }
  "exported $i slides"
  if ($Final) {
    $pdf = [IO.Path]::ChangeExtension($Deck, '.pdf')
    $p.SaveAs($pdf, 32)            # ppSaveAsPDF
    "pdf $pdf"
  }
  $p.Close()
  if ($Final) {
    $p2 = $app.Presentations.Open($Deck, $false, $false, $false)
    $emb = $Deck -replace '\.pptx$', '_embedded.pptx'
    $p2.SaveAs($emb, 24, -1)       # ppSaveAsOpenXMLPresentation, EmbedTrueTypeFonts = true
    $p2.Close()
    "embedded $emb"
  }
} finally { $app.Quit() }
