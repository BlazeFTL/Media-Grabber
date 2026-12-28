pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral(); maven("https://maven.mozilla.org/maven2/"); maven("https://jitpack.io"); maven("https://central.sonatype.com/repository/maven-snapshots/") { mavenContent { snapshotsOnly() } } } }
rootProject.name = "Grab"
include(":app")
