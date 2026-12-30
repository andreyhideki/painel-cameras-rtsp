# Compila o Painel Câmeras RTSP sem Gradle: aapt2 + javac + d8 + zipalign + apksigner.
#
# Uso:
#   pwsh -File build.ps1                 # gera dist\PainelCameras.apk
#   pwsh -File build.ps1 -Install        # gera, instala via ADB e abre o painel
#   pwsh -File build.ps1 -Sdk D:\Android # usa outro caminho do Android SDK
#
# Estrutura esperada:
#   src\AndroidManifest.xml
#   src\java\...\*.java
#   keystore\painel.keystore   (criado automaticamente se não existir)
param(
    [switch]$Install,
    [string]$Sdk = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { 'C:\Android\Sdk' }),
    [string]$VersionName = '1.0',
    [int]$VersionCode = 1
)
$ErrorActionPreference = 'Stop'

$root     = $PSScriptRoot
$manifest = Join-Path $root 'src\AndroidManifest.xml'
$javaDir  = Join-Path $root 'src\java'
$build    = Join-Path $root 'build'
$dist     = Join-Path $root 'dist'
$apkOut   = Join-Path $dist 'PainelCameras.apk'
$ks       = Join-Path $root 'keystore\painel.keystore'
# Senha/alias da chave: variáveis de ambiente (GitHub Actions) ou arquivo .env (PC, fora do Git; ver .env.example).
$envFile  = Join-Path $root '.env'
if (Test-Path $envFile) {
    foreach ($line in Get-Content $envFile) {
        if ($line -match '^\s*(PAINEL_KEYSTORE_PASSWORD|PAINEL_KEY_ALIAS)\s*=\s*(.*?)\s*$') {
            $name, $value = $Matches[1], $Matches[2]
            if ($value -and -not [Environment]::GetEnvironmentVariable($name)) { Set-Item "env:$name" $value }
        }
    }
}
$ksAlias  = if ($env:PAINEL_KEY_ALIAS) { $env:PAINEL_KEY_ALIAS } else { 'painel' }

# --- Ferramentas
if (-not (Test-Path "$Sdk\build-tools")) { throw "Android SDK não encontrado em '$Sdk' (use -Sdk ou ANDROID_HOME)." }
$bt  = Get-ChildItem "$Sdk\build-tools" -Directory | Sort-Object { [version]($_.Name -replace '[^\d.].*$', '') } -Descending | Select-Object -First 1 -ExpandProperty FullName
$platform = Get-ChildItem "$Sdk\platforms" -Directory | Sort-Object { [int]($_.Name -replace '\D', '') } -Descending | Select-Object -First 1
if (-not $platform) { throw "Nenhuma plataforma em '$Sdk\platforms'." }
$jar = Join-Path $platform.FullName 'android.jar'
$adb = "$Sdk\platform-tools\adb.exe"
foreach ($cmd in 'javac', 'keytool') {
    if (-not (Get-Command $cmd -ErrorAction SilentlyContinue)) { throw "'$cmd' não encontrado no PATH (instale um JDK 17+)." }
}
Write-Host "build-tools: $(Split-Path $bt -Leaf) | plataforma: $($platform.Name)"

# --- Pastas
Remove-Item -Recurse -Force $build -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$build\gen", "$build\classes", "$build\dex", $dist, (Split-Path $ks) | Out-Null

# --- Senha da chave: variável de ambiente, .env ou, sem chave ainda, uma senha aleatória nova
if ($env:PAINEL_KEYSTORE_PASSWORD) {
    $ksPass = $env:PAINEL_KEYSTORE_PASSWORD
} elseif (Test-Path $ks) {
    throw "Senha da chave não informada: crie o arquivo .env (ver .env.example) ou defina PAINEL_KEYSTORE_PASSWORD."
} else {
    $bytes = [byte[]]::new(24)
    [Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
    $ksPass = [Convert]::ToHexString($bytes)
    Add-Content $envFile "`nPAINEL_KEYSTORE_PASSWORD=$ksPass"
    Write-Host "Senha nova da chave salva em $envFile (guarde junto com a chave)"
}

# 1. Manifesto -> APK base (sem recursos próprios)
& "$bt\aapt2.exe" link -o "$build\base.apk" -I $jar --manifest $manifest `
    --min-sdk-version 19 --target-sdk-version 19 `
    --version-code $VersionCode --version-name $VersionName --java "$build\gen"
if ($LASTEXITCODE) { throw 'aapt2 falhou' }

# 2. Java -> .class (bytecode Java 8, contra o android.jar)
$srcs = Get-ChildItem -Recurse $javaDir, "$build\gen" -Filter *.java | ForEach-Object FullName
& javac -source 8 -target 8 -bootclasspath $jar -encoding UTF-8 -Xlint:-options -nowarn -d "$build\classes" @srcs
if ($LASTEXITCODE) { throw 'javac falhou' }

# 3. .class -> classes.dex (compatível com Android 4.4 / API 19)
$classes = Get-ChildItem -Recurse "$build\classes" -Filter *.class | ForEach-Object FullName
& "$bt\d8.bat" --release --min-api 19 --lib $jar --output "$build\dex" @classes
if ($LASTEXITCODE) { throw 'd8 falhou' }

# 4. Junta classes.dex ao APK
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::Open("$build\base.apk", 'Update')
[void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$build\dex\classes.dex", 'classes.dex')
$zip.Dispose()

# 5. Alinha e assina (v1 + v2; o Android 4.4 usa a assinatura v1)
& "$bt\zipalign.exe" -f -p 4 "$build\base.apk" "$build\aligned.apk"
if ($LASTEXITCODE) { throw 'zipalign falhou' }
if (-not (Test-Path $ks)) {
    Write-Host "Criando keystore nova em $ks"
    & keytool -genkeypair -keystore $ks -storepass $ksPass -keypass $ksPass -alias $ksAlias `
        -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Painel Cameras' 2>&1 | Out-Null
}
& "$bt\apksigner.bat" sign --ks $ks --ks-pass "pass:$ksPass" --key-pass "pass:$ksPass" --ks-key-alias $ksAlias `
    --min-sdk-version 19 --v4-signing-enabled false --out $apkOut "$build\aligned.apk"
if ($LASTEXITCODE) { throw 'apksigner falhou' }
& "$bt\apksigner.bat" verify --min-sdk-version 19 $apkOut
if ($LASTEXITCODE) { throw 'verificação da assinatura falhou' }

$size = [math]::Round((Get-Item $apkOut).Length / 1KB, 1)
Write-Host "APK gerado: $apkOut ($size KB, versão $VersionName/$VersionCode)"

if ($Install) {
    if (-not (Test-Path $adb)) { throw "adb não encontrado em $adb" }
    & $adb install -r $apkOut
    if ($LASTEXITCODE) { throw 'instalação falhou (aparelho conectado e com depuração USB?)' }
    & $adb shell am start -n br.homelab.painelrtsp/.MainActivity
}
