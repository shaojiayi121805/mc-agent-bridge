# 单文件版 mc-agent 构建脚本（构建完成后默认不部署）
# 仓库结构：源码 src/main/java/mcagent/；资源 src/main/resources/；
#          产物 build/mcagent-single.jar；发布件 dist/mcagent-single.jar（需 -Release）
# 用法：
#   pwsh -NoProfile -ExecutionPolicy Bypass -File .\build-single.ps1
#   pwsh -NoProfile -ExecutionPolicy Bypass -File .\build-single.ps1 -MinecraftDir '<你的 .minecraft 目录>'
#   pwsh -NoProfile -ExecutionPolicy Bypass -File .\build-single.ps1 -Deploy      # 显式部署到 mods/ 才部署
#   pwsh -NoProfile -ExecutionPolicy Bypass -File .\build-single.ps1 -Release     # 同时把产物写入 dist/
param(
    [string]$MinecraftDir,
    [string]$InstanceDir,
    [string]$BuildDir = 'build',
    [switch]$Deploy,
    [switch]$Release
)

$ErrorActionPreference = 'Stop'
$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
$SEP  = [IO.Path]::PathSeparator

function JdkTool([string]$dir, [string]$name) {
    $names = @(($name + '.exe'), $name)
    foreach ($n in $names) {
        $p = Join-Path (Join-Path $dir 'bin') $n
        if (Test-Path -LiteralPath $p) { return $p }
    }
    return $null
}

function Find-DirWith([string]$Start, [string]$Marker) {
    $dir = Get-Item -LiteralPath $Start -Force -ErrorAction SilentlyContinue
    while ($dir) {
        if (Test-Path -LiteralPath (Join-Path $dir.FullName $Marker)) { return $dir.FullName }
        $dir = $dir.Parent
    }
    return $null
}

Write-Host ''
Write-Host '============================================================'
Write-Host '  mc-agent 单文件版  -  构建'
Write-Host '============================================================'

# ---- 1/5 JDK
$jdk = $null
if ($env:JAVA_HOME -and (JdkTool $env:JAVA_HOME 'javac')) { $jdk = $env:JAVA_HOME }
if (-not $jdk) {
    foreach ($h in (Join-Path $env:APPDATA '.minecraft\runtime'), (Join-Path $HOME '.minecraft\runtime')) {
        if (-not (Test-Path -LiteralPath $h)) { continue }
        $rt = Get-ChildItem -Force $h -Directory -ErrorAction SilentlyContinue |
              Where-Object { JdkTool $_.FullName 'javac' } | Sort-Object Name -Descending | Select-Object -First 1
        if ($rt) { $jdk = $rt.FullName; break }
    }
}
if (-not $jdk) {
    Write-Host '[错误] 找不到 JDK（需要 25）。设置 JAVA_HOME，或让游戏自带的 runtime 可用。' -ForegroundColor Red
    exit 1
}
$javac = JdkTool $jdk 'javac'
$jarTool = JdkTool $jdk 'jar'
Write-Host ("[1/5] JDK  {0}" -f (& $javac '-version' 2>&1 | Select-Object -First 1))

# ---- 2/5 定位 .minecraft 与实例
if ($MinecraftDir -and -not (Test-Path -LiteralPath $MinecraftDir)) { Write-Host "[错误] -MinecraftDir 不存在: $MinecraftDir" -ForegroundColor Red; exit 1 }
if ($InstanceDir  -and -not (Test-Path -LiteralPath $InstanceDir))  { Write-Host "[错误] -InstanceDir 不存在: $InstanceDir" -ForegroundColor Red; exit 1 }

$inst = if ($InstanceDir) { (Get-Item -LiteralPath $InstanceDir -Force).FullName } else { Find-DirWith $proj 'mods' }
$mc   = if ($MinecraftDir) { (Get-Item -LiteralPath $MinecraftDir -Force).FullName } elseif ($inst) { Find-DirWith $inst 'libraries' } else { $null }
if (-not $mc) {
    foreach ($h in (Join-Path $env:APPDATA '.minecraft'), (Join-Path $HOME '.minecraft')) {
        if (Test-Path -LiteralPath (Join-Path $h 'libraries')) { $mc = $h; break }
    }
}
if (-not $mc) { Write-Host '[错误] 找不到 .minecraft（应含 libraries/），请用 -MinecraftDir 指定。' -ForegroundColor Red; exit 1 }
Write-Host ("      实例目录: {0}" -f $inst)
Write-Host ("      游戏根目录: {0}" -f $mc)

# ---- 2.5/5 依赖完整性校验（清单 deps.json；缺文件或哈希不符直接终止）
$depsManifest = Join-Path $proj 'deps.json'
if (-not (Test-Path -LiteralPath $depsManifest)) {
    Write-Host '[错误] 缺少 deps.json（依赖清单），拒绝构建。' -ForegroundColor Red
    exit 1
}
$deps = (Get-Content -LiteralPath $depsManifest -Raw | ConvertFrom-Json).dependencies
foreach ($d in $deps) {
    $p = Join-Path (Join-Path $proj '.libs\deps') $d.name
    if (-not (Test-Path -LiteralPath $p)) {
        Write-Host ("[错误] 缺少依赖 {0}。先运行：pwsh -NoProfile -File .\tools\fetch-deps.ps1" -f $d.name) -ForegroundColor Red
        exit 1
    }
    $fi = Get-Item -LiteralPath $p
    $h = (Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash
    if ($fi.Length -ne [int64]$d.bytes -or $h -ne $d.sha256) {
        Write-Host ("[错误] 依赖校验失败 {0}：清单 {1} B/{2}，实际 {3} B/{4}" -f `
            $d.name, $d.bytes, $d.sha256, $fi.Length, $h) -ForegroundColor Red
        Write-Host '       修复：pwsh -NoProfile -File .\tools\fetch-deps.ps1' -ForegroundColor Yellow
        exit 1
    }
    Write-Host ("      依赖 OK {0}（{1} B，SHA256 {2}…）" -f $d.name, $fi.Length, $h.Substring(0, 12))
}

# ---- 3/5 组装 classpath
$cp = New-Object System.Collections.Generic.List[string]
# 【2026-11-28 修 P1-10】原来只认 .libs\client-*.jar，而仓库里实际放的是 carpet jar，
# 该分支永远不命中。现在放宽成"任何 >10MB 且不是 carpet 的 jar"，找不到再退回扫 versions。
$vendored = Get-ChildItem -Force (Join-Path $proj '.libs') -Filter '*.jar' -File -ErrorAction SilentlyContinue |
            Where-Object { $_.Length -gt 10MB -and $_.Name -notlike '*carpet*' } |
            Sort-Object Name -Descending | Select-Object -First 1
# 注意：变量名不可用 $profile——那是 PowerShell 自动变量，赋 FileInfo 会被压成裸文件名
$profileJson = if ($inst) {
    Get-ChildItem -Force $inst -Filter '*Fabric*.json' -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notlike '*launcher*' } | Select-Object -First 1
}
if (-not $profileJson) {
    $profileJson = Get-ChildItem -Force (Join-Path $mc 'versions') -Directory -ErrorAction SilentlyContinue |
        ForEach-Object { Get-ChildItem -Force $_.FullName -Filter '*.json' -File -ErrorAction SilentlyContinue |
            Where-Object { $_.BaseName -like '*Fabric*' -and $_.Name -notlike '*launcher*' -and $_.Name -notlike 'fabric_loader_dependencies*' } } |
        Select-Object -First 1
}
$mcVer = if ($profileJson) { ($profileJson.BaseName -split '-Fabric')[0] } else { $null }

$client = if ($vendored) { $vendored.FullName } else { $null }
if (-not $client -and $mcVer) {
    $cand = Join-Path (Join-Path (Join-Path $mc 'versions') $mcVer) ($mcVer + '.jar')
    if ((Test-Path -LiteralPath $cand) -and (Get-Item -Force $cand).Length -gt 10MB) { $client = $cand }
}
if (-not $client) {
    $major = if ($mcVer) { ($mcVer -split '\.')[0] } else { $null }
    $client = Get-ChildItem -Force (Join-Path $mc 'versions') -Recurse -Filter '*.jar' -File -ErrorAction SilentlyContinue |
              Where-Object { $_.Length -gt 10MB -and ($major -eq $null -or $_.BaseName -like "$major.*") } |
              Sort-Object Length -Descending | Select-Object -First 1 | ForEach-Object { $_.FullName }
}
if (-not $client) { Write-Host '[错误] 找不到客户端 jar（同版本号且 >10MB）。' -ForegroundColor Red; exit 1 }
$cp.Add($client)

if ($profileJson) {
    $json = ((Get-Content -LiteralPath $profileJson.FullName) -join "`n") | ConvertFrom-Json
    foreach ($lib in $json.libraries) {
        $rel = $null
        if ($lib.downloads -and $lib.downloads.artifact -and $lib.downloads.artifact.path) {
            $rel = $lib.downloads.artifact.path
        } elseif ($lib.name) {
            $p2 = $lib.name -split ':'
            if ($p2.Count -ge 3) {
                $ext = if ($p2.Count -ge 4) { $p2[3] } else { 'jar' }
                $rel = ($p2[0] -replace '\.', '/') + '/' + $p2[1] + '/' + $p2[2] + '/' + $p2[1] + '-' + $p2[2] + '.' + $ext
            }
        }
        if ($rel) {
            $full = Join-Path (Join-Path $mc 'libraries') ($rel -replace '/', [IO.Path]::DirectorySeparatorChar)
            if (Test-Path -LiteralPath $full) { $cp.Add($full) }
        }
    }
}
foreach ($j in (Get-ChildItem -Force (Join-Path $proj ".libs\deps") -Filter "*.jar" -File -ErrorAction SilentlyContinue)) {
    if ($cp -notcontains $j.FullName) { $cp.Add($j.FullName) }
}
foreach ($j in (Get-ChildItem -Force (Join-Path $proj ".libs") -Filter "*.jar" -File -ErrorAction SilentlyContinue)) {
    if ($cp -notcontains $j.FullName) { $cp.Add($j.FullName) }
}
$carpet = Get-ChildItem -Force (Join-Path $proj 'libs') -Filter '*carpet*.jar' -File -ErrorAction SilentlyContinue |
          Select-Object -First 1
if (-not $carpet -and $inst) {
    $cj = Get-ChildItem -Force (Join-Path $inst 'mods') -Filter 'fabric-carpet-*.jar' -File -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($cj) { $cp.Add($cj.FullName) }
} elseif ($carpet) { $cp.Add($carpet.FullName) }
Write-Host ("[2/5] classpath 共 {0} 项" -f $cp.Count)

# ---- 4/5 编译
$build = if ([IO.Path]::IsPathRooted($BuildDir)) { $BuildDir } else { Join-Path $proj $BuildDir }
if (Test-Path -LiteralPath $build) { Remove-Item -LiteralPath $build -Recurse -Force }
$cls = Join-Path $build 'classes'
New-Item -ItemType Directory -Path $cls -Force | Out-Null
$srcDir = Join-Path $proj 'src\main\java'
$srcFiles = @(Get-ChildItem -LiteralPath $srcDir -Recurse -Filter '*.java' -File | ForEach-Object { $_.FullName })
if ($srcFiles.Count -eq 0) { Write-Host "[错误] 找不到源文件: $srcDir" -ForegroundColor Red; exit 1 }
$cpStr = $cp -join $SEP
Write-Host ("[3/5] 编译中 ... 源文件 {0} 个" -f $srcFiles.Count)
# 【2026-11-28 修 P1-10】--release 原来写 21，与 fabric.mod.json 的 java>=25、
# 脚本注释"需要 JDK 25"口径冲突。统一到 25，避免"声明 25、字节码 21"的错位。
# PS 5.1 在 $ErrorActionPreference='Stop' 下会把 javac 的非致命 stderr Note 变成终止错误；
# 仅在此处临时降级，过滤 Note 后仍以 $LASTEXITCODE 判成败。
$prevEap = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
try {
    & $javac '-J-Duser.language=en' '-J-Duser.country=US' '-encoding' 'UTF-8' '-nowarn' '-proc:none' '--release' '25' '-classpath' $cpStr '-d' $cls $srcFiles 2>&1 |
        Where-Object { $_ -notmatch 'uses or overrides a deprecated API|Recompile with -Xlint' } | ForEach-Object { Write-Host "      $_" }
    $javacCode = $LASTEXITCODE
} finally { $ErrorActionPreference = $prevEap }
if ($javacCode -ne 0) { Write-Host '[错误] 编译失败。' -ForegroundColor Red; exit 1 }

# 资源
$res = Join-Path $proj 'src\main\resources'
Copy-Item -LiteralPath (Join-Path $res 'fabric.mod.json') -Destination $cls -Force
Copy-Item -LiteralPath (Join-Path $res 'mcagent.mixins.json') -Destination $cls -Force
$lic = Join-Path $proj 'LICENSE'
if (Test-Path -LiteralPath $lic) { Copy-Item -LiteralPath $lic -Destination $cls -Force }
# 依赖合并：.libs\deps\*.jar 的类一并写进产物，最终仍是单个 jar（玩家不用另装库）
$depDir = Join-Path $proj '.libs\deps'
if (Test-Path -LiteralPath $depDir) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    foreach ($dj in (Get-ChildItem -LiteralPath $depDir -Filter '*.jar' -File -ErrorAction SilentlyContinue)) {
        $dz = [IO.Compression.ZipFile]::OpenRead($dj.FullName)
        $n = 0
        foreach ($e in $dz.Entries) {
            if ($e.FullName -like 'META-INF/*' -or $e.FullName.EndsWith('/')) { continue }
            $dest = Join-Path $cls $e.FullName
            New-Item -ItemType Directory -Force (Split-Path -Parent $dest) | Out-Null
            [IO.Compression.ZipFileExtensions]::ExtractToFile($e, $dest, $true)
            $n++
        }
        $dz.Dispose()
        Write-Host ("      合并依赖 {0}（{1} 个条目）" -f $dj.Name, $n)
    }
}

# ---- 5/5 打包 + 校验
$jarOut = Join-Path $build 'mcagent-single.jar'
Push-Location $cls
& $jarTool '--create' '--file' $jarOut '.' | Out-Null
Pop-Location
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $jarOut)) { Write-Host '[错误] 打包失败。' -ForegroundColor Red; exit 1 }

Add-Type -AssemblyName System.IO.Compression.FileSystem
$z = [IO.Compression.ZipFile]::OpenRead($jarOut)
$entries = $z.Entries | ForEach-Object { $_.FullName }
$z.Dispose()
$required = @('fabric.mod.json', 'mcagent.mixins.json', 'mcagent/McAgentMod.class', 'mcagent/mixin/ChatHookMixin.class', 'mcagent/LuaSandbox.class', 'org/luaj/vm2/Globals.class')
$missing = $required | Where-Object { $entries -notcontains $_ }
if ($missing.Count -gt 0) { Write-Host ("[错误] jar 缺少条目: {0}" -f ($missing -join ', ')) -ForegroundColor Red; exit 1 }
Write-Host ("[5/5] 产物校验通过（{0} 个条目）" -f $entries.Count)

$size = (Get-Item -LiteralPath $jarOut).Length
$hash = (Get-FileHash -LiteralPath $jarOut -Algorithm SHA256).Hash
Write-Host ''
Write-Host ("  产物: {0}  ({1} 字节)" -f $jarOut, $size)
Write-Host ("  SHA256: {0}" -f $hash)

if ($Release) {
    $distDir = Join-Path $proj 'dist'
    New-Item -ItemType Directory -Path $distDir -Force | Out-Null
    Copy-Item -LiteralPath $jarOut -Destination (Join-Path $distDir 'mcagent-single.jar') -Force
    Write-Host ("  已写入发布件: {0}" -f (Join-Path $distDir 'mcagent-single.jar'))
}

if ($Deploy -and $inst) {
    $modsJar = Join-Path (Join-Path $inst 'mods') 'mcagent.jar'
    Copy-Item -LiteralPath $jarOut -Destination $modsJar -Force
    Write-Host ("  已部署: {0}" -f $modsJar)
} else {
    Write-Host '  未部署（要部署请加 -Deploy；默认只出产物，不动任何实例目录）'
}
