$ErrorActionPreference = 'Stop'
# 固定本机 NDK；头文件和两项链接依赖均保存在本项目，不读取其他工程或设备系统库。
$rgaNdk = 'D:/AndroidSDK/ndk/25.2.9519653'
$rgaToolchain = Join-Path $rgaNdk 'toolchains/llvm/prebuilt/windows-x86_64'
$rgaProject = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$rgaLibraryDirectory = Join-Path $rgaProject 'app/src/main/jniLibs/arm64-v8a'
$rgaOutput = Join-Path $rgaLibraryDirectory 'libhuoyan_image_rga.so'
$rgaCompiler = Join-Path $rgaToolchain 'bin/clang++.exe'
$rgaHeaderDirectory = Join-Path $PSScriptRoot 'native/include'
$rgaSource = Join-Path $PSScriptRoot 'native/huoyan_image_rga.cpp'
$rgaExports = Join-Path $PSScriptRoot 'native/exports.map'
foreach ($rgaRequired in @($rgaCompiler, $rgaSource, $rgaExports, (Join-Path $rgaHeaderDirectory 'im2d.h'), (Join-Path $rgaLibraryDirectory 'librga.so'), (Join-Path $rgaLibraryDirectory 'libc++_shared.so'))) {
    if (-not (Test-Path -LiteralPath $rgaRequired)) { throw ('RGA 复建输入不存在：' + $rgaRequired) }
}
$rgaExpectedDependencies = @{
    'librga.so' = 'E0BE2934482AE780DBC2CD803A36730348C1C575D632CDE2D1E3CDCF62C945F7'
    'libc++_shared.so' = '33F661FC80C90913FE365A2BB6EE0BB7ED4C01B9C797FCECF1E60070E00019D6'
}
foreach ($rgaDependency in $rgaExpectedDependencies.Keys) {
    if ((Get-FileHash -LiteralPath (Join-Path $rgaLibraryDirectory $rgaDependency) -Algorithm SHA256).Hash -ne $rgaExpectedDependencies[$rgaDependency]) {
        throw ('RGA 链接依赖与已核对版本不符：' + $rgaDependency)
    }
}
$rgaArguments = @(
    '--target=aarch64-linux-android21',
    ('--sysroot=' + (Join-Path $rgaToolchain 'sysroot')),
    '-std=c++17', '-O3', '-fPIC', '-shared', '-fvisibility=hidden',
    '-Wall', '-Wextra', '-Werror',
    ('-I' + $rgaHeaderDirectory), $rgaSource,
    ('-L' + $rgaLibraryDirectory), '-lrga', '-lc++_shared',
    '-Wl,--no-undefined', '-Wl,-soname,libhuoyan_image_rga.so', '-Wl,-z,max-page-size=16384',
    ('-Wl,--version-script=' + $rgaExports), '-o', $rgaOutput
)
& $rgaCompiler @rgaArguments
if ($LASTEXITCODE -ne 0) { throw ('RGA 桥复建失败：' + $LASTEXITCODE) }
# 只输出正式桥和控制台摘要；不在项目内生成临时日志、对象文件或 ELF 报告。
Get-FileHash -LiteralPath $rgaOutput -Algorithm SHA256 | Format-List Path, Hash
