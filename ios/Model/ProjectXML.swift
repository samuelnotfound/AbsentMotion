import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif

struct ProjectNode: Equatable, Sendable {
    var name: String
    var attributes: [String: String] = [:]
    var content: [XMLContent] = []

    subscript(_ key: String) -> String? {
        get { attributes[key] }
        set { attributes[key] = newValue }
    }

    var children: [Self] { content.compactMap(\.element) }
    var text: String {
        content.compactMap {
            if case let .text(value) = $0 { return value }
            return nil
        }.joined()
    }

    func child(_ name: String) -> Self? {
        children.first { $0.name == name }
    }

    mutating func setChild(_ node: Self) {
        if let index = content.firstIndex(where: { $0.element?.name == node.name }) {
            content[index] = .node(node)
        } else {
            content.append(.node(node))
        }
    }

    func write(to output: inout String) {
        output += "<\(name)"
        for key in attributes.keys.sorted() {
            output += " \(key)=\"\(Self.escape(attributes[key]!, attribute: true))\""
        }
        if content.isEmpty {
            output += "/>"
            return
        }
        output += ">"
        for item in content {
            switch item {
            case let .node(node): node.write(to: &output)
            case let .text(value): output += Self.escape(value)
            case let .comment(value): output += "<!--\(value)-->"
            case let .instruction(target, value): output += "<?\(target) \(value)?>"
            }
        }
        output += "</\(name)>"
    }

    private static func escape(_ value: String, attribute: Bool = false) -> String {
        let escaped = value.replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
            .replacingOccurrences(of: "\r", with: "&#13;")
        guard attribute else { return escaped }
        return escaped.replacingOccurrences(of: "\"", with: "&quot;")
            .replacingOccurrences(of: "\n", with: "&#10;")
            .replacingOccurrences(of: "\t", with: "&#9;")
    }
}

indirect enum XMLContent: Equatable, Sendable {
    case node(ProjectNode)
    case text(String)
    case comment(String)
    case instruction(String, String)

    var element: ProjectNode? {
        if case let .node(node) = self { return node }
        return nil
    }
}

enum ProjectError: LocalizedError {
    case invalidXML, wrongRoot, tooLarge

    var errorDescription: String? {
        switch self {
        case .invalidXML: "This file isn’t valid AbsentMotion XML."
        case .wrongRoot: "The file doesn’t contain an AbsentMotion scene."
        case .tooLarge: "This project exceeds the iOS editor’s XML size limit."
        }
    }
}

final class ProjectXML: NSObject, XMLParserDelegate {
    private var stack: [ProjectNode] = []
    private var root: ProjectNode?
    private var nodeCount = 0
    private var exceededLimits = false

    static let maxBytes = 32 * 1024 * 1024

    static func read(_ data: Data) throws -> ProjectNode {
        guard data.count <= maxBytes else { throw ProjectError.tooLarge }
        guard let source = String(data: data, encoding: .utf8),
              !source.contains("<!DOCTYPE") else { throw ProjectError.invalidXML }
        let delegate = ProjectXML()
        let parser = XMLParser(data: data)
        parser.delegate = delegate
        parser.shouldResolveExternalEntities = false
        guard parser.parse(), let root = delegate.root else {
            throw delegate.exceededLimits ? ProjectError.tooLarge : ProjectError.invalidXML
        }
        guard root.name == "scene" else { throw ProjectError.wrongRoot }
        return root
    }

    func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?,
                qualifiedName: String?, attributes: [String: String]) {
        nodeCount += 1
        guard stack.count < 256, nodeCount <= 500_000 else {
            exceededLimits = true
            parser.abortParsing()
            return
        }
        stack.append(ProjectNode(name: name, attributes: attributes))
    }

    func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
        guard let node = stack.popLast() else { return }
        if stack.isEmpty { root = node } else { append(.node(node)) }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        let last = stack.count - 1
        guard last >= 0 else { return }
        if case let .text(previous)? = stack[last].content.last {
            stack[last].content[stack[last].content.count - 1] = .text(previous + string)
        } else {
            append(.text(string))
        }
    }

    func parser(_ parser: XMLParser, foundCDATA data: Data) {
        self.parser(parser, foundCharacters: String(decoding: data, as: UTF8.self))
    }

    func parser(_ parser: XMLParser, foundComment comment: String) {
        append(.comment(comment))
    }

    func parser(_ parser: XMLParser, foundProcessingInstructionWithTarget target: String, data: String?) {
        append(.instruction(target, data ?? ""))
    }

    private func append(_ item: XMLContent) {
        guard !stack.isEmpty else { return }
        stack[stack.count - 1].content.append(item)
    }
}
