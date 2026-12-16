# Publishes a customer release of ONEOFFICEAUTOMATION to the public repository OneOfficeautomation-Private-Limited/OneOfficeAutomation-Customer-Build.
#   powershell -ExecutionPolicy Bypass -File scripts\publish-customer-release.ps1 [-Notes "What changed"] [-Draft] [-Preview]
#     [-Highlights "a; b"] [-WhatsNew "a; b"] [-Fixed "a"] [-KnownIssues "a"] [-Upgrade "a"]
# The optional section lists go into the release text as "**What's new**", "**Fixed**" and so on, one "- " line per item (items split at ";");
# the downloads site shows them and makes its release documents from them (release notes, deck, upgrade notes).
# -Requires "PATTERN=RULE;..." sets who may download each file (signed into the manifest; downloads.oneofficeautomation.com
# checks it against the person's licences): public, any-licence (the default), edition:NAME or feature:CODE.
# -Installers server (the default) copies the two zips over SSH to the downloads server's private folder
# (/srv/portals/downloads/files/<tag>/, handed out only after the licence check) and attaches only the signed manifest
# and the software bill of materials to the public GitHub release; -Installers github attaches the zips as before.
# The server: -Server deploy@host (or the environment variable OOA_DOWNLOADS_SSH), -ServerPort (OOA_DOWNLOADS_SSH_PORT,
# 22) and -SshKey (OOA_DOWNLOADS_SSH_KEY, else ssh's own default); the OpenSSH client that comes with Windows.
#   powershell -ExecutionPolicy Bypass -File scripts\publish-customer-release.ps1 -PageOnly
# After a release, and alone with -PageOnly, it refreshes the public releases page (Q10): docs\index.html,
# docs\releases.json and the signed template catalogue docs\templates.json (K7) in that repository, which GitHub Pages
# serves (Settings > Pages: branch main, folder /docs).
# -Preview publishes v<version>-preview as a GitHub pre-release, for customers' sandbox One CommandCenter installations about three weeks
# before the general release v<version> of the same version (docs\infrastructure\10-upgrades-releases-and-patching.md, Release cadence).
# It builds the customer zip (gradlew :cli:customerDistZip), checks that the vendor tools are not in it, creates the
# release v<version> (the version in platform\build.gradle.kts) with the zips, the software bill of materials and a
# manifest signed with the vendor key attached (customers check downloads with: ooa release verify), and prints the
# release address.
# It signs in with the GitHub account git already uses (Git Credential Manager); nothing is stored or printed.
param(
    [string]$Notes = "",
    [string[]]$Highlights = @(),
    [string[]]$WhatsNew = @(),
    [string[]]$Fixed = @(),
    [string[]]$KnownIssues = @(),
    [string[]]$Upgrade = @(),
    [switch]$Draft,
    [switch]$Preview,
    [switch]$PageOnly,
    [string]$Repository = "OneOfficeautomation-Private-Limited/OneOfficeAutomation-Customer-Build",
    [string]$DownloadsRepository = "OneOfficeautomation-Private-Limited/OneOfficeAutomation-Downloads",
    # who may download each file from downloads.oneofficeautomation.com, signed into the manifest: PATTERN=RULE pairs
    # separated by ; with the rules public, any-licence, edition:NAME, feature:CODE. Files no pattern names: any-licence.
    [string]$Requires = "*-sbom.cdx.json=public;*.cer=public",
    # where the installation zips go: the downloads server (licence-checked) or the public GitHub release
    [ValidateSet("server", "github")][string]$Installers = "server",
    [string]$Server = $env:OOA_DOWNLOADS_SSH,
    [int]$ServerPort = $(if ($env:OOA_DOWNLOADS_SSH_PORT) { [int]$env:OOA_DOWNLOADS_SSH_PORT } else { 22 }),
    [string]$SshKey = $env:OOA_DOWNLOADS_SSH_KEY,
    [string]$SigningKey = (Join-Path $env:USERPROFILE "OOA License Keys\private.key")
)
$ErrorActionPreference = "Stop"
$platform = Split-Path -Parent $PSScriptRoot
$ooa = Join-Path $platform "cli\build\install\ooa\bin\ooa.bat"

# sign in with git's GitHub credential
# (the request goes through a file: Windows PowerShell changes text it pipes to programs, and git then rejects it)
function Get-GitHubToken {
    $req = [System.IO.Path]::GetTempFileName()
    [System.IO.File]::WriteAllText($req, "protocol=https`nhost=github.com`n`n", (New-Object System.Text.UTF8Encoding $false))
    try { $cred = cmd /c "git credential fill < `"$req`"" } finally { Remove-Item $req -Force }
    $t = ($cred | Where-Object { $_ -like "password=*" }) -replace "^password=", ""
    if (-not $t) { throw "No GitHub credential: push once to GitHub from this PC, then run this again" }
    return $t
}

# the public releases page: written by ooa release page, then put in the repository's docs folder
function Update-ReleasesPage([string]$Token) {
    $h = @{ Authorization = "Bearer $Token"; Accept = "application/vnd.github+json"; "X-GitHub-Api-Version" = "2022-11-28" }
    $pageDir = Join-Path $platform "cli\build\releases-page"
    $env:OOA_RELEASE_PAGE_TOKEN = $Token
    try { & $ooa release page --repo $Repository --out $pageDir --token-env OOA_RELEASE_PAGE_TOKEN } finally { Remove-Item Env:OOA_RELEASE_PAGE_TOKEN }
    if ($LASTEXITCODE -ne 0) { throw "Making the releases page failed" }
    $pageFiles = @("index.html", "releases.json")
    # the template catalogue (K7), signed with the vendor key: One CommandCenter installations list it in Automation > Templates
    $templates = Join-Path (Split-Path -Parent $platform) "templates"
    if (Test-Path $templates) {
        & $ooa release templates --dir $templates --key $SigningKey --out (Join-Path $pageDir "templates.json")
        if ($LASTEXITCODE -ne 0) { throw "Making the template catalogue failed" }
        $pageFiles += "templates.json"
    }
    foreach ($f in $pageFiles) {
        $uri = "https://api.github.com/repos/$Repository/contents/docs/$f"
        $old = $null
        try { $old = (Invoke-RestMethod -Headers $h -Uri "$($uri)?ref=main").sha } catch { }
        $put = @{ message = "Releases page"; branch = "main"; content = [Convert]::ToBase64String([System.IO.File]::ReadAllBytes((Join-Path $pageDir $f))) }
        if ($old) { $put.sha = $old }
        Invoke-RestMethod -Method Put -Headers $h -Uri $uri -ContentType "application/json" -Body ($put | ConvertTo-Json) | Out-Null
    }
    $owner, $name = $Repository.Split("/")
    Write-Host "Releases page updated: https://$($owner.ToLower()).github.io/$name/ (once GitHub Pages serves main /docs)"
}

# copies files to the downloads server's private folder for one release: each under a hidden name, its SHA-256 checked
# on the server, then renamed (a half-sent file is never handed out)
function Send-ToDownloadsServer([string]$Folder, [string[]]$Files) {
    if (-not $Server) { throw "Where is the downloads server? Set OOA_DOWNLOADS_SSH=deploy@host or pass -Server (or -Installers github)" }
    if ($Folder -notmatch '^[A-Za-z0-9][A-Za-z0-9._-]*$') { throw "Not a safe folder name: $Folder" }
    $opts = @("-o", "BatchMode=yes")
    if ($SshKey) { $opts += @("-i", $SshKey) }
    $dest = "/srv/portals/downloads/files/$Folder"
    & ssh @opts -p $ServerPort $Server "install -d -m 755 '$dest'"
    if ($LASTEXITCODE -ne 0) { throw "The downloads server cannot be reached as $Server (port $ServerPort)" }
    foreach ($f in $Files) {
        $name = Split-Path $f -Leaf
        if ($name -notmatch '^[A-Za-z0-9][A-Za-z0-9._+-]*$') { throw "Not a safe file name: $name" }
        $sha = (Get-FileHash -Algorithm SHA256 $f).Hash.ToLower()
        Write-Host "Copying $name ($([math]::Round((Get-Item $f).Length / 1MB)) MB) to the downloads server ..."
        & scp @opts -P $ServerPort $f "$($Server):$dest/.$name.part"
        if ($LASTEXITCODE -ne 0) { throw "Copying $name to the downloads server failed" }
        $there = (& ssh @opts -p $ServerPort $Server "sha256sum '$dest/.$name.part' | cut -d' ' -f1" | Out-String).Trim()
        if ($there -ne $sha) { throw "$name arrived damaged on the downloads server (SHA-256 $there, expected $sha): run again" }
        & ssh @opts -p $ServerPort $Server "chmod 644 '$dest/.$name.part' && mv -f '$dest/.$name.part' '$dest/$name'"
        if ($LASTEXITCODE -ne 0) { throw "Putting $name in place on the downloads server failed" }
    }
    Write-Host "On the downloads server: $dest"
}

if ($PageOnly) {
    Push-Location $platform
    try { & .\gradlew.bat :cli:installDist --console=plain -q; if ($LASTEXITCODE -ne 0) { throw "The build failed" } } finally { Pop-Location }
    Update-ReleasesPage (Get-GitHubToken)
    return
}

# 1. version and build
$version = ([regex]'version = "([^"]+)"').Match((Get-Content (Join-Path $platform "build.gradle.kts") -Raw)).Groups[1].Value
if (-not $version) { throw "No version found in platform\build.gradle.kts" }
# a development version (1.0.0-dev) is never published: set the release version first
if ($version -notmatch '^\d+\.\d+\.\d+$') { throw "platform\build.gradle.kts says version $version, a development version. Set the release version (for example 1.0.0) and commit it, then run this again." }
Write-Host "Building the customer zip for version $version ..."
Push-Location $platform
try { & .\gradlew.bat :cli:customerDistZip :cli:setupDistZip :cli:sbom :cli:installDist --console=plain -q; if ($LASTEXITCODE -ne 0) { throw "The build failed" } } finally { Pop-Location }
$zip = Join-Path $platform "cli\build\distributions\ooa-customer-$version.zip"
$setup = Join-Path $platform "cli\build\distributions\ooa-setup-$version.zip"
foreach ($f in $zip, $setup) { if (-not (Test-Path $f)) { throw "Not found: $f" } }

# 2. the customer zip must not carry the vendor's license tools
Add-Type -AssemblyName System.IO.Compression.FileSystem
foreach ($f in $zip, $setup) {
    $archive = [System.IO.Compression.ZipFile]::OpenRead($f)
    try {
        $vendor = $archive.Entries | Where-Object { $_.FullName -match "vendor-tools|private\.key|\.lic$" }
        if ($vendor) { throw "$f holds vendor files: $($vendor.FullName -join ', ')" }
    } finally { $archive.Dispose() }
}
$sizeMb = [math]::Round((Get-Item $zip).Length / 1MB)
Write-Host "Checked: no vendor tools in $zip ($sizeMb MB)."

# 2b. the signed manifest over the release files (with the vendor key, which never leaves this PC)
if (-not (Test-Path $SigningKey)) { throw "No signing key at $SigningKey (the vendor key that also signs licenses)" }
$stage = Join-Path $platform "cli\build\release-$version"
if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
New-Item -ItemType Directory $stage | Out-Null
Copy-Item $zip, $setup $stage
Copy-Item (Join-Path $platform "cli\build\sbom\sbom.cdx.json") (Join-Path $stage "ooa-$version-sbom.cdx.json")
$manifest = Join-Path $stage "ooa-$version.manifest.json"
& $ooa release sign --dir $stage --version $version --key $SigningKey --out $manifest --requires $Requires
if ($LASTEXITCODE -ne 0) { throw "Signing the manifest failed" }
& $ooa release verify $manifest
if ($LASTEXITCODE -ne 0) { throw "The signed manifest does not check out" }

# 2c. the installation zips to the downloads server, before anything is published (a failure stops the release here)
$tag = if ($Preview) { "v$version-preview" } else { "v$version" }
if ($Installers -eq "server") { Send-ToDownloadsServer $tag @($zip, $setup) }

# 3. sign in with git's GitHub credential
$token = Get-GitHubToken
$headers = @{ Authorization = "Bearer $token"; Accept = "application/vnd.github+json"; "X-GitHub-Api-Version" = "2022-11-28" }

# 4. the release (refused when it exists already: raise the version for a new release)
try { Invoke-RestMethod -Headers $headers -Uri "https://api.github.com/repos/$Repository/releases/tags/$tag" | Out-Null; throw "Release $tag exists already in $Repository. Raise the version in platform\build.gradle.kts for a new release." }
catch { if ($_.Exception.Message -like "Release $tag exists*") { throw } }
$source = (git -C $platform rev-parse --short HEAD).Trim()
# the optional sections, in the order the downloads site reads them
$sections = @()
foreach ($s in @(@("Highlights", $Highlights), @("What's new", $WhatsNew), @("Fixed", $Fixed), @("Known issues", $KnownIssues), @("Upgrade", $Upgrade))) {
    $items = @($s[1] | ForEach-Object { $_ -split ';' } | Where-Object { $_ -and $_.Trim() })
    if ($items.Count) { $sections += "**$($s[0])**`n" + (($items | ForEach-Object { "- " + $_.Trim() }) -join "`n") }
}
if (-not $Notes -and -not $sections.Count) { $Notes = "See RELEASES.md for what changed." }
$Notes = (@($Notes) + $sections | Where-Object { $_ }) -join "`n`n"
$body = $(if ($Preview) { "ONEOFFICEAUTOMATION $version preview, for sandbox One CommandCenter installations. The general release follows in about three weeks; report problems before then." } else { "ONEOFFICEAUTOMATION $version for customers." }) + "`n`n$Notes`n`n**Install:** download ooa-setup-$version.zip (Java included)$(if ($Installers -eq "server") { " from https://downloads.oneofficeautomation.com (sign in; your licence decides which files you can download)" }), unzip it and double-click Install.cmd; for silent installs see README.txt. Check downloads first with: ooa release verify ooa-$version.manifest.json (from an earlier install), or compare the SHA-256 values in it. Or ooa-customer-$version.zip: unzip, double-click START-OOA.cmd (Java 21 needed). Then install your license in Manage > Licenses. Full guide: INSTALL.md.`n`nBuilt from oneofficeautomation@$source."
$release = Invoke-RestMethod -Method Post -Headers $headers -Uri "https://api.github.com/repos/$Repository/releases" -ContentType "application/json" `
    -Body (@{ tag_name = $tag; target_commitish = "main"; name = "ONEOFFICEAUTOMATION $version" + $(if ($Preview) { " (sandbox preview)" } else { "" }); body = $body; draft = [bool]$Draft; prerelease = [bool]$Preview } | ConvertTo-Json)

# 5. attach the files: the zips only with -Installers github (otherwise they are on the downloads server already)
$uploadUrl = $release.upload_url -replace "\{.*\}$", ""
$asset = $null
if ($Installers -eq "github") {
    Write-Host "Uploading $sizeMb MB ..."
    $asset = Invoke-RestMethod -Method Post -Headers $headers -Uri "$($uploadUrl)?name=ooa-customer-$version.zip" -ContentType "application/zip" -InFile $zip -TimeoutSec 3600
    Write-Host "Uploading the setup package ($([math]::Round((Get-Item $setup).Length / 1MB)) MB) ..."
    Invoke-RestMethod -Method Post -Headers $headers -Uri "$($uploadUrl)?name=ooa-setup-$version.zip" -ContentType "application/zip" -InFile $setup -TimeoutSec 3600 | Out-Null
}
foreach ($f in "ooa-$version.manifest.json", "ooa-$version-sbom.cdx.json") {
    Invoke-RestMethod -Method Post -Headers $headers -Uri "$($uploadUrl)?name=$f" -ContentType "application/json" -InFile (Join-Path $stage $f) | Out-Null
}
Write-Host "Published $tag : $($release.html_url)"
if ($asset) { Write-Host "Download: $($asset.browser_download_url)" } else { Write-Host "Download: https://downloads.oneofficeautomation.com (licence-checked)" }

# 6. the public releases page (not for a draft, which customers cannot see yet)
if (-not $Draft) { Update-ReleasesPage $token }

# 7. tell the downloads site (downloads.oneofficeautomation.com) to rebuild now instead of at its next hourly run.
# It starts the "Deploy downloads" workflow through its release-published event; needs the same GitHub login to have
# write access to the Downloads repository. The release is already published, so a failure here only warns.
if (-not $Draft) {
    try {
        Invoke-RestMethod -Method Post -Headers $headers -Uri "https://api.github.com/repos/$DownloadsRepository/dispatches" -ContentType "application/json" `
            -Body (@{ event_type = "release-published"; client_payload = @{ tag = $tag } } | ConvertTo-Json) | Out-Null
        Write-Host "Downloads site: rebuild started (live in a few minutes)."
    } catch {
        Write-Warning "Downloads site not told ($($_.Exception.Message)). It picks up the release at its next hourly run."
    }
}
