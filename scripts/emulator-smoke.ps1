[CmdletBinding()]
param(
    [string]$Serial = "emulator-5554",
    [string]$Package = "com.thomrnowtea.livetracks.debug",
    [string]$Activity = "com.thomrnowtea.livetracks.MainActivity",
    [string]$Apk = "app/build/outputs/apk/debug/app-debug.apk",
    [string]$Avd,
    [switch]$Install,
    [switch]$ExercisePlayback,
    [switch]$ExerciseContinuousPlayback
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

function Resolve-Adb {
    $command = Get-Command adb -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }

    $sdkRoot = @($env:ANDROID_SDK_ROOT, $env:ANDROID_HOME) |
        Where-Object { -not [string]::IsNullOrWhiteSpace($_) } |
        Select-Object -First 1
    if ($sdkRoot) {
        $candidate = Join-Path $sdkRoot "platform-tools/adb.exe"
        if (Test-Path -LiteralPath $candidate) { return $candidate }
    }

    throw "adb was not found. Add Android SDK platform-tools to PATH or set ANDROID_SDK_ROOT."
}

$script:Adb = Resolve-Adb

function Resolve-Emulator {
    $command = Get-Command emulator -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }
    $sdkRoot = Split-Path (Split-Path $script:Adb -Parent) -Parent
    $candidate = Join-Path $sdkRoot "emulator/emulator.exe"
    if (Test-Path -LiteralPath $candidate) { return $candidate }
    throw "Android Emulator was not found beside the resolved SDK."
}

function Invoke-Adb {
    param(
        [Parameter(Mandatory)] [string[]]$Arguments,
        [switch]$AllowFailure
    )

    $output = & $script:Adb -s $Serial @Arguments 2>&1
    $exitCode = $LASTEXITCODE
    $text = ($output | ForEach-Object { $_.ToString() }) -join "`n"
    if ($exitCode -ne 0 -and -not $AllowFailure) {
        throw "adb $($Arguments -join ' ') failed ($exitCode): $text"
    }
    return $text.Trim()
}

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw "SMOKE FAILED: $Message" }
}

function Get-Bounds {
    param([System.Xml.XmlElement]$Node)
    $match = [regex]::Match($Node.GetAttribute("bounds"), '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$')
    if (-not $match.Success) { throw "Invalid UI bounds: $($Node.GetAttribute('bounds'))" }
    [pscustomobject]@{
        Left = [int]$match.Groups[1].Value
        Top = [int]$match.Groups[2].Value
        Right = [int]$match.Groups[3].Value
        Bottom = [int]$match.Groups[4].Value
        Width = [int]$match.Groups[3].Value - [int]$match.Groups[1].Value
        Height = [int]$match.Groups[4].Value - [int]$match.Groups[2].Value
    }
}

function Get-Window {
    for ($attempt = 0; $attempt -lt 12; $attempt++) {
        $dumpPath = "/sdcard/livetracks-smoke-$PID-$attempt.xml"
        try {
            $dump = Invoke-Adb -Arguments @("shell", "uiautomator", "dump", $dumpPath) -AllowFailure
            if ($dump -notmatch "dumped to") {
                Start-Sleep -Milliseconds 300
                continue
            }
            $raw = Invoke-Adb -Arguments @("exec-out", "cat", $dumpPath) -AllowFailure
            if ($raw.StartsWith("<?xml")) {
                try { return [xml]$raw } catch { }
            }
        } finally {
            Invoke-Adb -Arguments @("shell", "rm", "-f", $dumpPath) -AllowFailure | Out-Null
        }
        Start-Sleep -Milliseconds 300
    }
    throw "Unable to read the Android UI hierarchy."
}

function Get-NodeByDescription {
    param([xml]$Window, [string]$Description, [switch]$Optional)
    $escaped = $Description.Replace("'", "&apos;")
    $node = $Window.SelectSingleNode("//node[@content-desc='$escaped']")
    if (-not $node -and -not $Optional) { throw "UI control '$Description' was not found." }
    return $node
}

function Get-NodeByAnyDescription {
    param([xml]$Window, [string[]]$Descriptions, [switch]$Optional)
    foreach ($description in $Descriptions) {
        $node = Get-NodeByDescription -Window $Window -Description $description -Optional
        if ($node) { return $node }
    }
    if (-not $Optional) { throw "None of these UI controls were found: $($Descriptions -join ', ')" }
    return $null
}

function Click-Node {
    param([System.Xml.XmlElement]$Node)
    $bounds = Get-Bounds $Node
    $x = [int](($bounds.Left + $bounds.Right) / 2)
    $y = [int](($bounds.Top + $bounds.Bottom) / 2)
    Invoke-Adb -Arguments @("shell", "input", "tap", $x.ToString(), $y.ToString()) | Out-Null
    Start-Sleep -Milliseconds 450
}

function Click-Description {
    param([string[]]$Descriptions)
    $window = Get-Window
    Click-Node (Get-NodeByAnyDescription -Window $window -Descriptions $Descriptions)
}

function Assert-AnyText {
    param([xml]$Window, [string[]]$Texts, [string]$Context)
    $found = $false
    foreach ($node in $Window.SelectNodes("//node")) {
        if ($Texts -contains $node.GetAttribute("text")) { $found = $true; break }
    }
    Assert-True $found "$Context did not expose any expected label: $($Texts -join ', ')"
}

function Test-TransportAdvanced {
    param([xml]$Window)
    foreach ($node in $Window.SelectNodes("//node")) {
        $text = $node.GetAttribute("text")
        if ($text -match '^(\d{2}):(\d{2})\s*/') {
            $elapsedSeconds = [int]$Matches[1] * 60 + [int]$Matches[2]
            if ($elapsedSeconds -gt 0) { return $true }
        }
    }
    return $false
}

function Wait-ForRotation {
    param([int]$Rotation)
    $deadline = (Get-Date).AddSeconds(60)
    $lastRotation = $null
    $lastNavigation = @()
    do {
        $window = Get-Window
        $lastRotation = [int]$window.hierarchy.rotation
        $navigationReady = $window.SelectSingleNode(
            "//node[@package='$Package' and (@content-desc='SHOWS' or @content-desc='LISTA' or @content-desc='SETLIST')]"
        )
        if ([int]$window.hierarchy.rotation -eq $Rotation -and $null -ne $navigationReady) { return $window }
        $lastNavigation = @($window.SelectNodes("//node[@package='$Package' and string-length(@content-desc) > 0]") |
            ForEach-Object { $_.GetAttribute("content-desc") } |
            Select-Object -Unique)
        Start-Sleep -Milliseconds 300
    } while ((Get-Date) -lt $deadline)
    throw "Display did not reach rotation $Rotation with LiveTracks navigation ready. Last rotation=$lastRotation; controls=$($lastNavigation -join ', ')."
}

function Assert-NavigationGrid {
    param([xml]$Window, [ValidateSet("portrait", "landscape")] [string]$Orientation)
    $destinations = @(
        @("SHOWS"),
        @("LISTA", "SETLIST"),
        @("STEMS", "PISTA", "TRACK"),
        @("AJUSTES", "SETTINGS")
    )
    $bounds = foreach ($labels in $destinations) {
        Get-Bounds (Get-NodeByAnyDescription -Window $Window -Descriptions $labels)
    }

    foreach ($item in $bounds) {
        Assert-True ($item.Width -ge 88 -and $item.Height -ge 88) "$Orientation navigation target is smaller than a safe touch target."
    }

    if ($Orientation -eq "portrait") {
        $topSpread = ($bounds.Top | Measure-Object -Maximum -Minimum)
        $heightSpread = ($bounds.Height | Measure-Object -Maximum -Minimum)
        Assert-True (($topSpread.Maximum - $topSpread.Minimum) -le 4) "portrait navigation is not a single row."
        Assert-True (($heightSpread.Maximum - $heightSpread.Minimum) -le 4) "portrait navigation cells do not share a height."
        for ($index = 1; $index -lt $bounds.Count; $index++) {
            Assert-True ($bounds[$index].Left -gt $bounds[$index - 1].Left) "portrait navigation order is not left-to-right."
        }
    } else {
        $leftSpread = ($bounds.Left | Measure-Object -Maximum -Minimum)
        $widthSpread = ($bounds.Width | Measure-Object -Maximum -Minimum)
        Assert-True (($leftSpread.Maximum - $leftSpread.Minimum) -le 4) "landscape navigation is not a single rail."
        Assert-True (($widthSpread.Maximum - $widthSpread.Minimum) -le 4) "landscape navigation cells do not share a width."
        for ($index = 1; $index -lt $bounds.Count; $index++) {
            Assert-True ($bounds[$index].Top -gt $bounds[$index - 1].Top) "landscape navigation order is not top-to-bottom."
        }
    }
}

function Assert-WorkspaceSmoke {
    param([ValidateSet("portrait", "landscape")] [string]$Orientation)

    Click-Description @("SHOWS")
    $window = Get-Window
    Assert-AnyText -Window $window -Texts @("Proyectos", "Projects", "Sin proyectos", "No projects") -Context "$Orientation project workspace"

    Click-Description @("LISTA", "SETLIST")
    $window = Get-Window
    Assert-AnyText -Window $window -Texts @("Playlist", "Lista", "Sin proyecto", "No project") -Context "$Orientation playlist workspace"

    Click-Description @("STEMS", "PISTA", "TRACK")
    $window = Get-Window
    $trackAvailable = (Get-NodeByAnyDescription -Window $window -Descriptions @("Metrónomo", "Metronome", "Timeline", "Línea de tiempo", "Mixer", "Consola") -Optional) -ne $null
    if (-not $trackAvailable) {
        Assert-AnyText -Window $window -Texts @(
            "SIN PISTA MASTER", "NO MASTER TRACK", "Sin pista", "No track", "Selecciona una pista", "Select a track"
        ) -Context "$Orientation track workspace"
    }

    Click-Description @("AJUSTES", "SETTINGS")
    $window = Get-Window
    Assert-AnyText -Window $window -Texts @("General", "GENERAL", "Ajustes", "Settings") -Context "$Orientation settings workspace"
}

function Assert-NoRuntimeCrash {
    $javaLog = Invoke-Adb -Arguments @("logcat", "-d", "-v", "brief", "AndroidRuntime:E", "*:S") -AllowFailure
    $crashLog = Invoke-Adb -Arguments @("logcat", "-b", "crash", "-d", "-v", "brief") -AllowFailure
    $log = "$javaLog`n$crashLog"
    $escapedPackage = [regex]::Escape($Package)
    $belongsToTarget = $log -match "Process: *$escapedPackage," -or
        $log -match "Cmdline: *$escapedPackage(?![A-Za-z0-9._])" -or
        $log -match ">>> *$escapedPackage *<<<"
    Assert-True (-not $belongsToTarget) "LiveTracks reported a fatal exception.`n$log"
}

$previousAccelerometer = $null
$previousRotation = $null
try {
    $state = Invoke-Adb -Arguments @("get-state") -AllowFailure
    if ($state -ne "device" -and -not [string]::IsNullOrWhiteSpace($Avd)) {
        $emulator = Resolve-Emulator
        Start-Process -FilePath $emulator -ArgumentList @("-avd", $Avd, "-no-snapshot-load") -WindowStyle Hidden | Out-Null
        for ($attempt = 0; $attempt -lt 120; $attempt++) {
            Start-Sleep -Seconds 1
            $state = Invoke-Adb -Arguments @("get-state") -AllowFailure
            if ($state -eq "device" -and (Invoke-Adb -Arguments @("shell", "getprop", "sys.boot_completed") -AllowFailure) -eq "1") { break }
        }
    }
    Assert-True ($state -eq "device") "device '$Serial' is not ready."
    Assert-True ((Invoke-Adb -Arguments @("shell", "getprop", "sys.boot_completed")) -eq "1") "device '$Serial' has not completed boot."

    if ($Install) {
        $resolvedApk = (Resolve-Path -LiteralPath $Apk).Path
        Invoke-Adb -Arguments @("install", "-r", $resolvedApk) | Out-Host
    }

    $previousAccelerometer = Invoke-Adb -Arguments @("shell", "settings", "get", "system", "accelerometer_rotation") -AllowFailure
    $previousRotation = Invoke-Adb -Arguments @("shell", "settings", "get", "system", "user_rotation") -AllowFailure
    Invoke-Adb -Arguments @("logcat", "-b", "all", "-c") | Out-Null
    Invoke-Adb -Arguments @("shell", "settings", "put", "system", "accelerometer_rotation", "0") | Out-Null
    Invoke-Adb -Arguments @("shell", "am", "force-stop", $Package) | Out-Null
    Invoke-Adb -Arguments @("shell", "am", "start", "-W", "-n", "$Package/$Activity") | Out-Null

    Invoke-Adb -Arguments @("shell", "wm", "user-rotation", "lock", "0") | Out-Null
    $portrait = Wait-ForRotation 0
    Assert-NavigationGrid -Window $portrait -Orientation portrait
    Assert-WorkspaceSmoke -Orientation portrait
    Assert-NoRuntimeCrash
    Write-Host "PASS portrait navigation and workspace smoke" -ForegroundColor Green

    Invoke-Adb -Arguments @("shell", "wm", "user-rotation", "lock", "1") | Out-Null
    $landscape = Wait-ForRotation 1
    Assert-NavigationGrid -Window $landscape -Orientation landscape
    Assert-WorkspaceSmoke -Orientation landscape
    Assert-NoRuntimeCrash
    Write-Host "PASS landscape navigation and workspace smoke" -ForegroundColor Green

    if ($ExercisePlayback -or $ExerciseContinuousPlayback) {
        Click-Description @("LISTA", "SETLIST")
        $before = Get-Window
        $playNodes = $before.SelectNodes("//node[@content-desc='Reproducir pista' or @content-desc='Play track']")
        $play = $playNodes | Select-Object -First 1
        Assert-True ($null -ne $play) "playback exercise requires a playlist with at least one configured cue."
        $firstCue = $play.ParentNode
        $firstTextNodes = @($firstCue.SelectNodes("./node[@class='android.widget.TextView']"))
        Assert-True ($firstTextNodes.Count -ge 2) "first cue name could not be read."
        $firstCueName = $firstTextNodes[1].GetAttribute("text")
        $durationSeconds = $null
        foreach ($node in $firstCue.SelectNodes(".//node")) {
            if ($node.GetAttribute("text") -match '(\d{2}):(\d{2})$') {
                $durationSeconds = [int]$Matches[1] * 60 + [int]$Matches[2]
                break
            }
        }
        $playbackStartedAt = Get-Date
        Click-Node $play
        $playDeadline = $playbackStartedAt.AddSeconds(15)
        $after = $null
        $firstCueSelected = $false
        $live = $false
        $transportAdvanced = $false
        do {
            Start-Sleep -Milliseconds 500
            Assert-NoRuntimeCrash
            $after = Get-Window
            $firstCueNameCount = 0
            foreach ($node in $after.SelectNodes("//node")) {
                if ($node.GetAttribute("text") -eq $firstCueName) { $firstCueNameCount++ }
            }
            $firstCueSelected = $firstCueNameCount -ge 2
            $live = @($after.SelectNodes("//node[@text='LIVE' or @text='EN VIVO']")).Count -gt 0
            $transportAdvanced = Test-TransportAdvanced -Window $after
            if ($firstCueSelected -and $live -and $transportAdvanced) { break }
        } while ((Get-Date) -lt $playDeadline)
        Assert-True $firstCueSelected "Play did not select the requested first cue."
        Assert-True $live "the requested first cue never reached LIVE state."
        Assert-True $transportAdvanced "the requested first cue never advanced before the playback timeout."
        Assert-NoRuntimeCrash
        Write-Host "PASS configured playback advances" -ForegroundColor Green

        if ($ExerciseContinuousPlayback) {
            Assert-True ($playNodes.Count -ge 2) "continuous playback exercise requires at least two playlist cues."
            Assert-True ($null -ne $durationSeconds -and $durationSeconds -gt 1 -and $durationSeconds -le 120) "first cue duration could not be read safely."
            $secondCue = $playNodes[1].ParentNode
            $secondTextNodes = @($secondCue.SelectNodes("./node[@class='android.widget.TextView']"))
            Assert-True ($secondTextNodes.Count -ge 2) "second cue name could not be read."
            $secondCueName = $secondTextNodes[1].GetAttribute("text")

            $deadline = $playbackStartedAt.AddSeconds($durationSeconds + 10)
            $continued = $null
            $selectedNameCount = 0
            $live = $false
            $nextCueAdvanced = $false
            do {
                Start-Sleep -Milliseconds 500
                Assert-NoRuntimeCrash
                $continued = Get-Window
                $selectedNameCount = 0
                foreach ($node in $continued.SelectNodes("//node")) {
                    if ($node.GetAttribute("text") -eq $secondCueName) { $selectedNameCount++ }
                }
                $live = @($continued.SelectNodes("//node[@text='LIVE' or @text='EN VIVO']")).Count -gt 0
                $nextCueAdvanced = Test-TransportAdvanced -Window $continued
                if ($selectedNameCount -ge 2 -and $live -and $nextCueAdvanced) { break }
            } while ((Get-Date) -lt $deadline)
            Assert-True ($selectedNameCount -ge 2) "natural completion did not select the second cue."
            Assert-True ($live -and $nextCueAdvanced) "the second cue did not continue playing from its own timeline."
            Assert-NoRuntimeCrash
            Write-Host "PASS natural completion continues into the next cue" -ForegroundColor Green
            $pause = Get-NodeByAnyDescription -Window $continued -Descriptions @("Reproducir o pausar", "Play or pause") -Optional
            if ($pause) { Click-Node $pause }
        } else {
            $pause = Get-NodeByAnyDescription -Window $after -Descriptions @("Reproducir o pausar", "Play or pause") -Optional
            if ($pause) { Click-Node $pause }
        }
    }

    Write-Host "LiveTracks emulator smoke suite passed on $Serial." -ForegroundColor Green
}
finally {
    if ($previousAccelerometer -eq "1") {
        Invoke-Adb -Arguments @("shell", "wm", "user-rotation", "free") -AllowFailure | Out-Null
        Invoke-Adb -Arguments @("shell", "settings", "put", "system", "accelerometer_rotation", "1") -AllowFailure | Out-Null
    } elseif ($previousAccelerometer -eq "0" -and $previousRotation -match '^[0-3]$') {
        Invoke-Adb -Arguments @("shell", "settings", "put", "system", "accelerometer_rotation", "0") -AllowFailure | Out-Null
        Invoke-Adb -Arguments @("shell", "wm", "user-rotation", "lock", $previousRotation) -AllowFailure | Out-Null
    }
}
