import SwiftUI

struct LayerInspector: View {
    @Binding var project: Project
    let layerID: [Int]
    let frame: Int
    @Environment(\.dismiss) private var dismiss
    @State private var selectedProperty = TransformProperty.location

    var body: some View {
        NavigationStack {
            if let layer = project.layer(layerID) {
                Form {
                    if layer.kind == "text" {
                        Section("Text") {
                            TextField("Content", text: binding(for: layer), axis: .vertical)
                        }
                    }
                    Section("Transform") {
                        Picker("Property", selection: $selectedProperty) {
                            ForEach(TransformProperty.allCases) { property in
                                Text(property.title).tag(property)
                            }
                        }
                        TransformValues(project: $project, layer: layer, frame: frame, property: selectedProperty)
                            .id(selectedProperty)
                    }
                }
                .disabled(layer.locked)
                .navigationTitle(layer.title)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
                }
            }
        }
    }

    private func binding(for layer: ProjectLayer) -> Binding<String> {
        Binding(get: { project.layer(layer.id)?.node.child("content")?.text ?? "" },
                set: { project.setText(layer.id, $0) })
    }
}

private struct TransformValues: View {
    @Binding var project: Project
    let layer: ProjectLayer
    let frame: Int
    let property: TransformProperty
    @State private var values: [Double] = []

    var body: some View {
        ForEach(0..<componentCount, id: \.self) { index in
            if values.indices.contains(index) {
                LabeledContent(axisName(index)) {
                    TextField(axisName(index), value: $values[index], format: .number.precision(.fractionLength(0...4)))
                        .keyboardType(.numbersAndPunctuation)
                        .multilineTextAlignment(.trailing)
                }
            }
        }
        Button("Apply Changes") { apply(key: false) }
            .disabled(values.isEmpty)
        Button("Set Keyframe", systemImage: "diamond") { apply(key: true) }
            .disabled(values.isEmpty)
        .onAppear {
            let time = project.localTime(for: layer.id, at: project.start(of: frame))
            values = layer.values(property, at: time).map { $0 * property.displayMultiplier }
        }
    }

    private var componentCount: Int { min(2, property.defaults.count) }

    private func axisName(_ index: Int) -> String {
        if componentCount > 1 { return index == 0 ? "X" : "Y" }
        return property == .rotation ? "Degrees" : "Percent"
    }

    private func apply(key: Bool) {
        project.setTransform(layer.id, property: property,
                             values: values.map { $0 / property.displayMultiplier }, frame: frame, forceKey: key)
    }
}
