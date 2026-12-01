import SwiftUI

@main
struct AbsentMotionApp: App {
    var body: some Scene {
        DocumentGroup(newDocument: SceneDocument()) { file in
            EditorView(document: file.$document)
        }
    }
}
