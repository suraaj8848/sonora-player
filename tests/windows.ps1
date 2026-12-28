# The installer on a real Windows, without questions: installs, starts, writes, quits, uninstalls.
# Usage: tests/windows.ps1 <installer.exe> <folder for pictures>
param($Setup, $Out)
$ErrorActionPreference = 'Continue'; $script:bad = 0; New-Item -ItemType Directory -Force $Out | Out-Null
function Ok($what, $yes, $more = '') { if ($yes) { "ok   $what" } else { "FAIL $what $more"; $script:bad++ } }
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
Add-Type 'using System; using System.Runtime.InteropServices; public class U { [DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y); [DllImport("user32.dll")] public static extern void mouse_event(uint f, int x, int y, uint d, UIntPtr e); [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h); [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out R r); [DllImport("user32.dll")] public static extern bool SetProcessDPIAware(); public struct R { public int L, T, Rr, B; } }'
[U]::SetProcessDPIAware() | Out-Null
function Shot($n) { $b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds; $p = New-Object System.Drawing.Bitmap $b.Width, $b.Height; $g = [System.Drawing.Graphics]::FromImage($p); try { $g.CopyFromScreen(0, 0, 0, 0, $p.Size); $p.Save("$Out\$n.png") } catch { "no picture: $_" } }
function Click($x, $y) { [U]::SetCursorPos($x, $y) | Out-Null; Start-Sleep -Milliseconds 150; [U]::mouse_event(2, 0, 0, 0, [UIntPtr]::Zero); Start-Sleep -Milliseconds 60; [U]::mouse_event(4, 0, 0, 0, [UIntPtr]::Zero) }
"Windows $([Environment]::OSVersion.Version), sound: $((Get-CimInstance Win32_SoundDevice).Name -join ', ')"
$t = Get-Date; $p = Start-Process $Setup '/S' -PassThru -Wait; Ok 'installs' ($p.ExitCode -eq 0) $p.ExitCode; "took $([int]((Get-Date) - $t).TotalSeconds) s"
$dir = "$env:ProgramFiles\Sonora"; Ok 'the program is there' (Test-Path "$dir\Sonora.exe"); Ok 'it is in the Start menu' (Test-Path "$env:ProgramData\Microsoft\Windows\Start Menu\Programs\Sonora Music Player.lnk")
$v = (Get-ItemProperty 'HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\Sonora').DisplayVersion; "version $v"
$music = [Environment]::GetFolderPath('MyMusic'); New-Item -ItemType Directory -Force $music | Out-Null
& "$dir\resources\tools\ffmpeg.exe" -v error -f lavfi -i sine=300:d=600 -metadata title=Tone "$music\tone.flac"
Start-Process "$dir\Sonora.exe"
$w = $null; foreach ($i in 1..60) { $w = Get-Process Sonora -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowHandle -ne 0 } | Select-Object -First 1; if ($w) { break }; Start-Sleep 1 }
Ok 'opens a window' ($null -ne $w); Start-Sleep 12; Shot '1-open'
if ($w) {
    [U]::SetForegroundWindow($w.MainWindowHandle) | Out-Null; $r = New-Object U+R; [U]::GetWindowRect($w.MainWindowHandle, [ref]$r) | Out-Null; "window $($r.L) $($r.T) $($r.Rr) $($r.B)"
    $x = [int]($r.L + ($r.Rr - $r.L) * .59); Click $x ($r.T + 67); Start-Sleep 1
    [System.Windows.Forms.SendKeys]::SendWait('one two three'); Start-Sleep 4; Shot '2-written'
    Click ($r.L + 110) ($r.T + 254); Start-Sleep 3; Shot '3-downloads'
    foreach ($i in 1..30) { Click ($r.L + 100) ($r.T + 122 + 44 * ($i % 6)); Start-Sleep -Milliseconds 250 }
    Start-Sleep 20; Shot '4-later'
    Ok 'still runs' ([bool](Get-Process Sonora -ErrorAction SilentlyContinue)); "memory $([int]((Get-Process Sonora | Measure-Object WorkingSet64 -Sum).Sum / 1MB)) MB"
}
Ok 'lets phones in on the same network only' ((netsh advfirewall firewall show rule name='Sonora sync with your phone' verbose | Out-String) -match 'LocalSubnet')
Start-Process "$dir\Sonora.exe" '--quit' -Wait; foreach ($i in 1..20) { if (-not (Get-Process Sonora -ErrorAction SilentlyContinue)) { break }; Start-Sleep 1 }; Ok 'quits when asked' (-not (Get-Process Sonora -ErrorAction SilentlyContinue))
Get-ChildItem "$env:LOCALAPPDATA\Sonora" -Recurse -Include *.log, *crash*, hs_err* -ErrorAction SilentlyContinue | ForEach-Object { "log $($_.FullName) $($_.Length)"; Copy-Item $_.FullName $Out }
$p = Start-Process $Setup '/S' -PassThru -Wait; Ok 'installs over itself' ($p.ExitCode -eq 0); Ok 'and keeps the library' (Test-Path "$env:LOCALAPPDATA\Sonora\data\library.db")
Copy-Item "$dir\resources" "$Out\..\resources" -Recurse -Force
Start-Process "$dir\Uninstall.exe" '/S' -Wait; foreach ($i in 1..40) { if (-not (Test-Path "$dir\Sonora.exe")) { break }; Start-Sleep 1 }
Ok 'uninstalls' (-not (Test-Path "$dir\Sonora.exe")); Ok 'and leaves the library alone' (Test-Path "$env:LOCALAPPDATA\Sonora\data\library.db")
"failures $script:bad"; exit $script:bad
