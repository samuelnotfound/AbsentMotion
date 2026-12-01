import SwiftUI
import UIKit
import AbsentMotionCompose

struct EditorPlayBar: UIViewControllerRepresentable {
    let playing: Bool
    let canUndo: Bool
    let canRedo: Bool
    let onAction: (PlayBarAction) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onAction: onAction)
    }

    func makeUIViewController(context: Context) -> UIViewController {
        PlayBarControllerKt.playBarController(model: context.coordinator.model, handler: context.coordinator)
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {
        context.coordinator.onAction = onAction
        context.coordinator.model.update(playing: playing, canUndo: canUndo, canRedo: canRedo)
    }

    final class Coordinator: NSObject, PlayBarHandler {
        let model = PlayBarModel()
        var onAction: (PlayBarAction) -> Void

        init(onAction: @escaping (PlayBarAction) -> Void) {
            self.onAction = onAction
        }

        func perform(action: PlayBarAction) {
            onAction(action)
        }
    }
}
