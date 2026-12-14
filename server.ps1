$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$page = 'piano-coach.html'

if (-not (Test-Path (Join-Path $root $page))) {
  Write-Host ""
  Write-Host "  Cannot find $page next to this script."
  Write-Host "  Keep the .bat, server.ps1 and $page in one folder."
  Write-Host ""
  Read-Host "Press Enter to exit"
  exit 1
}

$listener = New-Object System.Net.HttpListener
$port = 0
foreach ($p in 8765..8775) {
  try {
    $listener.Prefixes.Clear()
    $listener.Prefixes.Add("http://localhost:$p/")
    $listener.Start()
    $port = $p
    break
  } catch { }
}

if ($port -eq 0) {
  Write-Host ""
  Write-Host "  Could not open a local port (8765-8775 all busy)."
  Write-Host "  Close other copies of this window and try again."
  Write-Host ""
  Read-Host "Press Enter to exit"
  exit 1
}

$url = "http://localhost:$port/$page"
Write-Host ""
Write-Host "  Piano coach is running."
Write-Host ""
Write-Host "  $url"
Write-Host ""
Write-Host "  Keep this window open while you practice."
Write-Host "  Close it (or press Ctrl+C) to stop the server."
Write-Host ""

try { Start-Process "msedge.exe" $url } catch { try { Start-Process $url } catch { } }

$types = @{ '.html' = 'text/html; charset=utf-8'; '.htm' = 'text/html; charset=utf-8'; '.js' = 'application/javascript; charset=utf-8'; '.css' = 'text/css; charset=utf-8'; '.json' = 'application/json' }

while ($listener.IsListening) {
  try {
    $ctx = $listener.GetContext()
    $rel = [System.Uri]::UnescapeDataString($ctx.Request.Url.LocalPath).TrimStart('/')
    if ([string]::IsNullOrWhiteSpace($rel)) { $rel = $page }
    $full = [System.IO.Path]::GetFullPath((Join-Path $root $rel))
    if (-not $full.StartsWith($root, [StringComparison]::OrdinalIgnoreCase)) {
      $ctx.Response.StatusCode = 403
    } elseif (Test-Path $full -PathType Leaf) {
      $bytes = [System.IO.File]::ReadAllBytes($full)
      $ext = [System.IO.Path]::GetExtension($full).ToLower()
      if ($types.ContainsKey($ext)) { $ctx.Response.ContentType = $types[$ext] }
      $ctx.Response.ContentLength64 = $bytes.Length
      $ctx.Response.OutputStream.Write($bytes, 0, $bytes.Length)
    } else {
      $ctx.Response.StatusCode = 404
    }
    $ctx.Response.Close()
  } catch {
    if (-not $listener.IsListening) { break }
  }
}
