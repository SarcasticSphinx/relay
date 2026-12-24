# Builds windows\build\Relay.exe, and its installer "Relay for Windows.exe" if NSIS is there. Needs Go; see README.md.
$ErrorActionPreference = 'Stop'
Push-Location $PSScriptRoot
try {
    $root = Split-Path $PSScriptRoot
    $version = [regex]::Match([IO.File]::ReadAllText("$root\mac\Info.plist"), 'ShortVersionString</key><string>([\d.]+)').Groups[1].Value
    Copy-Item "$root\guide\steps.txt", "$root\guide\scenes.txt" ui
    New-Item -ItemType Directory -Force build | Out-Null
    go run ./icon winres/relay.ico
    if ($LASTEXITCODE) { throw 'The icon could not be drawn' }
    go run github.com/tc-hib/go-winres@v0.3.3 make --in winres/winres.json --arch amd64 --out rsrc --product-version "$version.0.0" --file-version "$version.0.0"
    if ($LASTEXITCODE) { throw 'The icon and the manifest could not be made' }
    $env:GOOS = 'windows'; $env:GOARCH = 'amd64'; $env:CGO_ENABLED = '0'
    go build -trimpath -ldflags "-s -w -H windowsgui -X main.appVersion=$version" -o build/Relay.exe .
    if ($LASTEXITCODE) { throw 'Relay could not be built' }
    'Built windows\build\Relay.exe'
    $nsis = @((Get-Command makensis -ErrorAction SilentlyContinue).Source, "${env:ProgramFiles(x86)}\NSIS\makensis.exe") | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
    if ($nsis) {
        & $nsis -V2 "-DVERSION=$version" '-DEXE=build\Relay.exe' '-DICON=winres\relay.ico' '-DOUT=build\Relay for Windows.exe' installer.nsi
        if ($LASTEXITCODE) { throw 'The installer could not be built' }
        'Built windows\build\Relay for Windows.exe'
    } else {
        'No installer, because NSIS is missing: winget install NSIS.NSIS'
    }
} finally {
    Remove-Item Env:GOOS, Env:GOARCH, Env:CGO_ENABLED -ErrorAction SilentlyContinue
    Pop-Location
}
