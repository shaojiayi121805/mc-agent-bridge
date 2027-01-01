# 按 deps.json 拉取/校验依赖（只动 .libs\deps，不动源码）
# 用法：pwsh -NoProfile -ExecutionPolicy Bypass -File .\tools\fetch-deps.ps1
$ErrorActionPreference = 'Stop'
$proj = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
$manifest = Join-Path $proj 'deps.json'
if (-not (Test-Path -LiteralPath $manifest)) { Write-Host "[错误] 找不到 $manifest" -ForegroundColor Red; exit 1 }
$deps = (Get-Content -LiteralPath $manifest -Raw | ConvertFrom-Json).dependencies
$dir = Join-Path $proj '.libs\deps'
New-Item -ItemType Directory -Force -Path $dir | Out-Null

$bad = 0
foreach ($d in $deps) {
    $target = Join-Path $dir $d.name
    $need = [int64]$d.bytes
    if (Test-Path -LiteralPath $target) {
        $fi = Get-Item -LiteralPath $target
        $h = (Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash
        if ($fi.Length -eq $need -and $h -eq $d.sha256) {
            Write-Host ("[跳过] {0} 已在且校验通过" -f $d.name)
            continue
        }
        Write-Host ("[重取] {0} 校验不符（{1} B / {2}），重新下载" -f $d.name, $fi.Length, $h.Substring(0,12)) -ForegroundColor Yellow
    }
    $tmp = $target + '.part'
    Write-Host ("[下载] {0}" -f $d.url)
    try {
        Invoke-WebRequest -Uri $d.url -OutFile $tmp -UseBasicParsing -TimeoutSec 120
    } catch {
        Write-Host ("[错误] 下载失败：{0}" -f $_.Exception.Message) -ForegroundColor Red
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Force }
        $bad++
        continue
    }
    $fi = Get-Item -LiteralPath $tmp
    $h = (Get-FileHash -LiteralPath $tmp -Algorithm SHA256).Hash
    if ($fi.Length -ne $need -or $h -ne $d.sha256) {
        Write-Host ("[错误] {0} 校验失败：期望 {1} B / {2}，实际 {3} B / {4}" -f $d.name, $need, $d.sha256, $fi.Length, $h) -ForegroundColor Red
        Remove-Item -LiteralPath $tmp -Force
        $bad++
        continue
    }
    Move-Item -LiteralPath $tmp -Destination $target -Force
    Write-Host ("[完成] {0} ({1} B, SHA256 {2}…)" -f $d.name, $fi.Length, $h.Substring(0,12)) -ForegroundColor Green
}
if ($bad -gt 0) { exit 1 }
Write-Host '全部依赖校验通过。' -ForegroundColor Green
