import AVFoundation
import CoreGraphics
import CoreVideo
import Foundation

enum VideoExport {
    static func write(_ project: Project, range: Range<Int>, images: ImageFiles) async throws -> URL {
        let scale = min(1.0, 4096.0 / Double(max(project.width, project.height)))
        let width = max(2, Int(Double(project.width) * scale) & ~1)
        let height = max(2, Int(Double(project.height) * scale) & ~1)
        let destination = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString + ".mp4")
        let writer = try AVAssetWriter(outputURL: destination, fileType: .mp4)
        var complete = false
        defer {
            if !complete {
                if writer.status == .writing { writer.cancelWriting() }
                try? FileManager.default.removeItem(at: destination)
            }
        }

        let input = AVAssetWriterInput(mediaType: .video, outputSettings: [
            AVVideoCodecKey: AVVideoCodecType.h264,
            AVVideoWidthKey: width,
            AVVideoHeightKey: height
        ])
        let adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
            kCVPixelBufferWidthKey as String: width,
            kCVPixelBufferHeightKey as String: height,
            kCVPixelBufferCGBitmapContextCompatibilityKey as String: true
        ])
        guard writer.canAdd(input) else { throw ExportError.encoder }
        writer.add(input)
        guard writer.startWriting() else { throw writer.error ?? ExportError.encoder }
        writer.startSession(atSourceTime: .zero)
        guard let pool = adaptor.pixelBufferPool else { throw ExportError.encoder }

        let rate = CMTimeScale(project.fps)
        for (offset, frame) in range.enumerated() {
            try Task.checkCancellation()
            while !input.isReadyForMoreMediaData {
                guard writer.status == .writing else { throw writer.error ?? ExportError.encoder }
                try await Task.sleep(for: .milliseconds(5))
            }
            let buffer = try autoreleasepool {
                try render(project, frame: frame, width: width, height: height, images: images, pool: pool)
            }
            guard adaptor.append(buffer, withPresentationTime: CMTime(value: Int64(offset), timescale: rate)) else {
                throw writer.error ?? ExportError.encoder
            }
        }

        writer.endSession(atSourceTime: CMTime(value: Int64(range.count), timescale: rate))
        input.markAsFinished()
        await writer.finishWriting()
        guard writer.status == .completed else { throw writer.error ?? ExportError.encoder }
        try Task.checkCancellation()
        complete = true
        return destination
    }

    private static func render(_ project: Project, frame: Int, width: Int, height: Int,
                               images: ImageFiles, pool: CVPixelBufferPool) throws -> CVPixelBuffer {
        var buffer: CVPixelBuffer?
        guard CVPixelBufferPoolCreatePixelBuffer(nil, pool, &buffer) == kCVReturnSuccess,
              let buffer, CVPixelBufferLockBaseAddress(buffer, []) == kCVReturnSuccess else {
            throw ExportError.frame
        }
        defer { CVPixelBufferUnlockBaseAddress(buffer, []) }
        let bitmapInfo = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
        guard let context = CGContext(data: CVPixelBufferGetBaseAddress(buffer), width: width, height: height,
                                      bitsPerComponent: 8, bytesPerRow: CVPixelBufferGetBytesPerRow(buffer),
                                      space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: bitmapInfo) else {
            throw ExportError.frame
        }
        let bounds = CGRect(x: 0, y: 0, width: width, height: height)
        context.setFillColor(gray: 0, alpha: 1)
        context.fill(bounds)
        context.translateBy(x: 0, y: CGFloat(height))
        context.scaleBy(x: 1, y: -1)
        SceneRenderer.draw(project, frame: frame, in: context, bounds: bounds, image: { images.image($0) })
        return buffer
    }

    private enum ExportError: LocalizedError {
        case encoder, frame

        var errorDescription: String? {
            switch self {
            case .encoder: "The video encoder couldn’t write this project."
            case .frame: "The editor couldn’t render a frame for export."
            }
        }
    }
}
