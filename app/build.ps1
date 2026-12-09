# ============================================================
#  智能八音盒 安卓 App 构建脚本（无需 Android Studio / Gradle）
#  依赖：Android SDK build-tools 34.0.0 + platform android-30 + JDK 17
#  注意：aapt2 / d8 处理不了中文路径，所以先复制到 D:\apkbuild 再编译
#  改完 src 或 res 后，右键本文件 -> 使用 PowerShell 运行即可
# ============================================================
$ErrorActionPreference = "Stop"

$src  = "G:\大二上课设\apk"
$work = "D:\apkbuild"
$sdk  = "D:\AndroidSDK"
$bt   = "$sdk\build-tools\34.0.0"
$jar  = "$sdk\platforms\android-30\android.jar"
$bd   = "$work\build"
$env:JAVA_HOME = "D:\APP\JDK17"          # d8 / apksigner 需要 JDK11+

# ---- 0. 复制到 ASCII 工作目录 ----
New-Item -ItemType Directory -Force -Path "$work" | Out-Null
robocopy "$src\src" "$work\src" /MIR /NFL /NDL /NJH /NJS /NP | Out-Null
robocopy "$src\res" "$work\res" /MIR /NFL /NDL /NJH /NJS /NP | Out-Null
Copy-Item "$src\AndroidManifest.xml" "$work\AndroidManifest.xml" -Force
if (Test-Path "$src\debug.keystore") { Copy-Item "$src\debug.keystore" "$work\debug.keystore" -Force }
Remove-Item "$bd" -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path "$bd\gen","$bd\classes","$bd\dex" | Out-Null

# ---- 1. 编译资源 ----
Write-Host "== 1/7 aapt2 compile =="
& "$bt\aapt2.exe" compile --dir "$work\res" -o "$bd\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

# ---- 2. 链接资源（res.zip 必须作为位置参数，不能加 -R） ----
Write-Host "== 2/7 aapt2 link =="
& "$bt\aapt2.exe" link -o "$bd\base.apk" -I $jar --manifest "$work\AndroidManifest.xml" `
    --java "$bd\gen" --min-sdk-version 21 --target-sdk-version 30 `
    --version-code 6 --version-name 2.0 "$bd\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

# ---- 3. javac ----
Write-Host "== 3/7 javac =="
$srcs = @(Get-ChildItem "$work\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$srcs += @(Get-ChildItem "$bd\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
& javac --release 8 -encoding UTF-8 -classpath $jar -d "$bd\classes" @srcs
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

# ---- 4. d8 -> classes.dex ----
Write-Host "== 4/7 d8 =="
& "$bt\d8.bat" --release --lib $jar --min-api 21 --output "$bd\dex" `
    @(Get-ChildItem "$bd\classes" -Recurse -Filter *.class | ForEach-Object { $_.FullName })
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

# ---- 5. 把 classes.dex 塞进 apk ----
Write-Host "== 5/7 package =="
Copy-Item "$bd\base.apk" "$bd\app.apk" -Force
Push-Location "$bd\dex"
& "$bt\aapt.exe" add "$bd\app.apk" "classes.dex"
$rc = $LASTEXITCODE
Pop-Location
if ($rc -ne 0) { throw "aapt add failed" }

# ---- 6. zipalign ----
Write-Host "== 6/7 zipalign =="
& "$bt\zipalign.exe" -f -p 4 "$bd\app.apk" "$bd\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

# ---- 7. 签名 + 校验 ----
Write-Host "== 7/7 sign =="
if (-not (Test-Path "$work\debug.keystore")) {
    & "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -keystore "$work\debug.keystore" `
        -storepass android -keypass android -alias androiddebugkey `
        -keyalg RSA -keysize 2048 -validity 10000 `
        -dname "CN=Android Debug,O=Android,C=US"
}
& "$bt\apksigner.bat" sign --ks "$work\debug.keystore" --ks-pass pass:android --key-pass pass:android `
    --out "$work\MusicBoxBT.apk" "$bd\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }
& "$bt\apksigner.bat" verify "$work\MusicBoxBT.apk"

Copy-Item "$work\MusicBoxBT.apk" "$src\MusicBoxBT.apk" -Force
Copy-Item "$work\debug.keystore" "$src\debug.keystore" -Force
$apk = Get-Item "$src\MusicBoxBT.apk"
Write-Host ""
Write-Host ("OK -> " + $apk.FullName + "   " + [math]::Round($apk.Length / 1KB, 1) + " KB")
