fn main() {
    println!("cargo:rerun-if-changed=../build.gradle.kts");
    let gradle = std::fs::read_to_string("../build.gradle.kts").expect("需要完整项目源码");
    let version = gradle
        .lines()
        .find_map(|line| {
            line.strip_prefix("val pluginVersion = \"")
                .and_then(|s| s.strip_suffix('"'))
        })
        .expect("未找到插件版本");
    println!("cargo:rustc-env=AURA_VERSION={version}");
}
