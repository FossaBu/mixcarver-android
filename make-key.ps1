# Makes the key that signs Mixcarver's releases, once. It is kept in .mixcarver-key in your user folder, never in the project.
# Android only accepts updates signed with the same key, so keep a backup of that folder somewhere safe.
$ErrorActionPreference = 'Stop'
$dir = Join-Path $env:USERPROFILE '.mixcarver-key'
$jks = Join-Path $dir 'mixcarver.jks'
if (Test-Path $jks) { Write-Host "There is a key already: $jks. Nothing was changed."; exit 1 }
$tool = @("$env:JAVA_HOME\bin\keytool.exe", "$env:ProgramFiles\Android\Android Studio\jbr\bin\keytool.exe") | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $tool) { Write-Host 'keytool was not found. Install Android Studio or set JAVA_HOME.'; exit 1 }
function Read-Secret($text) { $s = Read-Host $text -AsSecureString; [Runtime.InteropServices.Marshal]::PtrToStringBSTR([Runtime.InteropServices.Marshal]::SecureStringToBSTR($s)) }
$a = Read-Secret 'Choose a password (12 or more letters and digits)'
if ($a -notmatch '^[A-Za-z0-9]{12,}$') { Write-Host 'Please use 12 or more letters and digits, and nothing else.'; exit 1 }
if ($a -cne (Read-Secret 'The same password again')) { Write-Host 'The two were not the same.'; exit 1 }
New-Item -ItemType Directory -Force $dir | Out-Null
$env:MIXCARVER_KEY = $a
& $tool -genkeypair -keystore $jks -storetype PKCS12 -alias mixcarver -keyalg RSA -keysize 4096 -validity 20000 -dname 'CN=Mixcarver' -storepass:env MIXCARVER_KEY
$ok = $LASTEXITCODE -eq 0
Remove-Item Env:MIXCARVER_KEY
if (-not $ok) { Write-Host 'The key could not be made.'; exit 1 }
[IO.File]::WriteAllText((Join-Path $dir 'key.properties'), "password=$a`n")
Write-Host "Done. Now back up this folder: $dir"
