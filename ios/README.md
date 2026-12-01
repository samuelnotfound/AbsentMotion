# AbsentMotion for iOS

The experimental iOS app runs on iPhone and iPad with iOS 17 or later. Use the document browser to create a project or open AbsentMotion project XML from Files. To send a project back to another platform, share its XML from Files.

The editor previews rectangles, circles, rounded rectangles, text and still images. It can edit basic 2D transforms and their keyframes, expand group layers, scrub the timeline and play the work area. To animate a property, select the layer, open Layer Controls, choose the property and tap **Set Keyframe** after entering its value. Scrub to another frame and repeat. The app saves XML edits through the standard iOS document browser.

Use **Relink Selected Image** in the add menu to reconnect media referenced by an imported project. Images are stored in this device's app container. When sharing XML, transfer the original image files as well.

The preview can differ from other platforms for projects that use 3D, custom shapes, masks, advanced easing, effects, exact font layout or media other than still images. Unsupported XML elements and attributes remain in the saved project. Use **Export Work Area** to share a silent H.264 MP4 of a supported project. Audio and video source layers are unsupported.

## Build

Build the Compose framework with JDK 21 and Xcode 26.4 before opening `AbsentMotion.xcodeproj`. Choose the **AbsentMotion** scheme to run on an Apple silicon simulator. To run on a physical device, select your development team under Signing & Capabilities and choose a bundle identifier your team can sign.

Run these from the repository root to check the project model and compile the simulator app.

```sh
swift test --package-path ios
./gradlew -p ios/compose linkDebugFrameworkIosSimulatorArm64 linkDebugFrameworkIosArm64 linkReleaseFrameworkIosArm64
xcodebuild -project ios/AbsentMotion.xcodeproj -scheme AbsentMotion \
  -destination 'generic/platform=iOS Simulator' -configuration Debug \
  -derivedDataPath ios/build ARCHS=arm64 CODE_SIGNING_ALLOWED=NO build
```

The iOS workflow runs the model tests and compiles the simulator and device targets.

This branch shares the Android playback bar, its original icons, and the timeline ruler and work-area drawing through Compose Multiplatform. Files handles project opening and saving. The playback bar uses the document’s undo history, the iOS pasteboard for transform values, and system haptics for work area trims. The timeline layer rows, layer inspector, and renderer still use the experimental iOS implementations.
