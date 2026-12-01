import Foundation

struct Project: Equatable, Sendable {
    static let layerTags: Set<String> = ["shape", "text", "drawing", "embedScene", "camera", "audio", "nullobj", "model", "light"]
    static let basicShapes: Set<String> = [".rect", ".circle", ".roundrect"]

    var root: ProjectNode

    init(data: Data) throws {
        root = try ProjectXML.read(data)
    }

    init(title: String, width: Int, height: Int, fps: Int) {
        root = ProjectNode(name: "scene", attributes: [
            "title": title, "width": String(width), "height": String(height),
            "exportWidth": String(width), "exportHeight": String(height),
            "totalTime": "0", "fps": String(fps), "bgcolor": "#ff17181e",
            "am": "app.absentmotion", "amver": "1002592", "ffver": "106",
            "amplatform": "ios", "precompose": "dynamicResolution"
        ])
    }

    var title: String { root["title"].flatMap { $0.isEmpty ? nil : $0 } ?? "Untitled Project" }
    var width: Int { bounded(root["width"], fallback: 1080, in: 1...16384) }
    var height: Int { bounded(root["height"], fallback: 1080, in: 1...16384) }
    var fps: Int { bounded(root["fps"], fallback: 30, in: 1...1000) }
    var endTime: Int { bounded(root["totalTime"], fallback: 0, in: 0...Int(Int32.max)) }
    var lastFrame: Int { frame(at: endTime) }
    var bookmarks: [Int] { root.children.filter { $0.name == "bookmark" }.compactMap { Int($0["t"] ?? "") }.map(frame(at:)) }

    func frame(at milliseconds: Int) -> Int {
        let milliseconds = min(Int(Int32.max), max(0, milliseconds))
        return ((milliseconds + 1) * fps - 1) / 1000
    }

    func start(of frame: Int) -> Int { frame * 1000 / fps }
    func center(of frame: Int) -> Int { (2 * frame + 1) * 500 / fps }

    var workArea: Range<Int> {
        let lower = min(lastFrame, max(0, workAreaFrame("workAreaStart", fallback: 0)))
        let upper = min(lastFrame + 1, max(lower + 1, workAreaFrame("workAreaEnd", fallback: lastFrame + 1)))
        return lower..<upper
    }

    mutating func setWorkArea(start lower: Int, end upper: Int) {
        let lower = min(lastFrame, max(0, lower))
        let upper = min(lastFrame + 1, max(lower + 1, upper))
        for (key, frame) in [("workAreaStart", lower), ("workAreaEnd", upper)] {
            if workAreaFrame(key, fallback: -1) != frame || root[key + "Ms"] == nil {
                root[key + "Ms"] = String(start(of: frame))
            }
            root[key] = String(frame)
        }
    }

    private func workAreaFrame(_ edge: String, fallback: Int) -> Int {
        if let time = Int32(root[edge + "Ms"] ?? "") { return (max(0, Int(time)) * fps + 500) / 1000 }
        return Int(root[edge] ?? "") ?? fallback
    }

    var layers: [ProjectLayer] { Self.layers(in: root) }

    static func layers(in scene: ProjectNode, parent: [Int] = []) -> [ProjectLayer] {
        scene.content.enumerated().compactMap { index, item in
            guard let node = item.element, layerTags.contains(node.name) else { return nil }
            return ProjectLayer(id: parent + [index], node: node)
        }
    }

    func layer(_ id: [Int]) -> ProjectLayer? {
        var scene = root
        for offset in id.indices {
            guard scene.content.indices.contains(id[offset]), let node = scene.content[id[offset]].element else { return nil }
            if offset == id.count - 1, Self.layerTags.contains(node.name) {
                return ProjectLayer(id: id, node: node)
            }
            guard let nested = node.child("scene") else { return nil }
            scene = nested
        }
        return nil
    }

    func localTime(for id: [Int], at globalTime: Int) -> Int {
        var time = globalTime
        for depth in 1..<max(1, id.count) {
            if let layer = layer(Array(id.prefix(depth))) {
                time = layer.nestedTime(at: time)
            }
        }
        return time
    }

    mutating func update(_ id: [Int], _ update: (inout ProjectNode) -> Void) {
        Self.update(scene: &root, id: id[...], update)
    }

    private static func update(scene: inout ProjectNode, id: ArraySlice<Int>, _ change: (inout ProjectNode) -> Void) {
        guard let index = id.first, scene.content.indices.contains(index),
              var node = scene.content[index].element, layerTags.contains(node.name) else { return }
        if id.count == 1 {
            change(&node)
        } else if var nested = node.child("scene") {
            update(scene: &nested, id: id.dropFirst(), change)
            node.setChild(nested)
        }
        scene.content[index] = .node(node)
    }

    mutating func addLayer(_ kind: LayerKind, at frame: Int, imageURI: String? = nil) -> [Int] {
        let id = nextLayerID()
        let first = start(of: frame)
        let last = max(first + 1, start(of: frame + fps * 3) - 1)
        var node = ProjectNode(name: kind == .text ? "text" : "shape", attributes: [
            "id": id, "label": kind.rawValue, "startTime": String(first), "endTime": String(last),
            "fillType": imageURI == nil ? "color" : "media"
        ])
        node.setChild(ProjectNode(name: "transform", content: [
            .node(ProjectNode(name: "location", attributes: ["value": "\(Double(width) / 2),\(Double(height) / 2),0"]))
        ]))
        node.setChild(ProjectNode(name: "fillColor", attributes: ["value": kind == .text ? "#ffffffff" : "#fff07850"]))
        if kind == .text {
            node["size"] = String(Double(min(width, height)) / 12)
            node["wrapWidth"] = String(width * 3 / 4)
            node["align"] = "center"
            node.setChild(ProjectNode(name: "content", content: [.text("Text")]))
        } else {
            node["s"] = kind == .circle ? ".circle" : ".rect"
            let radius = max(1, min(width, height) / 5)
            node.setChild(ProjectNode(name: "property", attributes: ["name": "size", "type": "vec2", "value": "\(radius),\(radius)"]))
            node["fillImage"] = imageURI
            if imageURI != nil { node["mediaFillMode"] = "fit" }
        }
        root["totalTime"] = String(max(endTime, last))
        let index = root.content.count
        root.content.append(.node(node))
        return [index]
    }

    mutating func addMedia(uri: String, filename: String, width: Int, height: Int) {
        root.content.append(.node(ProjectNode(name: "media", attributes: [
            "uri": uri, "filename": filename, "title": filename, "type": "image",
            "width": String(width), "height": String(height)
        ])))
    }

    mutating func setTransform(_ id: [Int], property: TransformProperty, values: [Double], frame: Int, forceKey: Bool) {
        guard let layer = layer(id), !layer.locked,
              values.count == property.defaults.count, values.allSatisfy({ $0.isFinite }) else { return }
        let duration = Double(max(1, layer.end - layer.start))
        let time = localTime(for: id, at: start(of: frame))
        update(id) { node in
            var transform = node.child("transform") ?? ProjectNode(name: "transform")
            var track = transform.child(property.rawValue) ?? ProjectNode(name: property.rawValue)
            guard !track.children.contains(where: { $0.name == "valueLink" }) else { return }
            let keyTime = forceKey || !track.keyTimes.isEmpty ? Double(time - layer.start) / duration : nil
            track.setNumbers(values, at: keyTime, tolerance: 0.001 / duration, keyUnchanged: forceKey)
            transform.setChild(track)
            node.setChild(transform)
        }
    }

    mutating func setText(_ id: [Int], _ value: String) {
        update(id) { node in
            guard node.name == "text", node["lock"] != "all" else { return }
            var content = node.child("content") ?? ProjectNode(name: "content")
            guard content.children.isEmpty else { return }
            content.content.removeAll { if case .text = $0 { return true }; return false }
            content.content.append(.text(value))
            node.setChild(content)
        }
    }

    func xml() -> Data {
        var output = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
        root.write(to: &output)
        return Data(output.utf8)
    }

    private func nextLayerID() -> String {
        var used: Set<String> = []
        func visit(_ node: ProjectNode) {
            if Self.layerTags.contains(node.name), let id = node["id"] { used.insert(id) }
            for child in node.children { visit(child) }
        }
        visit(root)
        let id = (10_000_000...).first { !used.contains(String($0)) }
        return String(id ?? 10_000_000)
    }
}

enum LayerKind: String, CaseIterable {
    case rectangle = "Rectangle"
    case circle = "Circle"
    case text = "Text"
    case image = "Image"
}

enum TransformProperty: String, CaseIterable, Identifiable {
    case location, scale, rotation, opacity, pivot, skew

    var id: Self { self }

    var title: String {
        switch self {
        case .location: "Position"
        case .scale: "Scale"
        case .rotation: "Rotation"
        case .opacity: "Opacity"
        case .pivot: "Pivot"
        case .skew: "Skew"
        }
    }

    var defaults: [Double] {
        switch self {
        case .location, .pivot: [0, 0, 0]
        case .scale: [1, 1, 1]
        case .opacity: [1]
        case .rotation: [0]
        case .skew: [0, 0]
        }
    }

    var displayMultiplier: Double {
        switch self {
        case .scale, .opacity: 100
        case .skew: 180 / .pi
        default: 1
        }
    }
}

struct ProjectLayer: Identifiable {
    let id: [Int]
    let node: ProjectNode

    var title: String { node["label"].flatMap { $0.isEmpty ? nil : $0 } ?? node.child("content")?.text ?? kind }
    var kind: String { node.name }
    var start: Int { bounded(node["startTime"], fallback: 0, in: Int(Int32.min)...Int(Int32.max)) }
    var end: Int { bounded(node["endTime"], fallback: start, in: start...Int(Int32.max)) }
    var hidden: Bool { node["hidden"] == "true" }
    var locked: Bool { node["lock"] == "all" }
    var media: String? { node["fillType"] == "media" ? node["fillImage"] : nil }
    var visibleImageReferences: [String] {
        if hidden { return [] }
        return [media].compactMap { $0 } + children.flatMap(\.visibleImageReferences)
    }

    var children: [Self] { node.child("scene").map { Project.layers(in: $0, parent: id) } ?? [] }

    func normalized(_ time: Int) -> Double { Double(time - start) / Double(max(1, end - start)) }

    func values(_ property: TransformProperty, at time: Int) -> [Double] {
        node.child("transform")?.child(property.rawValue)?.numbers(at: normalized(time), defaults: property.defaults)
            ?? property.defaults
    }

    func nestedTime(at time: Int) -> Int {
        let cut = bounded(node["inTime"], fallback: 0, in: Int(Int32.min)...Int(Int32.max))
        return time - start + cut
    }

    var keyTimes: [Int] {
        node.child("transform")?.children.flatMap(\.keyTimes).compactMap {
            let time = Double(start) + Double(end - start) * $0
            guard time >= Double(Int32.min), time <= Double(Int32.max) else { return nil }
            return Int(time.rounded())
        } ?? []
    }

    var unsupported: Bool {
        !["shape", "text", "embedScene", "nullobj"].contains(kind)
        || (kind == "shape" && !Project.basicShapes.contains(node["s"] ?? ""))
        || node["threeD"] == "true" || node["motionBlur"] == "true" || node["collapseTransforms"] == "true"
        || node["renderSpace"] == "scene" || node["outlineShape"] != nil
        || node["blending"] != nil && node["blending"] != "normal"
        || node["speed"] != nil && node["speed"] != "1"
        || node.children.contains { ["border", "shadow", "stroke", "gradient", "edge", "speedMap"].contains($0.name) }
        || node["parent"] != nil || node["link"] != nil || node["mask"] != nil
        || node["fillVideo"] != nil
        || !["none", "media", "color"].contains(node["fillType"] ?? "none")
        || node.children.contains { $0.name == "effect" && $0["hidden"] != "true" }
        || children.contains { !$0.hidden && $0.unsupported }
    }
}

private func bounded(_ text: String?, fallback: Int, in range: ClosedRange<Int>) -> Int {
    min(range.upperBound, max(range.lowerBound, Int(text ?? "") ?? fallback))
}
