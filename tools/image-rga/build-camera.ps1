$ErrorActionPreference = 'Stop'
# 仅由总入口显式复建；不下载 NDK，不读取设备或其他项目，不接入普通 Gradle 构建。
$rgaNdk = 'D:/AndroidSDK/ndk/25.2.9519653'
$rgaToolchain = Join-Path $rgaNdk 'toolchains/llvm/prebuilt/windows-x86_64'
$rgaProject = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$rgaLibraryDirectory = Join-Path $rgaProject 'app/src/main/jniLibs/arm64-v8a'
$rgaOutput = Join-Path $rgaLibraryDirectory 'libhuoyan_camera_rga.so'
$rgaCompiler = Join-Path $rgaToolchain 'bin/clang++.exe'
$rgaHeaderDirectory = Join-Path $PSScriptRoot 'native/include'
$rgaSource = Join-Path $PSScriptRoot 'native/huoyan_camera_rga.cpp'
$rgaExports = Join-Path $PSScriptRoot 'native/camera-exports.map'
foreach ($rgaRequired in @($rgaCompiler, $rgaSource, $rgaExports, (Join-Path $rgaHeaderDirectory 'im2d.h'), (Join-Path $rgaLibraryDirectory 'librga.so'), (Join-Path $rgaLibraryDirectory 'libc++_shared.so'))) {
    if (-not (Test-Path -LiteralPath $rgaRequired)) { throw ('识物Camera2 RGA 复建输入不存在：' + $rgaRequired) }
}
$rgaExpectedDependencies = @{
    'librga.so' = 'E0BE2934482AE780DBC2CD803A36730348C1C575D632CDE2D1E3CDCF62C945F7'
    'libc++_shared.so' = '33F661FC80C90913FE365A2BB6EE0BB7ED4C01B9C797FCECF1E60070E00019D6'
}
foreach ($rgaDependency in $rgaExpectedDependencies.Keys) {
    if ((Get-FileHash -LiteralPath (Join-Path $rgaLibraryDirectory $rgaDependency) -Algorithm SHA256).Hash -ne $rgaExpectedDependencies[$rgaDependency]) {
        throw ('识物Camera2 RGA 链接依赖与已核对版本不符：' + $rgaDependency)
    }
}
$rgaArguments = @(
    '--target=aarch64-linux-android21',
    ('--sysroot=' + (Join-Path $rgaToolchain 'sysroot')),
    '-std=c++17', '-O3', '-fPIC', '-shared', '-fvisibility=hidden',
    '-Wall', '-Wextra', '-Werror',
    ('-I' + $rgaHeaderDirectory), $rgaSource,
    ('-L' + $rgaLibraryDirectory), '-lrga', '-lc++_shared',
    '-Wl,--no-undefined', '-Wl,-soname,libhuoyan_camera_rga.so', '-Wl,-z,max-page-size=16384',
    ('-Wl,--version-script=' + $rgaExports), '-o', $rgaOutput
)
& $rgaCompiler @rgaArguments
if ($LASTEXITCODE -ne 0) { throw ('识物Camera2 RGA 桥复建失败：' + $LASTEXITCODE) }
Get-FileHash -LiteralPath $rgaOutput -Algorithm SHA256 | Format-List Path, Hash
