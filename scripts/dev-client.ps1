param(
    [string]$SourceModsDir = "$env:APPDATA\.minecraft\mods",
    [string]$Java25Home = "$env:JAVA_HOME",
    [switch]$IncludeSodium,
    [switch]$IncludeWorldEdit,
    [switch]$IncludeLitematica,
    [switch]$SyncOnly
)

$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
$modDir = Join-Path $repoRoot "mod"
$runModsDir = Join-Path $modDir "run\mods"

if (-not $SyncOnly -and -not (Test-Path (Join-Path $Java25Home "bin\java.exe"))) {
    throw "Java 25 not found at: $Java25Home. Pass -Java25Home <path-to-jdk25>."
}

New-Item -ItemType Directory -Force -Path $runModsDir | Out-Null

# Clean previously synced helper jars (only touch fusetick/run/mods, NEVER touch $SourceModsDir)
Get-ChildItem -Path $runModsDir -Filter "*.jar" -File -ErrorAction SilentlyContinue | Remove-Item -Force

$patterns = @(
    "fabric-carpet-26.3*.jar",
    "carpet-tis-addition-*mc26.3*.jar"
)
if ($IncludeSodium) { $patterns += "sodium-fabric-*mc26.3*.jar" }
if ($IncludeWorldEdit) { $patterns += "worldedit-mod-*.jar" }
if ($IncludeLitematica) {
    $patterns += "malilib-fabric-26.3*.jar"
    $patterns += "litematica-fabric-26.3*.jar"
}

Write-Host "[FuseTick] Syncing isolated debug mods to: $runModsDir"
if (Test-Path $SourceModsDir) {
    foreach ($pat in $patterns) {
        $matches = Get-ChildItem -Path $SourceModsDir -Filter $pat -File -ErrorAction SilentlyContinue
        if (-not $matches) {
            Write-Warning "[FuseTick] Optional debug mod not found for pattern '$pat' in $SourceModsDir (skipping)."
            continue
        }
        foreach ($item in $matches) {
            Copy-Item -Path $item.FullName -Destination (Join-Path $runModsDir $item.Name) -Force
            Write-Host "  + $($item.Name)"
        }
    }
} else {
    Write-Warning "[FuseTick] SourceModsDir '$SourceModsDir' not found; starting with vanilla + Fabric API + FuseTick only."
}

if ($SyncOnly) {
    Write-Host "[FuseTick] SyncOnly complete."
    exit 0
}

$env:JAVA_HOME = $Java25Home
$env:Path = "$Java25Home\bin;$env:Path"

Write-Host "[FuseTick] Launching isolated Minecraft 26.3 client via Gradle runClient..."
Push-Location $modDir
try {
    & .\gradlew.bat runClient --no-daemon
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
