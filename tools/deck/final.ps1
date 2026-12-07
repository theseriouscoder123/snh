param([string]$Deck, [string]$OutDir)
# Final export: a copy with Manrope + Roboto Mono embedded (opens right on PCs without them) and a PDF.
$ErrorActionPreference = 'Stop'
New-Item -ItemType Directory -Force $OutDir | Out-Null
$name = [IO.Path]::GetFileNameWithoutExtension($Deck)
$app = New-Object -ComObject PowerPoint.Application
try {
  $p = $app.Presentations.Open($Deck, $false, $false, $false)
  $pptx = Join-Path $OutDir "$name.pptx"
  $p.SaveAs($pptx, 24, -1)              # ppSaveAsOpenXMLPresentation, EmbedTrueTypeFonts = msoTrue
  "pptx $pptx"
  $pdf = Join-Path $OutDir "$name.pdf"
  $p.SaveCopyAs($pdf, 32)               # ppSaveAsPDF (ExportAsFixedFormat throws a type error over COM)
  "pdf $pdf"
  $p.Close()
} finally { $app.Quit() }
