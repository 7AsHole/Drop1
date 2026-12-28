fn main() {
    println!("cargo:rerun-if-changed=asset/drop.ico");
    winresource::WindowsResource::new()
        .set_icon("asset/drop.ico")
        .compile()
        .unwrap();
}
