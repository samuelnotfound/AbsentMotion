import Foundation

extension ProjectNode {
    func numbers(at time: Double, defaults: [Double]) -> [Double] {
        var values = track(at: time).mapComponents(defaults)
        for axis in children where axis.name == "axis" {
            if let index = Int(axis["index"] ?? ""), values.indices.contains(index),
               let number = Double(axis.track(at: time).trimmingCharacters(in: .whitespaces)), number.isFinite {
                values[index] = number
            }
        }
        return values
    }

    var keyTimes: [Double] {
        children.flatMap { node -> [Double] in
            if node.name == "axis" { return node.keyTimes }
            if node.name == "kf", let time = Double(node["t"] ?? ""), time.isFinite { return [time] }
            return []
        }
    }

    func track(at time: Double) -> String {
        let keys = children.compactMap { node -> (time: Double, value: String, curve: String)? in
            guard node.name == "kf", let t = Double(node["t"] ?? ""), t.isFinite,
                  let value = node["v"] else { return nil }
            return (t, value, node["e"] ?? "linear")
        }.sorted { $0.time < $1.time }
        guard let first = keys.first, let last = keys.last else { return self["value"] ?? "" }
        if time <= first.time { return first.value }
        guard let index = keys.firstIndex(where: { $0.time > time }) else { return last.value }
        let a = keys[index - 1]
        let b = keys[index]
        let amount = Self.ease((time - a.time) / (b.time - a.time), curve: b.curve)
        let from = a.value.split(separator: ",", omittingEmptySubsequences: false)
        let to = b.value.split(separator: ",", omittingEmptySubsequences: false)
        guard from.count == to.count else { return a.value }
        if let colorA = ProjectColor(a.value), let colorB = ProjectColor(b.value) {
            return colorA.blend(to: colorB, amount: amount).xml
        }
        return zip(from, to).map { left, right in
            guard let x = Double(left), let y = Double(right), x.isFinite, y.isFinite else {
                return String(left)
            }
            return String(x * (1 - amount) + y * amount)
        }.joined(separator: ",")
    }

    private static func ease(_ time: Double, curve: String) -> Double {
        let words = curve.split(whereSeparator: \.isWhitespace)
        let prefixes = words.prefix { $0 == "local" || $0 == "reverse" }
        let reverse = !prefixes.filter { $0 == "reverse" }.count.isMultiple(of: 2)
        let result = easeCurve(reverse ? 1 - time : time, parts: Array(words.dropFirst(prefixes.count)))
        return reverse ? 1 - result : result
    }

    private static func easeCurve(_ amount: Double, parts: [Substring]) -> Double {
        if parts.first == "step", parts.count == 3,
           let length = Double(parts[1]), length.isFinite, length > 0,
           let smoothing = Double(parts[2]), smoothing.isFinite {
            let stair = floor(amount / length)
            let rise = smoothing * length
            let into = amount - stair * length - (length - rise)
            if !stair.isFinite { return amount }
            if rise <= 0 || into <= 0 { return length * stair }
            let progress = into / rise
            return length * (stair + progress * progress * (3 - 2 * progress))
        }
        guard parts.first == "cubicBezier", parts.count == 5 else { return amount }
        let points = parts.dropFirst().compactMap { Double($0) }
        guard points.count == 4, points.allSatisfy({ $0.isFinite }),
              (0...1).contains(points[0]), (0...1).contains(points[2]) else { return amount }

        func cubic(_ t: Double, _ a: Double, _ b: Double) -> Double {
            let back = 1 - t
            return 3 * back * back * t * a + 3 * back * t * t * b + t * t * t
        }

        var low = 0.0
        var high = 1.0
        for _ in 0..<20 {
            let middle = (low + high) / 2
            if cubic(middle, points[0], points[2]) < amount { low = middle } else { high = middle }
        }
        return cubic((low + high) / 2, points[1], points[3])
    }

    mutating func setNumbers(_ values: [Double], at time: Double?, tolerance: Double, keyUnchanged: Bool) {
        let formatted = values.map { String(format: "%.6f", locale: Locale(identifier: "en_US_POSIX"), $0) }
        let axes = content.indices.filter { content[$0].element?.name == "axis" }
        if !axes.isEmpty {
            let previous = numbers(at: time ?? 0, defaults: values)
            let combined = children.filter { $0.name == "kf" }
            for index in values.indices where (keyUnchanged && index < 2) || abs(previous[index] - values[index]) > 0.000001 {
                let existing = axes.first { content[$0].element?["index"] == String(index) }
                var track = existing.flatMap { content[$0].element } ?? ProjectNode(
                    name: "axis", attributes: ["index": String(index)],
                    content: combined.map { source in
                        var key = source
                        key["v"] = String((source["v"] ?? "").mapComponents(previous)[index])
                        return .node(key)
                    }
                )
                track.setValue(formatted[index], at: time, tolerance: tolerance)
                if let existing { content[existing] = .node(track) } else { content.append(.node(track)) }
            }
        } else {
            setValue(formatted.joined(separator: ","), at: time, tolerance: tolerance)
        }
    }

    private mutating func setValue(_ value: String, at time: Double?, tolerance: Double) {
        guard let time else {
            self["value"] = value
            return
        }
        let match = content.firstIndex { item in
            guard let key = item.element, key.name == "kf", let t = Double(key["t"] ?? "") else { return false }
            return abs(t - time) <= tolerance
        }
        if let match, var key = content[match].element {
            key["v"] = value
            content[match] = .node(key)
        } else {
            content.append(.node(ProjectNode(
                name: "kf", attributes: ["t": String(format: "%.9f", locale: Locale(identifier: "en_US_POSIX"), time), "v": value]
            )))
        }
    }
}

extension String {
    fileprivate func mapComponents(_ defaults: [Double]) -> [Double] {
        let parts = split(separator: ",", omittingEmptySubsequences: false)
        return defaults.enumerated().map { index, initial in
            guard parts.indices.contains(index), let value = Double(parts[index].trimmingCharacters(in: .whitespaces)),
                  value.isFinite else { return initial }
            return value
        }
    }
}

struct ProjectColor: Equatable {
    let argb: UInt32

    init(_ argb: UInt32) { self.argb = argb }

    init?(_ xml: String) {
        guard xml.first == "#", xml.count == 9, let value = UInt32(xml.dropFirst(), radix: 16) else { return nil }
        argb = value
    }

    var xml: String { String(format: "#%08x", argb) }

    func component(_ shift: Int) -> Double {
        Double((argb >> shift) & 255) / 255
    }

    func blend(to other: Self, amount: Double) -> Self {
        var value: UInt32 = 0
        for shift in [0, 8, 16, 24] {
            let next = component(shift) * (1 - amount) + other.component(shift) * amount
            guard next.isFinite else { return self }
            value |= UInt32((min(1, max(0, next)) * 255).rounded()) << shift
        }
        return Self(value)
    }
}
