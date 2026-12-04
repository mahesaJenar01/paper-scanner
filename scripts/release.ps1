Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$appName = 'Paper Scanner'
$appSlug = 'paper-scanner'
$appId = 'com.mahesajenar.paperscanner'
$prereleaseIdentifier = '(?:0|[1-9][0-9]*|[0-9]*[A-Za-z-][0-9A-Za-z-]*)'
$versionPattern = '(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)' +
    "(?:-${prereleaseIdentifier}(?:\.${prereleaseIdentifier})*)?" +
    '(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?'

function Get-ReleaseFiles([string]$directory) {
    $pattern = '^' + [regex]::Escape($appSlug) + '-(?<name>' + $versionPattern + ')-(?<code>[1-9][0-9]{0,9})\.apk$'
    foreach ($file in Get-ChildItem -LiteralPath $directory -File -Force) {
        if ($file.Name -cmatch $pattern -and [long]$Matches.code -le 2100000000) {
            [pscustomobject]@{ Path = $file.FullName; Name = $file.Name; Code = [long]$Matches.code }
        }
    }
}

function Install-Release([string]$apk, [string]$dist, [string]$fileName,
                         [long]$candidateCode, [string]$versionFile,
                         [string]$originalVersion, [string]$updatedVersion) {
    [void][IO.Directory]::CreateDirectory($dist)
    $finalApk = Join-Path $dist $fileName
    if (Test-Path -LiteralPath $finalApk) {
        throw "Release APK already exists: $finalApk"
    }
    $previous = @(Get-ReleaseFiles $dist | Sort-Object Code, Name -Descending)
    if ($previous.Count -gt 0 -and $previous[0].Code -ge $candidateCode) {
        throw 'The next versionCode must be higher than all existing Paper Scanner APKs in dist.'
    }

    $attempt = [guid]::NewGuid().ToString('N')
    $transaction = Join-Path $dist ".release-$attempt"
    $versionTemp = Join-Path ([IO.Path]::GetDirectoryName($versionFile)) ".version-$attempt.tmp"
    $versionBackup = Join-Path $transaction 'version.properties.backup'
    $stagedApk = Join-Path $transaction 'new.apk'
    $encoding = [Text.Encoding]::GetEncoding(28591)
    $pruned = [Collections.Generic.List[object]]::new()
    $published = $false
    $keepRecovery = $false
    [void][IO.Directory]::CreateDirectory($transaction)
    try {
        [IO.File]::Copy($apk, $stagedApk)
        [IO.File]::WriteAllText($versionTemp, $updatedVersion, $encoding)
        foreach ($release in ($previous | Select-Object -Skip 2)) {
            $backup = Join-Path $transaction $release.Name
            [IO.File]::Copy($release.Path, $backup)
            try {
                [IO.File]::Delete($release.Path)
            } catch {
                throw "Could not remove old APK '$($release.Path)'. Close any program using it and retry. $($_.Exception.Message)"
            }
            $pruned.Add([pscustomobject]@{ Original = $release.Path; Backup = $backup })
        }
        if ([IO.File]::ReadAllText($versionFile, $encoding) -cne $originalVersion) {
            throw 'version.properties changed during the build. Run the release again with the new values.'
        }
        # File.Move fails if the destination exists, including if another process creates it.
        [IO.File]::Move($stagedApk, $finalApk)
        $published = $true
        [IO.File]::Replace($versionTemp, $versionFile, $versionBackup)
    } catch {
        $failure = $_
        $recoveryErrors = [Collections.Generic.List[string]]::new()
        if ([IO.File]::Exists($versionBackup)) {
            try { [IO.File]::Copy($versionBackup, $versionFile, $true) } catch { $recoveryErrors.Add($_.Exception.Message) }
        }
        if ($published) {
            try { [IO.File]::Delete($finalApk) } catch { $recoveryErrors.Add($_.Exception.Message) }
        }
        foreach ($entry in $pruned) {
            try { [IO.File]::Move($entry.Backup, $entry.Original) } catch { $recoveryErrors.Add($_.Exception.Message) }
        }
        if ($recoveryErrors.Count -gt 0) {
            $keepRecovery = $true
            throw "$($failure.Exception.Message) Rollback needs attention. Backups are in '$transaction'. $($recoveryErrors -join ' ')"
        }
        throw $failure
    } finally {
        if ([IO.File]::Exists($versionTemp)) {
            [IO.File]::Delete($versionTemp)
        }
        if (!$keepRecovery) {
            try {
                foreach ($temporary in Get-ChildItem -LiteralPath $transaction -File -Force) {
                    Remove-Item -LiteralPath $temporary.FullName -Force
                }
                [IO.Directory]::Delete($transaction)
            } catch {
                Write-Warning "Could not clean up release staging at '$transaction'. $($_.Exception.Message)"
            }
        }
    }
    return $finalApk
}

function Get-AndroidTools([string]$root) {
    $sdk = $env:ANDROID_HOME
    if (!$sdk) { $sdk = $env:ANDROID_SDK_ROOT }
    $local = Join-Path $root 'local.properties'
    if (Test-Path -LiteralPath $local -PathType Leaf) {
        $line = Get-Content -LiteralPath $local | Where-Object { $_ -match '^\s*sdk\.dir\s*=' } | Select-Object -Last 1
        if ($line) {
            $sdk = ($line -split '=', 2)[1].Trim().Replace('\:', ':').Replace('\\', '\').Replace('\ ', ' ')
        }
    }
    if (!$sdk) {
        throw 'Set ANDROID_HOME or sdk.dir in local.properties to the Android SDK location.'
    }
    $buildTools = Join-Path $sdk 'build-tools\36.0.0'
    $signer = Join-Path $buildTools 'apksigner.bat'
    $aapt = Join-Path $buildTools 'aapt.exe'
    if (!(Test-Path -LiteralPath $signer -PathType Leaf) -or !(Test-Path -LiteralPath $aapt -PathType Leaf)) {
        throw "Install Android SDK Build-Tools 36.0.0 to verify the release APK. Checked '$buildTools'."
    }
    return @{ Signer = $signer; Aapt = $aapt }
}

function Invoke-Release([string]$root) {
    $lock = $null
    try {
        try {
            $lock = [IO.File]::Open((Join-Path $root '.release.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
        } catch {
            throw 'Could not acquire the release lock. Check for another release running in this project.'
        }
        $versionFile = Join-Path $root 'version.properties'
        $encoding = [Text.Encoding]::GetEncoding(28591)
        $original = [IO.File]::ReadAllText($versionFile, $encoding)
        $codePattern = '(?m)^versionCode=([1-9][0-9]{0,9})(?=\r?$)'
        $codeMatch = [regex]::Matches($original, $codePattern)
        $nameMatch = [regex]::Matches($original, "(?m)^versionName=($versionPattern)(?=\r?$)")
        $definedCodes = [regex]::Matches($original, '(?m)^[ \t]*versionCode(?:[ \t:=]|$)')
        $definedNames = [regex]::Matches($original, '(?m)^[ \t]*versionName(?:[ \t:=]|$)')
        if ($codeMatch.Count -ne 1 -or $definedCodes.Count -ne 1 -or
                [long]$codeMatch[0].Groups[1].Value -ge 2100000000) {
            throw 'version.properties must contain one versionCode from 1 to 2099999999.'
        }
        if ($nameMatch.Count -ne 1 -or $definedNames.Count -ne 1 -or $nameMatch[0].Groups[1].Value.Length -gt 80) {
            throw 'version.properties must contain one filename-safe semantic versionName of up to 80 characters.'
        }
        $name = $nameMatch[0].Groups[1].Value
        $code = [long]$codeMatch[0].Groups[1].Value + 1
        $updated = [regex]::Replace($original, $codePattern, "versionCode=$code")
        $fileName = "$appSlug-$name-$code.apk"
        $dist = Join-Path $root 'dist'
        if (Test-Path -LiteralPath (Join-Path $dist $fileName)) {
            throw "Release APK already exists: $fileName"
        }
        if (!(Test-Path -LiteralPath (Join-Path $root 'keystore.properties') -PathType Leaf)) {
            throw 'Missing keystore.properties. See BUILDING.md for release signing setup.'
        }
        $tools = Get-AndroidTools $root
        & (Join-Path $root 'gradlew.bat') :app:assembleRelease "-PpaperScannerReleaseCode=$code" --console=plain
        if ($LASTEXITCODE -ne 0) {
            throw "Gradle release build failed (exit $LASTEXITCODE)."
        }

        $output = Join-Path $root 'app\build\outputs\apk\release'
        $metadata = Get-Content -LiteralPath (Join-Path $output 'output-metadata.json') -Raw | ConvertFrom-Json
        $releaseElements = @($metadata.elements | Where-Object {
            $_.versionCode -eq $code -and $_.versionName -ceq $name -and @($_.filters).Count -eq 0
        })
        if ($metadata.variantName -cne 'release' -or $metadata.applicationId -cne $appId -or
                $releaseElements.Count -ne 1 -or $releaseElements[0].outputFile -cnotmatch '^[\w.-]+\.apk$') {
            throw 'Gradle did not report one release APK with the expected application ID and version.'
        }
        $apk = Join-Path $output $releaseElements[0].outputFile
        if (!(Test-Path -LiteralPath $apk -PathType Leaf) -or (Get-Item -LiteralPath $apk).Length -eq 0) {
            throw 'The release APK is missing or empty.'
        }
        # Verify a private snapshot so another Gradle invocation cannot change the verified APK.
        $snapshot = Join-Path $output ('.verify-' + [guid]::NewGuid().ToString('N') + '.apk')
        try {
            [IO.File]::Copy($apk, $snapshot)
            & $tools.Signer verify --verbose --print-certs $snapshot
            if ($LASTEXITCODE -ne 0) {
                throw 'Android apksigner rejected the release APK.'
            }
            $badging = & $tools.Aapt dump badging $snapshot
            if ($LASTEXITCODE -ne 0 -or
                    !($badging | Where-Object { $_.StartsWith("package: name='$appId' versionCode='$code' versionName='$name'") })) {
                throw 'The APK manifest does not contain the expected application ID and version.'
            }

            $path = Install-Release $snapshot $dist $fileName $code $versionFile $original $updated
        } finally {
            try { [IO.File]::Delete($snapshot) } catch { Write-Warning "Could not remove APK verification copy '$snapshot'." }
        }
        Write-Host ""
        Write-Host "APK: $path"
        Write-Host "versionName: $name"
        Write-Host "versionCode: $code"
        Write-Host "From the GitHub repository checkout, publish using:"
        Write-Host ('gh release create v{0} "dist\{1}" --title "v{0}" --notes "{2} {0} (build {3})"' -f $name, $fileName, $appName, $code)
    } finally {
        if ($null -ne $lock) { $lock.Dispose() }
    }
}

# Dot-sourcing loads the functions for isolated retention verification.
if ($MyInvocation.InvocationName -ne '.') {
    try {
        Invoke-Release (Split-Path -Parent $PSScriptRoot)
    } catch {
        [Console]::Error.WriteLine("Release failed: $($_.Exception.Message)")
        exit 1
    }
}
