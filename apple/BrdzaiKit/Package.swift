// swift-tools-version: 5.10
import PackageDescription

let package = Package(
    name: "BrdzaiKit",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "BrdzaiKit", targets: ["BrdzaiKit"])],
    targets: [
        .target(name: "BrdzaiKit"),
        .testTarget(name: "BrdzaiKitTests", dependencies: ["BrdzaiKit"]),
    ]
)
