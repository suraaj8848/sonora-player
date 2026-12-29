# The version before with a full library, then this one, then the next version with the button inside the app.
# Usage: windows.ps1 <old.exe> <new.exe> <next version> <address with good/ and damaged/> <folder for pictures>
param($Old, $New, $Next, $Feed, $Out)
$ErrorActionPreference = 'Continue'; $script:bad = 0; New-Item -ItemType Directory -Force $Out | Out-Null
function Ok($what, $yes, $more = '') { if ($yes) { "ok   $what" } else { "FAIL $what $more"; $script:bad++ } }
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
Add-Type 'using System; using System.Runtime.InteropServices; public class U { [DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y); [DllImport("user32.dll")] public static extern void mouse_event(uint f, uint x, uint y, uint d, UIntPtr e); [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h); [DllImport("user32.dll")] public static extern bool SetProcessDPIAware(); [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out R r); public struct R { public int L, T, Rr, B; } }'
[U]::SetProcessDPIAware() | Out-Null
function Shot($n) { $b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds; $p = New-Object System.Drawing.Bitmap $b.Width, $b.Height; $g = [System.Drawing.Graphics]::FromImage($p); try { $g.CopyFromScreen($b.Location, [System.Drawing.Point]::Empty, $b.Size); $p.Save("$Out\$n.png") } catch { "no picture: $_" } }
$dir = "$env:ProgramFiles\Sonora"; $home1 = "$env:RUNNER_TEMP\update-home"; $here = $PSScriptRoot; $env:SONORA_HOME = $home1; $env:SONORA_BIND = '127.0.0.1'; $env:SONORA_ADDRESS = '127.0.0.1'; $env:PYTHONUTF8 = '1'
New-Item -ItemType Directory -Force "$home1\Music" | Out-Null
function Version { (Get-ItemProperty 'HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\Sonora' -ErrorAction SilentlyContinue).DisplayVersion }
function Win { Get-Process Sonora -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowHandle -ne 0 } | Select-Object -First 1 }
function Start-It($at) { $env:SONORA_FEED = if ($at) { "$Feed/$at/latest" } else { 'http://127.0.0.1:1/none' }; Start-Process "$dir\Sonora.exe"; foreach ($i in 1..90) { if (Win) { break }; Start-Sleep 1 }; Start-Sleep 8; [bool](Win) }
function Stop-It { Start-Process "$dir\Sonora.exe" '--quit' -Wait; foreach ($i in 1..25) { if (-not (Get-Process Sonora -ErrorAction SilentlyContinue)) { break }; Start-Sleep 1 }; Ok 'quits' (-not (Get-Process Sonora -ErrorAction SilentlyContinue)) }
function Lib($what) { $o = python "$here\library.py" $what $home1 2>&1 | Out-String; $script:libOk = $LASTEXITCODE -eq 0; $o }
function Forget { Remove-Item "$home1\data\engine.json" -ErrorAction SilentlyContinue }
# The button "Update" in the row at the very bottom, left of the cross.
function Press { $w = Win; [U]::SetForegroundWindow($w.MainWindowHandle) | Out-Null; $r = New-Object U+R; [U]::GetWindowRect($w.MainWindowHandle, [ref]$r) | Out-Null; "window $($r.L) $($r.T) $($r.Rr) $($r.B)"; [U]::SetCursorPos($r.Rr - 100, $r.B - 33) | Out-Null; Start-Sleep -Milliseconds 200; [U]::mouse_event(2, 0, 0, 0, [UIntPtr]::Zero); Start-Sleep -Milliseconds 60; [U]::mouse_event(4, 0, 0, 0, [UIntPtr]::Zero) }
$p = Start-Process $Old '/S' -PassThru -Wait; Ok 'the old version installs' ($p.ExitCode -eq 0); "old $(Version)"; Ok 'it opens' (Start-It); Stop-It; $o = Lib fill; Ok 'its library is filled' $libOk $o; $o; Ok 'it opens with the full library' (Start-It); Shot '1-old'; Stop-It; $o = Lib check; Ok 'and keeps it' $libOk $o
$p = Start-Process $New '/S' -PassThru -Wait; Ok 'the new version installs over it' ($p.ExitCode -eq 0); $mine = Version; "new $mine"; Ok 'it opens' (Start-It); Shot '2-new'; Stop-It; $o = Lib check; Ok 'everything is still there' $libOk $o; $o
Forget; Start-It 'damaged' | Out-Null; Shot '3-damaged-offered'; Press; foreach ($i in 1..8) { Start-Sleep 1; Shot "4-damaged-$i" }; Start-Sleep 3; Ok 'a damaged file is refused' ((Version) -eq $mine -and (Get-Process Sonora -ErrorAction SilentlyContinue)); Ok 'and nothing is left of it' (-not (Get-ChildItem "$home1\data\update" -File -Recurse -ErrorAction SilentlyContinue)); Stop-It
Forget; Start-It 'good' | Out-Null; Shot '5-offered'; $was = (Get-Process Sonora | Select-Object -First 1).Id; Press; Start-Sleep 10; Shot '6-installing'
foreach ($i in 1..200) { if ((Version) -eq $Next) { break }; Start-Sleep 1 }; Ok 'the next version is installed' ((Version) -eq $Next) (Version)
foreach ($i in 1..120) { $w = Win; if ($w -and $w.Id -ne $was) { break }; Start-Sleep 1 }; Ok 'it opens by itself' ($w -and $w.Id -ne $was); Start-Sleep 12; Shot '7-next'; Ok 'the file is tidied away' (-not (Test-Path "$home1\data\update"))
if (Get-Process Sonora -ErrorAction SilentlyContinue) { Stop-It }; $o = Lib check; Ok 'and everything is still there' $libOk $o; $o
Get-ChildItem $home1 -Recurse -Include *.log, *crash*, hs_err* -ErrorAction SilentlyContinue | ForEach-Object { "log $($_.FullName) $($_.Length)"; Copy-Item $_.FullName $Out }
"failures $script:bad"; exit $script:bad
