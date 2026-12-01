import Foundation
import XCTest
@testable import AbsentMotionProject

final class ProjectTests: XCTestCase {
    func testUnknownProjectSettingsSurviveTransformEdit() throws {
        let repository = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
        let fixture = repository.appendingPathComponent("testdata/alight/effects-fixture.xml")
        let data = try Data(contentsOf: fixture)
        var project = try Project(data: data)
        let layer = try XCTUnwrap(project.layers.first)
        let effects = layer.node.children.filter { $0.name == "effect" }
        project.setTransform(layer.id, property: .location, values: [90, 50, 0], frame: 0, forceKey: false)

        let saved = try Project(data: project.xml())
        let reopened = try XCTUnwrap(saved.layers.first)
        XCTAssertEqual(reopened.values(.location, at: 0), [90, 50, 0])
        XCTAssertEqual(reopened.node.children.filter { $0.name == "effect" }, effects)
        XCTAssertEqual(saved.root.attributes, project.root.attributes)
    }

    func testSeparateAxisEditRetainsOtherAxisKeys() throws {
        var project = try read("""
        <scene fps="30" totalTime="999">
          <shape startTime="0" endTime="999" s=".rect">
            <transform><location>
              <axis index="0"><kf t="0" v="0"/><kf t="1" v="100"/></axis>
              <axis index="1"><kf t="0" v="25"/><kf t="1" v="70"/></axis>
            </location></transform>
          </shape>
        </scene>
        """)
        let original = try XCTUnwrap(project.layers.first)
        let frame = 15
        let time = project.start(of: frame)
        var position = original.values(.location, at: time)
        position[0] = 42
        project.setTransform(original.id, property: .location, values: position, frame: frame, forceKey: false)
        let edited = try XCTUnwrap(project.layer(original.id))
        XCTAssertEqual(edited.values(.location, at: time)[0], 42, accuracy: 0.001)
        XCTAssertEqual(edited.values(.location, at: time)[1], position[1], accuracy: 0.001)
        XCTAssertEqual(edited.node.child("transform")?.child("location")?.children.last,
                       original.node.child("transform")?.child("location")?.children.last)
    }

    func testWorkAreaUsesTimelineTime() throws {
        var project = try read("""
        <scene width="1080" height="1920" fps="60" totalTime="4999" workAreaStartMs="450" workAreaEndMs="1500" workAreaStart="2" workAreaEnd="10"/>
        """)
        XCTAssertEqual(project.workArea, 27..<90)
        project.setWorkArea(start: 27, end: 120)
        XCTAssertEqual(project.root["workAreaStartMs"], "450")
        XCTAssertEqual(project.root["workAreaEndMs"], "2000")
        XCTAssertEqual(try Project(data: project.xml()).workArea, 27..<120)
    }

    func testNestedLayerEditsAndKeyframeTiming() throws {
        var project = try read("""
        <scene fps="30" totalTime="3999">
          <embedScene startTime="1000" endTime="1999"><scene>
            <text startTime="0" endTime="999"><content>Stay &amp; move</content></text>
          </scene></embedScene>
        </scene>
        """)
        let child = try XCTUnwrap(project.layers.first?.children.first)
        project.setText(child.id, "Change <this>")
        project.setTransform(child.id, property: .rotation, values: [45], frame: 45, forceKey: true)
        let saved = try Project(data: project.xml())
        let edited = try XCTUnwrap(saved.layer(child.id))
        XCTAssertEqual(edited.node.child("content")?.text, "Change <this>")
        XCTAssertEqual(edited.keyTimes, [500])
        XCTAssertEqual(edited.values(.rotation, at: 500), [45])
    }

    func testFrameBoundariesAndXMLValidation() throws {
        var project = Project(title: "New Project", width: 1080, height: 1920, fps: 30)
        let id = project.addLayer(.rectangle, at: 0)
        XCTAssertEqual(project.lastFrame, 89)
        XCTAssertEqual(project.frame(at: project.start(of: 1)), 1)
        XCTAssertEqual(project.layer(id)?.node["s"], ".rect")
        XCTAssertThrowsError(try read("<wrong/>"))
        XCTAssertThrowsError(try read("<scene><shape></scene>"))
        XCTAssertThrowsError(try read("<!DOCTYPE scene [<!ENTITY frag 'Example'>]><scene>&frag;</scene>"))
    }

    private func read(_ xml: String) throws -> Project {
        try Project(data: Data(xml.utf8))
    }
}
