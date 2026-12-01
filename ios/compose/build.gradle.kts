plugins {
    kotlin("multiplatform") version "2.4.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
    id("org.jetbrains.compose") version "1.10.3"
}

kotlin {
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "AbsentMotionCompose"
            isStatic = true
        }
    }

    sourceSets {
        commonMain {
            kotlin.srcDir("../../shared/kotlin")
            kotlin.include(
                "app/absentmotion/ui/editor/ChromeIconVectors.kt",
                "app/absentmotion/ui/editor/PlayBarLayout.kt",
                "app/absentmotion/ui/editor/TimelineRulerDrawing.kt",
            )
            dependencies {
                implementation(compose.foundation)
                implementation(compose.material3)
            }
        }
    }
}
