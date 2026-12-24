# Runs the PC's real code against the phone's. Needs Go and a JDK (17 or later). The parts run at the same time.
$ErrorActionPreference = 'Stop'
Push-Location $PSScriptRoot
try {
    go vet .
    if ($LASTEXITCODE) { throw 'go vet found something' }
    # Always the same path, so that Windows Firewall knows it.
    $exe = "$env:TEMP\relaycore.test.exe"
    go test -c -o $exe .
    if ($LASTEXITCODE) { throw 'The tests do not compile' }
    $parts = 'TestToPhones|TestLink|TestWifi', 'TestFromPhones|TestFiles$|TestDifficultFiles|TestPictures', 'TestApp|TestSender'
    # The last run has everything that the others leave out, so no test is forgotten.
    $choices = @($parts | ForEach-Object { "-test.run=$_" }) + "-test.skip=$($parts -join '|')"
    $runs = foreach ($choice in $choices) {
        $out = "$env:TEMP\relay-test-$([array]::IndexOf($choices, $choice)).txt"
        $p = Start-Process $exe -ArgumentList "`"$choice`"", '-test.v', '-test.timeout=120s' -WorkingDirectory $PSScriptRoot -PassThru -WindowStyle Hidden -RedirectStandardOutput $out -RedirectStandardError "$out.err"
        $null = $p.Handle # or its exit code gets lost
        @{ process = $p; out = $out }
    }
    $failed = $false
    foreach ($r in $runs) {
        $r.process.WaitForExit()
        Get-Content -Encoding UTF8 $r.out, "$($r.out).err" | Where-Object { $_ -cmatch 'FAIL|panic|^--- ' }
        $failed = $failed -or $r.process.ExitCode -ne 0
    }
    if ($failed) { throw 'SOMETHING FAILED' }
    'EVERYTHING PASSED'
} finally {
    Pop-Location
}
