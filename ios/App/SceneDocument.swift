import SwiftUI
import UniformTypeIdentifiers
import ImageIO
import CryptoKit

struct SceneDocument: FileDocument {
    static let readableContentTypes: [UTType] = [.xml]

    var project: Project

    init() {
        project = Project(title: "Untitled Project", width: 1080, height: 1080, fps: 30)
    }

    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents else { throw ProjectError.invalidXML }
        project = try Project(data: data)
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        let data = project.xml()
        guard data.count <= ProjectXML.maxBytes else { throw ProjectError.tooLarge }
        return FileWrapper(regularFileWithContents: data)
    }
}

@MainActor
final class ProjectMedia: ObservableObject {
    @Published private(set) var revision = 0
    let imageFiles = ImageFiles()

    func importImage(from url: URL, as uri: String) throws -> CGImage {
        let image = try imageFiles.importImage(from: url, as: uri)
        revision += 1
        return image
    }
}

final class ImageFiles {
    private let cache = NSCache<NSString, CGImage>()

    init() {
        cache.totalCostLimit = 64 * 1024 * 1024
    }

    func image(_ uri: String) -> CGImage? {
        if let cached = cache.object(forKey: uri as NSString) { return cached }
        guard let file = try? localFile(uri),
              let source = CGImageSourceCreateWithURL(file as CFURL, nil),
              let image = thumbnail(source) else { return nil }
        cache.setObject(image, forKey: uri as NSString, cost: image.bytesPerRow * image.height)
        return image
    }

    func importImage(from url: URL, as uri: String) throws -> CGImage {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil), let image = thumbnail(source) else {
            throw MediaError.unreadableImage
        }
        let data = try Data(contentsOf: url, options: .mappedIfSafe)
        try data.write(to: localFile(uri), options: .atomic)
        cache.setObject(image, forKey: uri as NSString, cost: image.bytesPerRow * image.height)
        return image
    }

    func contains(_ uri: String) -> Bool {
        guard let file = try? localFile(uri) else { return false }
        return FileManager.default.fileExists(atPath: file.path)
    }

    private func localFile(_ uri: String) throws -> URL {
        let fileManager = FileManager.default
        let support = try fileManager.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                          appropriateFor: nil, create: true)
        let directory = support.appending(path: "Project Media", directoryHint: .isDirectory)
        try fileManager.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory.appending(path: Self.mediaKey(uri))
    }

    private static func mediaKey(_ uri: String) -> String {
        SHA256.hash(data: Data(uri.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private func thumbnail(_ source: CGImageSource) -> CGImage? {
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 3072
        ]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
    }
}

import CryptoKit

private enum MediaError: LocalizedError {
    case unreadableImage

    var errorDescription: String? { "The image couldn’t be opened." }
}
