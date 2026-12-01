import SwiftUI
import UniformTypeIdentifiers
import UIKit
import AbsentMotionCompose

struct EditorView: View {
    @Binding var document: SceneDocument
    @StateObject private var media = ProjectMedia()
    @State private var frame = 0
    @State private var selected: [Int]?
    @State private var expanded: Set<[Int]> = []
    @State private var playing = false
    @State private var inspector = false
    @State private var previewOptions = false
    @State private var rulerDrag: RulerDrag?
    @State private var draftWorkArea: Range<Int>?
    @State private var clipboardOptions = false
    @State private var editTitle = false
    @State private var title = ""
    @State private var importingImage = false
    @State private var relinkingURI: String?
    @State private var message: String?
    @State private var exportTask: Task<Void, Never>?
    @State private var exportedVideo: ExportedVideo?
    @State private var dragOrigin: [Double]?
    @Environment(\.scenePhase) private var phase
    @Environment(\.undoManager) private var undoManager

    private var project: Project { document.project }
    private var currentLayer: ProjectLayer? { selected.flatMap(project.layer) }
    private var currentFrame: Int { min(frame, project.lastFrame) }

    var body: some View {
        GeometryReader { geometry in
            VStack(spacing: 0) {
                preview
                    .frame(height: max(100, geometry.size.height * 0.52))
                transport
                Divider()
                timeline
            }
        }
        .background(Color(red: 0.10, green: 0.11, blue: 0.14))
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button { title = project.title; editTitle = true } label: {
                    Label("Rename Project", systemImage: "pencil")
                }
                Menu {
                    Button("Export Work Area", systemImage: "square.and.arrow.up") { startExport() }
                        .disabled(project.layers.isEmpty || exportTask != nil)
                    Divider()
                    Button("Rectangle", systemImage: "rectangle") { insert(.rectangle) }
                    Button("Circle", systemImage: "circle") { insert(.circle) }
                    Button("Text", systemImage: "textformat") { insert(.text) }
                    Button("Image", systemImage: "photo") { openImage() }
                    if let uri = currentLayer?.media {
                        Button("Relink Selected Image", systemImage: "link") { openImage(relinking: uri) }
                    }
                } label: {
                    Label("Add Layer", systemImage: "plus")
                }
            }
        }
        .preferredColorScheme(.dark)
        .tint(Color(red: 1, green: 0.58, blue: 0.43))
        .task(id: playing) {
            if playing { await playback() }
        }
        .onChange(of: phase) { _, next in
            if next != .active { playing = false }
        }
        .overlay {
            if let exportTask {
                VStack(spacing: 16) {
                    ProgressView("Exporting Work Area")
                    Button("Cancel") { exportTask.cancel() }
                }
                .padding(24)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
            }
        }
        .sheet(item: $exportedVideo) { video in
            ShareLink(item: video.url, preview: SharePreview(video.title, image: Image(systemName: "film"))) {
                Label("Share Video", systemImage: "square.and.arrow.up")
                    .font(.headline)
            }
            .presentationDetents([.height(140)])
        }
        .sheet(isPresented: $inspector) {
            if let selected {
                LayerInspector(project: $document.project, layerID: selected, frame: currentFrame)
                    .presentationDetents([.medium, .large])
            }
        }
        .confirmationDialog("Clipboard", isPresented: $clipboardOptions) {
            Button("Copy Transform") { copyTransform() }.disabled(currentLayer == nil)
            Button("Paste Transform") { pasteTransform() }.disabled(currentLayer == nil || currentLayer?.locked == true)
        }
        .confirmationDialog("Preview Options", isPresented: $previewOptions) {
            Button("Layer Controls") { inspector = true }.disabled(currentLayer == nil)
            Button("Set Work Area Start") { trimWorkArea(start: true) }
            Button("Set Work Area End") { trimWorkArea(start: false) }
            Button("Reset Work Area") {
                document.project.setWorkArea(start: 0, end: project.lastFrame + 1)
            }
        }
        .alert("Rename Project", isPresented: $editTitle) {
            TextField("Name", text: $title)
            Button("Cancel", role: .cancel) {}
            Button("Rename") {
                let name = title.trimmingCharacters(in: .whitespacesAndNewlines)
                if !name.isEmpty { document.project.root["title"] = name }
            }
        }
        .alert("AbsentMotion", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK") { message = nil }
        } message: {
            Text(message ?? "")
        }
        .fileImporter(isPresented: $importingImage, allowedContentTypes: [.image]) { result in
            importImage(result)
        }
    }

    private var preview: some View {
        GeometryReader { geometry in
            let snapshot = project
            let activeFrame = currentFrame
            let selection = selected
            let images = media.imageFiles
            Canvas { graphics, size in
                graphics.withCGContext { context in
                    SceneRenderer.draw(snapshot, frame: activeFrame, in: context,
                                       bounds: CGRect(origin: .zero, size: size),
                                       image: { images.image($0) }, selected: selection)
                }
            }
            .id(media.revision)
            .background(.black)
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 5).onChanged { drag in
                moveLayer(drag.translation, in: geometry.size)
            }.onEnded { _ in dragOrigin = nil })
            .accessibilityLabel("Project preview")
            .overlay(alignment: .topTrailing) {
                if project.layers.contains(where: \.unsupported) {
                    Button {
                        message = "This project contains layers or effects the iOS preview can’t fully render. Their settings are kept in the XML."
                    } label: {
                        Image(systemName: "exclamationmark.triangle")
                            .padding(8)
                            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 8))
                    }
                    .accessibilityLabel("Preview compatibility")
                    .padding(8)
                }
            }
        }
    }

    private var transport: some View {
        EditorPlayBar(playing: playing, canUndo: undoManager?.canUndo == true, canRedo: undoManager?.canRedo == true,
                      onAction: transportAction)
            .frame(height: 46)
    }

    private func transportAction(_ action: PlayBarAction) {
        switch action {
        case .undo:
            playing = false
            undoManager?.undo()
            if currentLayer == nil { selected = nil }
        case .redo:
            playing = false
            undoManager?.redo()
            if currentLayer == nil { selected = nil }
        case .previous: jump(forward: false)
        case .playback:
            if project.lastFrame > 0 { playing.toggle() }
        case .next: jump(forward: true)
        case .workStart: trimWorkArea(start: true)
        case .workEnd: trimWorkArea(start: false)
        case .clipboard:
            playing = false
            clipboardOptions = true
        case .preview:
            playing = false
            previewOptions = true
        default: break
        }
    }

    private func trimWorkArea(start: Bool) {
        playing = false
        let original = project.workArea
        if start {
            document.project.setWorkArea(start: currentFrame, end: original.upperBound)
        } else {
            document.project.setWorkArea(start: min(original.lowerBound, currentFrame), end: currentFrame + 1)
        }
        if original != project.workArea { UISelectionFeedbackGenerator().selectionChanged() }
    }

    private static let transformClipboardType = "app.absentmotion.layer-transform"

    private func copyTransform() {
        guard let layer = currentLayer else { return }
        let time = project.localTime(for: layer.id, at: project.start(of: currentFrame))
        let values = Dictionary(uniqueKeysWithValues: TransformProperty.allCases.map {
            ($0.rawValue, layer.values($0, at: time))
        })
        guard let data = try? JSONEncoder().encode(values) else { return }
        UIPasteboard.general.setData(data, forPasteboardType: Self.transformClipboardType)
    }

    private func pasteTransform() {
        guard let layer = currentLayer, !layer.locked,
              let data = UIPasteboard.general.data(forPasteboardType: Self.transformClipboardType),
              data.count <= 4096,
              let values = try? JSONDecoder().decode([String: [Double]].self, from: data) else {
            message = "Copy a layer transform before pasting."
            return
        }
        var updated = project
        for property in TransformProperty.allCases {
            if let values = values[property.rawValue] {
                updated.setTransform(layer.id, property: property, values: values, frame: currentFrame, forceKey: false)
            }
        }
        document.project = updated
    }

    private var timeline: some View {
        GeometryReader { geometry in
            let sidebar = min(130, max(88, geometry.size.width * 0.30))
            let trackWidth = max(1, geometry.size.width - sidebar)
            let rows = visibleRows
            VStack(spacing: 0) {
                HStack(spacing: 0) {
                    Text(timestamp)
                        .font(.caption.monospacedDigit())
                        .frame(width: sidebar, alignment: .leading)
                        .accessibilityLabel("Playhead (timestamp)")
                    ruler(width: trackWidth)
                }
                .frame(height: 42)
                Divider()
                ZStack(alignment: .topLeading) {
                    ScrollView {
                        LazyVStack(spacing: 1) {
                            ForEach(rows) { layer in
                                layerRow(layer, sidebar: sidebar, trackWidth: trackWidth)
                            }
                        }
                    }
                    Rectangle()
                        .fill(Color.white.opacity(0.85))
                        .frame(width: 1)
                        .offset(x: min(geometry.size.width - 1, sidebar + x(currentFrame, width: trackWidth)))
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
            }
        }
    }

    private enum RulerDrag {
        case scrub, start, end
    }

    private func ruler(width: CGFloat) -> some View {
        ZStack(alignment: .leading) {
            EditorRuler(fps: project.fps, lastFrame: project.lastFrame,
                        workArea: draftWorkArea ?? project.workArea)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
            Rectangle()
                .fill(.white)
                .frame(width: 1)
                .offset(x: min(width - 1, x(currentFrame, width: width)))
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }
        .background(Color(red: 28.0 / 255, green: 30.0 / 255, blue: 36.0 / 255))
        .contentShape(Rectangle())
        .gesture(DragGesture(minimumDistance: 0)
            .onChanged { value in updateRulerDrag(value, width: width) }
            .onEnded { _ in
                if let draftWorkArea, draftWorkArea != project.workArea {
                    document.project.setWorkArea(start: draftWorkArea.lowerBound, end: draftWorkArea.upperBound)
                    UISelectionFeedbackGenerator().selectionChanged()
                }
                draftWorkArea = nil
                rulerDrag = nil
            })
        .accessibilityLabel("Scrub timeline")
        .accessibilityAdjustableAction { direction in
            playing = false
            switch direction {
            case .increment: frame = min(project.lastFrame, currentFrame + 1)
            case .decrement: frame = max(0, currentFrame - 1)
            @unknown default: break
            }
        }
    }

    private func updateRulerDrag(_ value: DragGesture.Value, width: CGFloat) {
        playing = false
        let original = project.workArea
        let count = project.lastFrame + 1
        let fraction = min(1, max(0, value.location.x / width))
        if rulerDrag == nil {
            let from = x(original.lowerBound, width: width)
            let to = x(original.upperBound, width: width)
            let startDistance = abs(value.startLocation.x - from)
            let endDistance = abs(value.startLocation.x - to)
            if value.startLocation.y <= 17, min(startDistance, endDistance) <= 14 {
                rulerDrag = startDistance <= endDistance ? .start : .end
            } else {
                rulerDrag = .scrub
            }
        }
        let edge = Int((fraction * CGFloat(count)).rounded())
        switch rulerDrag {
        case .start:
            draftWorkArea = min(edge, original.upperBound - 1)..<original.upperBound
        case .end:
            draftWorkArea = original.lowerBound..<max(original.lowerBound + 1, edge)
        case .scrub, nil:
            frame = min(project.lastFrame, Int((fraction * CGFloat(count)).rounded(.down)))
        }
    }

    private func layerRow(_ layer: ProjectLayer, sidebar: CGFloat, trackWidth: CGFloat) -> some View {
        let parentOffset = -project.localTime(for: layer.id, at: 0)
        let left = x(project.frame(at: layer.start + parentOffset), width: trackWidth)
        let right = x(project.frame(at: layer.end + parentOffset) + 1, width: trackWidth)
        let active = selected == layer.id
        let tint: Color = layer.kind == "embedScene" ? .orange : layer.kind == "nullobj" ? .gray : .teal
        return HStack(spacing: 0) {
            HStack(spacing: 0) {
                if layer.kind == "embedScene" {
                    Button {
                        if expanded.contains(layer.id) { expanded.remove(layer.id) } else { expanded.insert(layer.id) }
                    } label: {
                        Image(systemName: expanded.contains(layer.id) ? "chevron.down" : "chevron.right")
                            .frame(width: 22, height: 34)
                    }
                    .accessibilityLabel(expanded.contains(layer.id) ? "Collapse Group" : "Expand Group")
                }
                Button {
                    document.project.update(layer.id) { $0["hidden"] = layer.hidden ? nil : "true" }
                } label: {
                    Image(systemName: layer.hidden ? "eye.slash" : "eye")
                        .frame(width: 27, height: 36)
                }
                .accessibilityLabel(layer.hidden ? "Show Layer" : "Hide Layer")
                Button {
                    select(layer.id)
                } label: {
                    Text(layer.title).lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                }
                .accessibilityAddTraits(active ? .isSelected : [])
            }
            .font(.caption)
            .buttonStyle(.plain)
            .padding(.leading, min(24, CGFloat(layer.id.count - 1) * 8))
            .frame(width: sidebar, alignment: .leading)
            ZStack(alignment: .leading) {
                Button {
                    select(layer.id)
                } label: {
                    RoundedRectangle(cornerRadius: 3)
                        .fill(tint.opacity(layer.hidden ? 0.25 : 0.8))
                        .overlay {
                            if active { RoundedRectangle(cornerRadius: 3).strokeBorder(.white, lineWidth: 1) }
                        }
                        .frame(width: max(1, right - left), height: 24)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(layer.title)
                .offset(x: left)
                ForEach(Array(Set(layer.keyTimes)).sorted(), id: \.self) { key in
                    let keyFrame = project.frame(at: key + parentOffset)
                    if key + parentOffset >= 0, keyFrame <= project.lastFrame {
                        Rectangle()
                            .fill(active ? .white : .white.opacity(0.45))
                            .frame(width: 6, height: 6)
                            .rotationEffect(.degrees(45))
                            .offset(x: x(keyFrame, width: trackWidth) - 3)
                    }
                }
                .allowsHitTesting(false)
                .accessibilityHidden(true)
            }
            .frame(width: trackWidth, height: 37, alignment: .leading)
            .clipped()
        }
        .background(active ? Color.white.opacity(0.09) : .clear)
    }

    private var visibleRows: [ProjectLayer] {
        func rows(_ layers: [ProjectLayer]) -> [ProjectLayer] {
            layers.reversed().flatMap { layer in
                expanded.contains(layer.id) ? [layer] + rows(layer.children) : [layer]
            }
        }
        return rows(project.layers)
    }

    private var timestamp: String {
        let milliseconds = project.start(of: currentFrame)
        return String(format: "%02d:%02d.%03d", milliseconds / 60_000, milliseconds / 1000 % 60, milliseconds % 1000)
    }

    private func x(_ frame: Int, width: CGFloat) -> CGFloat {
        width * CGFloat(min(project.lastFrame + 1, max(0, frame))) / CGFloat(project.lastFrame + 1)
    }

    private func select(_ id: [Int]) {
        playing = false
        selected = id
    }

    private func jump(forward: Bool) {
        playing = false
        let range = project.workArea
        var markers = project.bookmarks + [0, project.lastFrame, range.lowerBound, range.upperBound - 1]
        if let layer = currentLayer {
            let offset = -project.localTime(for: layer.id, at: 0)
            markers += ([layer.start, layer.end] + layer.keyTimes).map { project.frame(at: $0 + offset) }
        }
        let candidates = markers.filter { (0...project.lastFrame).contains($0) }
        frame = forward ? candidates.filter { $0 > currentFrame }.min() ?? currentFrame
            : candidates.filter { $0 < currentFrame }.max() ?? currentFrame
    }

    private func playback() async {
        let range = project.workArea
        let fps = project.fps
        let first = range.contains(currentFrame) ? currentFrame : range.lowerBound
        let start = ContinuousClock.now
        while !Task.isCancelled {
            let elapsed = start.duration(to: .now).components
            let seconds = Double(elapsed.seconds) + Double(elapsed.attoseconds) / 1e18
            frame = range.lowerBound + (first - range.lowerBound + Int(seconds * Double(fps))) % range.count
            do { try await Task.sleep(for: .milliseconds(8)) } catch { return }
        }
    }

    private func moveLayer(_ delta: CGSize, in size: CGSize) {
        guard let currentLayer, !currentLayer.locked, currentLayer.id.count == 1 else { return }
        playing = false
        let time = project.start(of: currentFrame)
        let values = dragOrigin ?? currentLayer.values(.location, at: time)
        dragOrigin = values
        let zoom = min(size.width / CGFloat(project.width), size.height / CGFloat(project.height))
        guard zoom > 0 else { return }
        document.project.setTransform(currentLayer.id, property: .location,
                                      values: [values[0] + delta.width / zoom, values[1] + delta.height / zoom, values[2]],
                                      frame: currentFrame, forceKey: false)
    }

    private func insert(_ kind: LayerKind, imageURI: String? = nil) {
        playing = false
        selected = document.project.addLayer(kind, at: currentFrame, imageURI: imageURI)
    }

    private func openImage(relinking uri: String? = nil) {
        playing = false
        relinkingURI = uri
        importingImage = true
    }

    private func importImage(_ result: Result<URL, Error>) {
        defer { relinkingURI = nil }
        do {
            let url = try result.get()
            let uri = relinkingURI ?? "absentmotion-ios://\(UUID().uuidString)"
            let image = try media.importImage(from: url, as: uri)
            if relinkingURI == nil {
                document.project.addMedia(uri: uri, filename: url.lastPathComponent, width: image.width, height: image.height)
                insert(.image, imageURI: uri)
            }
        } catch {
            message = error.localizedDescription
        }
    }

    private func startExport() {
        playing = false
        let snapshot = project
        guard !snapshot.layers.contains(where: { !$0.hidden && $0.unsupported }) else {
            message = "This project uses layers or effects that the iOS renderer can’t export yet."
            return
        }
        let images = media.imageFiles
        guard snapshot.layers.flatMap(\.visibleImageReferences).allSatisfy(images.contains) else {
            message = "Relink missing images before exporting."
            return
        }
        let worker = Task.detached(priority: .userInitiated) {
            try await VideoExport.write(snapshot, range: snapshot.workArea, images: ImageFiles())
        }
        exportTask = Task {
            defer { exportTask = nil }
            do {
                let url = try await withTaskCancellationHandler {
                    try await worker.value
                } onCancel: {
                    worker.cancel()
                }
                exportedVideo = ExportedVideo(url: url, title: snapshot.title)
            } catch is CancellationError {
            } catch {
                message = error.localizedDescription
            }
        }
    }

    private struct ExportedVideo: Identifiable {
        let url: URL
        let title: String
        var id: URL { url }
    }
}
