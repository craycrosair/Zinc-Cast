// swift-tools-version: 6.0
// ZincCastKit: platform-independent Zinc Cast logic (models, queues, player and cast state).
// Foundation only, so it builds and tests on Linux as well as iOS and macOS.
import PackageDescription

let package = Package(
    name: "ZincCastKit",
    platforms: [
        .iOS(.v17),
        .macOS(.v14),
    ],
    products: [
        .library(name: "ZincCastKit", targets: ["ZincCastKit"]),
    ],
    targets: [
        .target(name: "ZincCastKit"),
        .testTarget(name: "ZincCastKitTests", dependencies: ["ZincCastKit"], resources: [.copy("Films")]),
    ]
)
