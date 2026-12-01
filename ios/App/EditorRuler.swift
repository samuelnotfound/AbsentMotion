import SwiftUI
import UIKit
import AbsentMotionCompose

struct EditorRuler: UIViewControllerRepresentable {
    let fps: Int
    let lastFrame: Int
    let workArea: Range<Int>

    func makeCoordinator() -> RulerModel {
        RulerModel()
    }

    func makeUIViewController(context: Context) -> UIViewController {
        RulerControllerKt.rulerController(model: context.coordinator)
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {
        context.coordinator.update(fps: Int32(fps), lastFrame: Int32(lastFrame),
                                   workStart: Int32(workArea.lowerBound), workEnd: Int32(workArea.upperBound))
    }
}
