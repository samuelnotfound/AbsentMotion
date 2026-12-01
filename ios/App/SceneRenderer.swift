import CoreGraphics
import CoreText
import Foundation

enum SceneRenderer {
    static func draw(_ project: Project, frame: Int, in context: CGContext, bounds: CGRect,
                     image: (String) -> CGImage?, selected: [Int]? = nil) {
        guard !bounds.isEmpty else { return }
        let scale = min(bounds.width / CGFloat(project.width), bounds.height / CGFloat(project.height))
        let canvas = CGRect(x: 0, y: 0, width: project.width, height: project.height)
        context.saveGState()
        context.translateBy(x: bounds.midX - canvas.width * scale / 2, y: bounds.midY - canvas.height * scale / 2)
        context.scaleBy(x: scale, y: scale)
        context.clip(to: canvas)
        context.setFillColor((ProjectColor(project.root["bgcolor"] ?? "") ?? ProjectColor(0)).cgColor)
        context.fill(canvas)
        let time = project.center(of: frame)
        draw(project.layers, at: time, in: context, image: image)
        if let selected {
            outline(project, id: selected, sceneTime: time, in: context, lineWidth: 1.5 / scale)
        }
        context.restoreGState()
    }

    private static func draw(_ layers: [ProjectLayer], at time: Int, in context: CGContext, image: (String) -> CGImage?) {
        for layer in layers where !layer.hidden && time >= layer.start && time <= layer.end {
            context.saveGState()
            applyTransform(layer, at: time, in: context)
            let opacity = layer.values(.opacity, at: time)[0]
            context.setAlpha(max(0, min(1, opacity)))
            if layer.kind == "embedScene" {
                context.beginTransparencyLayer(auxiliaryInfo: nil)
                let nested = layer.node.child("scene")
                let width = number(nested?["width"], default: 1080, limit: 16384)
                let height = number(nested?["height"], default: 1080, limit: 16384)
                context.translateBy(x: -width / 2, y: -height / 2)
                let groupBounds = CGRect(x: 0, y: 0, width: width, height: height)
                if nested?["precompose"] == "fixedResolution" { context.clip(to: groupBounds) }
                if let background = ProjectColor(nested?["bgcolor"] ?? ""), background.component(24) > 0 {
                    context.setFillColor(background.cgColor)
                    context.fill(groupBounds)
                }
                draw(layer.children, at: layer.nestedTime(at: time), in: context, image: image)
                context.endTransparencyLayer()
            } else {
                drawLayer(layer, at: time, in: context, image: image)
            }
            context.restoreGState()
        }
    }

    private static func drawLayer(_ layer: ProjectLayer, at time: Int, in context: CGContext, image: (String) -> CGImage?) {
        let progress = layer.normalized(time)
        let color = ProjectColor(layer.node.child("fillColor")?.track(at: progress) ?? "") ?? ProjectColor(0xffffffff)
        if layer.kind == "text" {
            drawText(layer, color: color, in: context)
            return
        }
        guard let outline = shapePath(layer, at: progress) else { return }
        if let uri = layer.media, let frame = image(uri) {
            drawImage(frame, clippedTo: outline, mode: layer.node["mediaFillMode"], in: context)
        } else if layer.node["fillType"] == "color" {
            context.setFillColor(color.cgColor)
            context.addPath(outline)
            context.fillPath()
        }
    }

    private static func shapePath(_ layer: ProjectLayer, at progress: Double) -> CGPath? {
        guard layer.kind == "shape", let shape = layer.node["s"], Project.basicShapes.contains(shape) else { return nil }
        let properties = layer.node.children.filter { $0.name == "property" }
        let size = properties.first { $0["name"] == "size" }?.numbers(at: progress, defaults: [100, 100]) ?? [100, 100]
        let x = min(65_536, abs(size[0]))
        let y = min(65_536, abs(size[1]))
        let bounds = CGRect(x: -x, y: -y, width: 2 * x, height: 2 * y)
        switch shape {
        case ".circle":
            return CGPath(ellipseIn: bounds, transform: nil)
        case ".roundrect":
            let radius = properties.first { $0["name"] == "cornerRadius" }?.numbers(at: progress, defaults: [25])[0] ?? 25
            let corner = max(0, min(x, y, radius))
            return CGPath(roundedRect: bounds, cornerWidth: corner, cornerHeight: corner, transform: nil)
        default:
            return CGPath(rect: bounds, transform: nil)
        }
    }

    private static func drawImage(_ image: CGImage, clippedTo path: CGPath, mode: String?, in context: CGContext) {
        let bounds = path.boundingBoxOfPath
        let native = CGSize(width: image.width, height: image.height)
        let widthScale = bounds.width / native.width
        let heightScale = bounds.height / native.height
        let scale = mode == "fit" ? min(widthScale, heightScale) : max(widthScale, heightScale)
        let size = mode == "stretch" ? bounds.size : CGSize(width: native.width * scale, height: native.height * scale)
        context.saveGState()
        context.addPath(path)
        context.clip()
        context.scaleBy(x: 1, y: -1)
        context.draw(image, in: CGRect(x: bounds.midX - size.width / 2, y: -bounds.midY - size.height / 2,
                                      width: size.width, height: size.height))
        context.restoreGState()
    }

    private static func drawText(_ layer: ProjectLayer, color: ProjectColor, in context: CGContext) {
        guard let text = layer.node.child("content")?.text, !text.isEmpty else { return }
        let size = max(1, number(layer.node["size"], default: 18, limit: 4096))
        let width = max(1, number(layer.node["wrapWidth"], default: 512, limit: 16384))
        let alignment: CTTextAlignment
        switch layer.node["align"] {
        case "center": alignment = .center
        case "right": alignment = .right
        default: alignment = .left
        }
        var value = alignment
        let style = withUnsafePointer(to: &value) { pointer in
            var settings = CTParagraphStyleSetting(spec: .alignment, valueSize: MemoryLayout<CTTextAlignment>.size, value: pointer)
            return CTParagraphStyleCreate(&settings, 1)
        }
        let attributes: [NSAttributedString.Key: Any] = [
            NSAttributedString.Key(kCTFontAttributeName as String): CTFontCreateWithName(
                (layer.node["font"].flatMap { $0.isEmpty ? nil : $0 } ?? "Helvetica") as CFString, size, nil),
            NSAttributedString.Key(kCTForegroundColorAttributeName as String): color.cgColor,
            NSAttributedString.Key(kCTParagraphStyleAttributeName as String): style
        ]
        let string = NSAttributedString(string: text, attributes: attributes)
        let setter = CTFramesetterCreateWithAttributedString(string)
        let offered = CGSize(width: width, height: 32_768)
        let measured = CTFramesetterSuggestFrameSizeWithConstraints(setter, CFRange(), nil, offered, nil)
        let height = ceil(measured.height) + 2
        let path = CGPath(rect: CGRect(x: -width / 2, y: -height / 2, width: width, height: height), transform: nil)
        let frame = CTFramesetterCreateFrame(setter, CFRange(), path, nil)
        context.saveGState()
        context.scaleBy(x: 1, y: -1)
        context.textMatrix = .identity
        CTFrameDraw(frame, context)
        context.restoreGState()
    }

    private static func applyTransform(_ layer: ProjectLayer, at time: Int, in context: CGContext) {
        let location = layer.values(.location, at: time)
        let scale = layer.values(.scale, at: time)
        let rotation = layer.values(.rotation, at: time)[0]
        let pivot = layer.values(.pivot, at: time)
        let skew = layer.values(.skew, at: time)
        context.translateBy(x: location[0], y: location[1])
        context.rotate(by: rotation * .pi / 180)
        context.concatenate(CGAffineTransform(a: 1, b: tan(skew[1]), c: tan(skew[0]), d: 1, tx: 0, ty: 0))
        context.scaleBy(x: scale[0], y: scale[1])
        context.translateBy(x: -pivot[0], y: -pivot[1])
    }

    private static func outline(_ project: Project, id: [Int], sceneTime: Int, in context: CGContext, lineWidth: CGFloat) {
        context.saveGState()
        defer { context.restoreGState() }
        var time = sceneTime
        for depth in 1...id.count {
            guard let layer = project.layer(Array(id.prefix(depth))), !layer.hidden,
                  (layer.start...layer.end).contains(time) else { return }
            applyTransform(layer, at: time, in: context)
            if depth == id.count {
                if let path = shapePath(layer, at: layer.normalized(time)) {
                    context.addPath(path)
                    context.setStrokeColor(ProjectColor(0xffff986f).cgColor)
                    context.setLineWidth(lineWidth)
                    context.strokePath()
                }
            } else {
                let nested = layer.node.child("scene")
                context.translateBy(x: -number(nested?["width"], default: 1080, limit: 16384) / 2,
                                    y: -number(nested?["height"], default: 1080, limit: 16384) / 2)
                time = layer.nestedTime(at: time)
            }
        }
    }

    private static func number(_ string: String?, default fallback: Double, limit: Double) -> CGFloat {
        guard let value = Double(string ?? ""), value.isFinite else { return fallback }
        return max(-limit, min(limit, value))
    }
}

extension ProjectColor {
    var cgColor: CGColor {
        CGColor(red: component(16), green: component(8), blue: component(0), alpha: component(24))
    }
}
