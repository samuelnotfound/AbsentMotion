// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "AbsentMotionProject",
    platforms: [.macOS(.v13), .iOS(.v17)],
    targets: [
        .target(name: "AbsentMotionProject", path: "Model"),
        .testTarget(name: "AbsentMotionProjectTests", dependencies: ["AbsentMotionProject"], path: "Tests")
    ]
)
